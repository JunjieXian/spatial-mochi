#!/usr/bin/env python3
"""Bake unlit color and a skinned inverted hull into a self-contained GLB.

Input meshes need uncompressed triangles with dense float POSITION and NORMAL
accessors. Base-color images must be embedded PNG or JPEG. Run with:
    uv run --with pygltflib --with numpy --with pillow python tools/toon_postprocess.py
"""

import argparse
import copy
import hashlib
import io
import json
import math
from pathlib import Path
import struct
import tempfile

import numpy as np
from PIL import Image, ImageEnhance, ImageFilter
from pygltflib import Accessor, BufferView, GLTF2, Material, PbrMetallicRoughness


ROOT = Path(__file__).resolve().parent.parent
DEFAULT_INPUT = ROOT / "AssetsRef/Deepseek/Deepseek.glb"
DEFAULT_OUTPUT = ROOT / "app/src/main/assets/models"
UNLIT = "KHR_materials_unlit"
TEXTURE_TRANSFORM = "KHR_texture_transform"
COMPONENT_TYPES = {5121: "u1", 5123: "<u2", 5125: "<u4", 5126: "<f4"}
IMAGE_FORMATS = {"image/jpeg": "JPEG", "image/png": "PNG"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def load_glb(data, *, aligned_views=False):
    require(len(data) >= 28, "GLB is too small for JSON and BIN chunks")
    magic, version, size = struct.unpack_from("<4sII", data)
    require((magic, version, size) == (b"glTF", 2, len(data)), "Invalid GLB header")
    json_size, json_type = struct.unpack_from("<I4s", data, 12)
    bin_offset = 20 + json_size
    require(
        json_type == b"JSON" and json_size % 4 == 0 and bin_offset + 8 <= size,
        "Invalid GLB JSON chunk",
    )
    bin_size, bin_type = struct.unpack_from("<I4s", data, bin_offset)
    require(
        bin_type == b"BIN\0" and bin_size % 4 == 0 and bin_offset + 8 + bin_size == size,
        "Expected one aligned GLB BIN chunk",
    )
    model = GLTF2.load_from_bytes(data)
    require(model.asset.version == "2.0", "Expected glTF asset version 2.0")
    require(
        len(model.buffers) == 1 and model.buffers[0].uri is None,
        "Expected a self-contained GLB with one embedded buffer",
    )
    length = model.buffers[0].byteLength
    require(
        0 < length <= bin_size and bin_size - length <= 3 and not any(data[bin_offset + 8 + length :]),
        "BIN chunk length or padding disagrees with buffer.byteLength",
    )
    for index, view in enumerate(model.bufferViews):
        offset = view.byteOffset or 0
        require(
            view.buffer == 0 and offset >= 0 and 0 < view.byteLength <= length - offset,
            f"bufferView {index} exceeds the embedded buffer",
        )
        require(not aligned_views or offset % 4 == 0, f"Unaligned bufferView {index}")
    return model


def view_bytes(model, index):
    view = model.bufferViews[index]
    start = view.byteOffset or 0
    return model.binary_blob()[start : start + view.byteLength]


def read_accessor(model, index, width, components):
    accessor = model.accessors[index]
    expected_type = "SCALAR" if width == 1 else f"VEC{width}"
    require(
        accessor.type == expected_type
        and accessor.componentType in components
        and accessor.bufferView is not None
        and accessor.sparse is None
        and not accessor.normalized,
        f"Unsupported geometry or animation input accessor {index}",
    )
    view = model.bufferViews[accessor.bufferView]
    dtype = np.dtype(COMPONENT_TYPES[accessor.componentType])
    packed_size = dtype.itemsize * width
    stride = view.byteStride or packed_size
    offset = accessor.byteOffset or 0
    require(
        accessor.count > 0 and stride >= packed_size and offset >= 0
        and offset + (accessor.count - 1) * stride + packed_size <= view.byteLength,
        f"Accessor {index} exceeds its bufferView",
    )
    return np.ndarray(
        (accessor.count, width), dtype=dtype, buffer=view_bytes(model, accessor.bufferView),
        offset=offset, strides=(stride, dtype.itemsize),
    )


def add_view(model, blob, payload, target=None):
    blob.extend(b"\0" * (-len(blob) % 4))
    index = len(model.bufferViews)
    model.bufferViews.append(
        BufferView(buffer=0, byteOffset=len(blob), byteLength=len(payload), target=target)
    )
    blob.extend(payload)
    return index


def add_accessor(model, blob, values, component_type, accessor_type, target):
    values = np.ascontiguousarray(values, dtype=COMPONENT_TYPES[component_type])
    view = add_view(model, blob, values.tobytes(), target)
    index = len(model.accessors)
    model.accessors.append(
        Accessor(
            bufferView=view,
            byteOffset=0,
            componentType=component_type,
            count=len(values),
            type=accessor_type,
            min=values.min(axis=0).reshape(-1).tolist(),
            max=values.max(axis=0).reshape(-1).tolist(),
        )
    )
    return index


def dragon_palette(rgb):
    """Grade the dragon's shared sRGB atlas with soft transitions between pigments."""
    rgb = rgb.filter(ImageFilter.UnsharpMask(radius=2, percent=75, threshold=2))
    result = np.array(rgb)
    # Process strips to bound memory for large embedded atlases.
    for strip in np.array_split(result, max(1, rgb.height // 128)):
        r, g, b = strip.astype(np.float32).transpose(2, 0, 1)
        def blend(low, high, weight):
            return low + (high - low) * np.clip(weight, 0, 1)

        # Lift the near-white fabric and hair while retaining lavender in the folds.
        lift = np.interp(g, [0, 95, 168, 202, 230, 245, 255], [0, -24, -19, -3, 12, 9, 0])
        violet = np.clip((b - g - 5) / 20, 0, 1)
        cool = (r + lift - violet * 10, g + lift - violet * 4, b + 7 + 3 * violet)
        # Skin and gold share red highlights. Gold has a larger green-blue gap.
        gold = np.clip((g - b - 10) / 15, 0, 1)
        skin = (r + 7, g + 11, b + 15)
        metal = (r - 10, g - 38, b - 59)
        warm = np.clip((r - b - 6) / 14, 0, 1)
        ink = np.clip((180 - g) / 70, 0, 1)
        for channel, base, pastel, peach, amber in zip(strip.transpose(2, 0, 1), (r, g, b), cool, skin, metal):
            color = blend(pastel, blend(peach, amber, gold), warm)
            color = blend(color, base * 0.68, ink)
            channel[:] = np.clip(np.rint(color + (base - g) * violet * ink * 0.38), 0, 255)
    return Image.fromarray(result)


def gemini_palette(rgb):
    """Separate blue hair, violet tips and dark cloth on Gemini's shared atlas."""
    result = np.array(rgb.filter(ImageFilter.UnsharpMask(radius=2, percent=65, threshold=2)))
    for strip in np.array_split(result, max(1, rgb.height // 128)):
        r, g, b = strip.astype(np.float32).transpose(2, 0, 1)
        cool = np.clip((b - r) / 70, 0, 1)
        tips = cool * np.clip((r - g - 8) / 46, 0, 1)
        cloth = cool * np.clip((190 - b) / 65, 0, 1)
        # Leave headroom for the vertex colors to carve out a bright hair band.
        hair = np.clip((b - r - 45) / 55, 0, 1) * np.clip((b - 150) / 60, 0, 1)
        lift = (1 - cool) * np.clip((g - 110) / 80, 0, 1) * 14
        strip[:] = np.clip(np.stack((
            r + lift - 13 * cool + 30 * tips - 5 * cloth + 56 * hair,
            g + lift + 14 * cool + 9 * tips - 17 * cloth + 60 * hair,
            b + lift * 0.75 + 10 * cool - 12 * cloth,
        ), axis=-1), 0, 255)
    return Image.fromarray(result)


def claude_orange(red, green, blue):
    # Exclude pink facial details and pale gold trim from the hair highlight.
    return (np.clip((red - green - 83) / 27, 0, 1)
            * np.clip((red - 190) / 35, 0, 1)
            * np.clip((90 - blue) / 33, 0, 1))


def claude_palette(rgb):
    """Neutralize the amber cast without washing out embroidery or dark ribbons."""
    result = np.array(rgb.filter(ImageFilter.UnsharpMask(radius=2, percent=75, threshold=2)))
    for strip in np.array_split(result, max(1, rgb.height // 128)):
        r, g, b = strip.astype(np.float32).transpose(2, 0, 1)
        orange = claude_orange(r, g, b)
        cream = np.clip((g - 144) / 60, 0, 1)
        brown = np.clip((190 - r) / 80, 0, 1)
        strip[:] = np.clip(np.stack((
            r + 5 * cream - 49 * brown + 15 * orange,
            g + 16 * cream - 14 * brown + 56 * orange - 12 * (1 - cream) * (1 - orange),
            b + 30 * cream + 64 * orange,
        ), axis=-1), 0, 255)
    return Image.fromarray(result)


def claude_shading(normals, shadow, red, green, blue):
    # Match the atlas lift with a narrow highlight across the front of the bangs.
    hair = claude_orange(red, green, blue)
    sheen = np.clip(1 - np.abs(normals[:, 1] - 0.50) / 0.15, 0, 1)
    sheen *= np.clip(normals[:, 2] * 2, 0, 1)
    colors = 1 - (hair * (1 - sheen))[:, None] * [0.13, 0.52, 0.53]
    depth = shadow * (0.28 + 0.72 * hair)
    return colors * (1 - depth[:, None] * [0.37, 0.63, 0.62])


def enhance_image(payload, mime_type, brightness, saturation, *, profile="standard"):
    require(mime_type in IMAGE_FORMATS, "Base-color images must be embedded PNG or JPEG")
    with Image.open(io.BytesIO(payload)) as original:
        require(original.format == IMAGE_FORMATS[mime_type], "Image data disagrees with mimeType")
        rgba = original.convert("RGBA")
        rgb = rgba.convert("RGB")
        if profile == "dragon":
            rgb = dragon_palette(rgb)
        elif profile == "gemini":
            rgb = gemini_palette(rgb)
        elif profile == "claude":
            rgb = claude_palette(rgb)
        elif profile == "pale":
            # Separate the pastel hair, fabric and embroidery before generating mipmaps.
            # Sharpen before the curve so bright edges also keep highlight headroom.
            rgb = rgb.filter(ImageFilter.UnsharpMask(radius=2, percent=40, threshold=3))
            curve = np.interp(
                np.arange(256), [0, 80, 160, 192, 210, 225, 238, 245, 255],
                [0, 65, 126, 152, 172, 192, 215, 227, 243],
            )
            rgb = rgb.point(np.rint(curve).astype(int).tolist() * 3)
        if brightness != 1.0:
            values = np.arange(256, dtype=float)
            # Taper the lift toward white to keep texture detail in bright skin and highlights.
            knee = min(192.0, 229.5 / brightness)
            lift = np.minimum(values, knee * (255.0 - values) / (255.0 - knee))
            adjusted = values + (brightness - 1.0) * lift if brightness > 1.0 else values * brightness
            rgb = rgb.point(np.rint(adjusted).astype(int).tolist() * 3)
        if saturation != 1.0:
            rgb = ImageEnhance.Color(rgb).enhance(saturation)
        options = {}
        if original.info.get("icc_profile"):
            options["icc_profile"] = original.info["icc_profile"]
        if mime_type == "image/jpeg":
            options.update(quality=95, subsampling=0, optimize=True)
        elif "A" in original.getbands() or "transparency" in original.info:
            rgb.putalpha(rgba.getchannel("A"))
        encoded = io.BytesIO()
        rgb.save(encoded, format=original.format, **options)
    return encoded.getvalue()


def compact_collection(items, retained):
    indices = sorted(retained)
    return [items[index] for index in indices], {old: new for new, old in enumerate(indices)}


def accessor_views(accessor):
    if accessor.bufferView is not None:
        yield accessor.bufferView
    if accessor.sparse is not None:
        yield accessor.sparse.indices.bufferView
        yield accessor.sparse.values.bufferView


def remap_accessor(accessor, view_map):
    if accessor.bufferView is not None:
        accessor.bufferView = view_map[accessor.bufferView]
    if accessor.sparse is not None:
        accessor.sparse.indices.bufferView = view_map[accessor.sparse.indices.bufferView]
        accessor.sparse.values.bufferView = view_map[accessor.sparse.values.bufferView]


def make_unlit(source, brightness, saturation, *, profile="standard"):
    model = copy.deepcopy(source)
    material_extensions = {key for material in source.materials for key in material.extensions}
    stripped_extensions = {key for key in material_extensions if key.startswith("KHR_materials_")}
    supported = stripped_extensions | {UNLIT, TEXTURE_TRANSFORM}
    unsupported = set(source.extensionsUsed) | set(source.extensionsRequired)
    unsupported -= supported
    require(not unsupported, f"Unsupported glTF extensions: {', '.join(sorted(unsupported))}")
    require(model.meshes and all(mesh.primitives for mesh in model.meshes), "GLB has no mesh primitives")
    primitives = [primitive for mesh in model.meshes for primitive in mesh.primitives]
    if any(primitive.material is None for primitive in primitives):
        fallback_index = len(model.materials)
        model.materials.append(Material())
        for primitive in primitives:
            if primitive.material is None:
                primitive.material = fallback_index

    bindings = []
    for index, material in enumerate(model.materials):
        material.name = "PetBodyUnlit" if index == 0 else f"PetBodyUnlit_{index}"
        material.normalTexture = material.occlusionTexture = material.emissiveTexture = None
        material.emissiveFactor = [0.0, 0.0, 0.0]
        material.extensions = {UNLIT: {}}
        if material.pbrMetallicRoughness is None:
            material.pbrMetallicRoughness = PbrMetallicRoughness()
        pbr = material.pbrMetallicRoughness
        pbr.metallicRoughnessTexture = None
        pbr.metallicFactor = 0.0
        pbr.roughnessFactor = 1.0
        if pbr.baseColorTexture is not None:
            bindings.append(pbr.baseColorTexture)

    model.extensionsUsed = [key for key in model.extensionsUsed if key not in stripped_extensions | {UNLIT}]
    model.extensionsUsed.append(UNLIT)
    model.extensionsRequired = [
        key for key in model.extensionsRequired if key not in stripped_extensions
    ]
    model.textures, texture_map = compact_collection(model.textures, {binding.index for binding in bindings})
    for binding in bindings:
        binding.index = texture_map[binding.index]
    model.images, image_map = compact_collection(model.images, {texture.source for texture in model.textures})
    model.samplers, sampler_map = compact_collection(
        model.samplers, {texture.sampler for texture in model.textures if texture.sampler is not None}
    )
    for texture in model.textures:
        texture.source = image_map[texture.source]
        if texture.sampler is not None:
            texture.sampler = sampler_map[texture.sampler]

    # Preserve every original geometry, skin, and animation byte. The writer packs
    # just the retained bufferViews, so discarded normal maps and old color pixels
    # are absent from the final BIN chunk.
    original_image_views = {image.bufferView for image in source.images}
    data_views = {view for accessor in source.accessors for view in accessor_views(accessor)}
    keep = (set(range(len(model.bufferViews))) - original_image_views) | data_views
    model.bufferViews, view_map = compact_collection(model.bufferViews, keep)
    for accessor in model.accessors:
        remap_accessor(accessor, view_map)
    blob = bytearray(source.binary_blob())
    for image in model.images:
        require(image.uri is None and image.bufferView is not None, "Expected an embedded base-color image")
        payload = enhance_image(view_bytes(source, image.bufferView), image.mimeType, brightness, saturation, profile=profile)
        image.bufferView = add_view(model, blob, payload)
    if profile in ("dragon", "gemini", "claude"):
        # Bake two-step shadows in bind pose for the unlit renderer.
        require(len(image_map) == 1, "Toon shading expects one shared base-color atlas")
        atlas_view = source.images[next(iter(image_map))].bufferView
        with Image.open(io.BytesIO(view_bytes(source, atlas_view))) as atlas:
            pixels = np.asarray(atlas.convert("RGB"))
        for primitive in primitives:
            attrs = primitive.attributes
            require(attrs.COLOR_0 is None and attrs.NORMAL is not None, "Toon shading needs normals and unused COLOR_0")
            require(attrs.TEXCOORD_0 is not None, "Toon shading needs atlas UVs")
            normals = read_accessor(source, attrs.NORMAL, 3, (5126,))
            light = normals @ np.array([-0.15, 0.68, 0.72])
            shadow = np.where(light < -0.18, 1.0, np.where(light < 0.35, 0.43, 0.0))
            uv = read_accessor(source, attrs.TEXCOORD_0, 2, (5126,))
            x, y = ((uv % 1.0) * pixels.shape[1::-1]).astype(int).T
            red, green, blue = pixels[y, x].astype(float).T
            if profile == "claude":
                colors = claude_shading(normals, shadow, red, green, blue)
            else:
                # Protect warm skin and gold from the lavender shadow.
                shadow *= np.clip((15 - red + blue) / 15, 0, 1)
                colors = 1.0 - shadow[:, None] * np.array([0.20, 0.30, 0.055])
            if profile == "gemini":
                # Restrict the sheen to blue strands, leaving warm eyes and skin intact.
                hair = np.clip((blue - red - 45) / 55, 0, 1) * np.clip((blue - 150) / 60, 0, 1)
                sheen = np.clip(1 - np.abs(normals[:, 1] - 0.48) / 0.18, 0, 1)
                sheen *= np.clip(normals[:, 2] * 2, 0, 1)
                depth = np.clip((0.82 - light) * 1.3, 0, 1)
                colors *= 1 - (hair * (1 - sheen))[:, None] * [0.58, 0.60, 0.10]
                colors *= 1 - (hair * depth)[:, None] * [0.35, 0.32, 0.28]
                colors = np.clip(colors, 0, 1)
            attrs.COLOR_0 = add_accessor(model, blob, colors, 5126, "VEC3", 34962)
    model.set_binary_blob(blob)
    return model, view_map


def triangles(model, primitive, vertex_count):
    if primitive.indices is None:
        dtype = "<u2" if vertex_count <= 65535 else "<u4"
        indices = np.arange(vertex_count, dtype=dtype)
    else:
        indices = read_accessor(model, primitive.indices, 1, (5121, 5123, 5125)).reshape(-1)
    require(
        primitive.mode in (None, 4) and len(indices) % 3 == 0 and indices.max() < vertex_count,
        "Expected in-range GL_TRIANGLES indices",
    )
    return indices.reshape(-1, 3)


def smooth_normals(positions, normals):
    quantized = np.rint(positions.astype(np.float64) * 100_000).astype(np.int64)
    _, first, group = np.unique(quantized, axis=0, return_index=True, return_inverse=True)
    group = group.reshape(-1)
    summed = np.zeros((len(first), 3), dtype=np.float64)
    np.add.at(summed, group, normals)
    lengths = np.linalg.norm(summed, axis=1)
    # Opposing normals can cancel at a coincident position. Pick one direction
    # for the whole group so its copies still receive the same displacement.
    cancelled = lengths <= 1e-8
    summed[cancelled] = normals[first[cancelled]]
    lengths[cancelled] = np.linalg.norm(summed[cancelled], axis=1)
    require((lengths > 0).all(), "Mesh has a coincident group with no usable normals")
    return (summed / lengths[:, None])[group]


def srgb_hex_to_linear(color):
    color = color.removeprefix("#")
    if len(color) != 6 or any(character not in "0123456789abcdefABCDEF" for character in color):
        raise argparse.ArgumentTypeError("outline color must be a six-digit sRGB hex value")
    srgb = [int(color[start : start + 2], 16) / 255 for start in (0, 2, 4)]
    return [
        channel / 12.92 if channel <= 0.04045 else ((channel + 0.055) / 1.055) ** 2.4
        for channel in srgb
    ] + [1.0]


def add_outline(model, ratio, color):
    blob = bytearray(model.binary_blob())
    material_index = len(model.materials)
    model.materials.append(
        Material(
            name="PetOutlineUnlit",
            doubleSided=False,
            extensions={UNLIT: {}},
            pbrMetallicRoughness=PbrMetallicRoughness(
                baseColorFactor=color, metallicFactor=0.0, roughnessFactor=1.0
            ),
        )
    )
    dimensions = []
    for mesh in model.meshes:
        geometry = {}
        for body in mesh.primitives:
            key = (body.attributes.POSITION, body.attributes.NORMAL)
            require(None not in key, f"Mesh {mesh.name!r} needs POSITION and NORMAL")
            if key not in geometry:
                positions = read_accessor(model, key[0], 3, (5126,))
                normals = read_accessor(model, key[1], 3, (5126,))
                require(
                    len(positions) == len(normals) and np.isfinite(positions).all() and np.isfinite(normals).all(),
                    f"Invalid positions or normals for mesh {mesh.name!r}",
                )
                geometry[key] = positions, normals

        positions = np.concatenate([pair[0] for pair in geometry.values()])
        normals = np.concatenate([pair[1] for pair in geometry.values()])
        height = float(np.ptp(positions[:, 1].astype(np.float64)))
        require(height > 0, f"Mesh {mesh.name!r} has no Y height")
        distance = height * ratio
        dimensions.append((mesh.name or "(unnamed)", height, distance))
        expanded = positions + smooth_normals(positions, normals) * distance
        expanded_accessors = {}
        offset = 0
        for key, (original_positions, _) in geometry.items():
            end = offset + len(original_positions)
            expanded_accessors[key] = add_accessor(model, blob, expanded[offset:end], 5126, "VEC3", 34962)
            offset = end

        hulls = []
        for body in mesh.primitives:
            key = (body.attributes.POSITION, body.attributes.NORMAL)
            faces = triangles(model, body, len(geometry[key][0]))
            component = model.accessors[body.indices].componentType if body.indices is not None else (
                5123 if faces.dtype.itemsize == 2 else 5125
            )
            hull = copy.deepcopy(body)
            hull.attributes.POSITION = expanded_accessors[key]
            hull.indices = add_accessor(model, blob, faces[:, [0, 2, 1]].reshape(-1), component, "SCALAR", 34963)
            hull.material = material_index
            hulls.append(hull)
        mesh.primitives.extend(hulls)
    model.set_binary_blob(blob)
    return dimensions


def validate_output(path, source, body_model, view_map, outline_distances, color):
    model = load_glb(path.read_bytes(), aligned_views=True)
    require(UNLIT in model.extensionsUsed, f"{path.name}: missing {UNLIT}")
    for material in model.materials:
        pbr = material.pbrMetallicRoughness
        require(
            material.extensions.get(UNLIT) == {} and pbr.metallicFactor == 0.0 and pbr.roughnessFactor == 1.0
            and pbr.metallicRoughnessTexture is None and material.normalTexture is None
            and material.occlusionTexture is None and material.emissiveTexture is None,
            f"{path.name}: unexpected PBR settings in {material.name}",
        )
    require(
        model.nodes == source.nodes and model.scenes == source.scenes and model.scene == source.scene
        and model.skins == source.skins and model.animations == source.animations,
        f"{path.name}: changed scene graph, skin, or animation",
    )
    for old, new in view_map.items():
        require(view_bytes(model, new) == view_bytes(source, old), f"{path.name}: modified source bufferView {old}")
    for index, original in enumerate(source.accessors):
        copied = copy.deepcopy(original)
        remap_accessor(copied, view_map)
        require(model.accessors[index] == copied, f"{path.name}: modified source accessor {index}")
    for image in model.images:
        with Image.open(io.BytesIO(view_bytes(model, image.bufferView))) as decoded:
            require(decoded.format == IMAGE_FORMATS[image.mimeType], f"{path.name}: invalid image MIME type")
            decoded.verify()

    require(len(model.meshes) == len(body_model.meshes), f"{path.name}: mesh count changed")
    expected_meshes = json.loads(body_model.gltf_to_json())["meshes"]
    written_meshes = json.loads(model.gltf_to_json())["meshes"]
    for mesh_index, (mesh, body_mesh) in enumerate(zip(model.meshes, body_model.meshes)):
        count = len(body_mesh.primitives)
        written = written_meshes[mesh_index]
        expected = expected_meshes[mesh_index]
        require(
            {**written, "primitives": written["primitives"][:count]} == expected
            and len(mesh.primitives) == count * (2 if outline_distances else 1),
            f"{path.name}: changed source primitives or unexpected outline count",
        )
        for body, hull in zip(body_mesh.primitives, mesh.primitives[count:]):
            material = model.materials[hull.material]
            require(
                material.name == "PetOutlineUnlit" and material.doubleSided is False
                and material.pbrMetallicRoughness.baseColorFactor == color,
                f"{path.name}: invalid outline material",
            )
            attributes = copy.deepcopy(body.attributes)
            attributes.POSITION = hull.attributes.POSITION
            require(
                vars(hull.attributes) == vars(attributes) and hull.targets == body.targets,
                f"{path.name}: outline changed UVs, skin attributes, or morph targets",
            )
            if any(node.mesh == mesh_index and node.skin is not None for node in model.nodes):
                require(
                    hull.attributes.JOINTS_0 is not None and hull.attributes.WEIGHTS_0 is not None,
                    f"{path.name}: outline has no skin attributes",
                )
            original = read_accessor(model, body.attributes.POSITION, 3, (5126,))
            expanded = read_accessor(model, hull.attributes.POSITION, 3, (5126,))
            position_accessor = model.accessors[hull.attributes.POSITION]
            distance = outline_distances[mesh_index][2]
            require(
                len(expanded) == len(original) and position_accessor.min == expanded.min(axis=0).tolist()
                and position_accessor.max == expanded.max(axis=0).tolist()
                and np.allclose(np.linalg.norm(expanded - original, axis=1), distance, atol=1e-7, rtol=1e-4),
                f"{path.name}: outline POSITION bounds or extrusion distance is wrong",
            )
            require(
                np.array_equal(triangles(model, hull, len(expanded)), triangles(model, body, len(original))[:, [0, 2, 1]]),
                f"{path.name}: outline winding is not reversed",
            )
    return model


def summarize(path, model):
    primitives = [primitive for mesh in model.meshes for primitive in mesh.primitives]
    vertices = sum(model.accessors[primitive.attributes.POSITION].count for primitive in primitives)
    faces = sum(
        model.accessors[primitive.indices if primitive.indices is not None else primitive.attributes.POSITION].count // 3
        for primitive in primitives
    )
    materials = ", ".join(material.name for material in model.materials)
    print(f"{path} | {path.stat().st_size:,} bytes | {vertices:,} vertices | {faces:,} triangles | {materials}")
    for animation in model.animations:
        last_key = max(float(read_accessor(model, sampler.input, 1, (5126,)).max()) for sampler in animation.samplers)
        print(f"  Animation {animation.name!r}: {last_key:.6f} s, {len(animation.channels)} channels")
    print(f"  Skins: {len(model.skins)}; joints per skin: {[len(skin.joints) for skin in model.skins]}")


def positive_float(value):
    number = float(value)
    if not math.isfinite(number) or number <= 0:
        raise argparse.ArgumentTypeError("expected a finite positive number")
    return number


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("-i", "--input", type=Path, default=DEFAULT_INPUT, help="source GLB")
    parser.add_argument("-o", "--output-dir", type=Path, default=DEFAULT_OUTPUT, help="directory for both variants")
    parser.add_argument("--output-prefix", default="deepseek_pet", help="prefix for _toon.glb and _unlit.glb")
    presets = {"chatgpt_pet": "dragon", "gemini_pet": "gemini", "claude_pet": "claude"}
    outlines = {"dragon": (0.0029, "#44265E"), "gemini": (0.003, "#21194B"), "claude": (0.0038, "#45190F")}
    parser.add_argument("--outline-ratio", type=positive_float, help="override profile outline as a fraction of Y height")
    parser.add_argument("--tone-profile", choices=("standard", "pale", "saturation-only", *presets.values()),
                        help="defaults to the matching character preset, standard otherwise")
    parser.add_argument("-b", "--brightness", type=positive_float, help="brightness gain (standard: 1.08, otherwise: 1.0)")
    parser.add_argument("-s", "--saturation", type=positive_float, help="saturation gain (standard: 1.10, pale: 1.0, saturation-only: 1.12)")
    parser.add_argument("-c", "--outline-color", type=srgb_hex_to_linear, help="override profile outline with an sRGB hex color")
    args = parser.parse_args()

    try:
        require(
            args.output_prefix not in ("", ".", "..") and not any(separator in args.output_prefix for separator in ("/", "\\")),
            "output prefix must be a filename prefix",
        )
        input_path = args.input.resolve(strict=True)
        output_dir = args.output_dir.resolve()
        unlit_path = output_dir / f"{args.output_prefix}_unlit.glb"
        toon_path = output_dir / f"{args.output_prefix}_toon.glb"
        for path in (unlit_path, toon_path):
            require(
                path.resolve() != input_path and not (path.exists() and path.samefile(input_path)),
                f"Output would overwrite the source GLB: {path}",
            )
        original = input_path.read_bytes()
        digest = hashlib.sha256(original).hexdigest()
        source = load_glb(original)
        profile = args.tone_profile or presets.get(args.output_prefix, "standard")
        ratio, color = outlines.get(profile, (0.0055, "#1B264F"))
        args.outline_ratio = args.outline_ratio or ratio
        args.outline_color = args.outline_color or srgb_hex_to_linear(color)
        brightness = args.brightness or (1.08 if profile == "standard" else 1.0)
        saturation = args.saturation or {"standard": 1.10, "saturation-only": 1.12, "gemini": 1.14}.get(profile, 1.0)
        unlit, view_map = make_unlit(source, brightness, saturation, profile=profile)
        toon = copy.deepcopy(unlit)
        dimensions = add_outline(toon, args.outline_ratio, args.outline_color)
        output_dir.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix=".toon-", dir=output_dir) as temp_dir:
            temporary_unlit = Path(temp_dir) / unlit_path.name
            temporary_toon = Path(temp_dir) / toon_path.name
            unlit.save_binary(temporary_unlit)
            toon.save_binary(temporary_toon)
            unlit_result = validate_output(temporary_unlit, source, unlit, view_map, [], args.outline_color)
            toon_result = validate_output(temporary_toon, source, unlit, view_map, dimensions, args.outline_color)
            require(hashlib.sha256(input_path.read_bytes()).hexdigest() == digest, "Input GLB changed during processing")
            temporary_unlit.replace(unlit_path)
            temporary_toon.replace(toon_path)
        require(hashlib.sha256(input_path.read_bytes()).hexdigest() == digest, "Input GLB changed during publication")
        summarize(toon_path, toon_result)
        summarize(unlit_path, unlit_result)
        for name, height, distance in dimensions:
            print(f"{name} | Y height: {height:.9f} m | outline: {distance:.9f} m ({args.outline_ratio:.3%})")
        print(f"Outline linear RGBA: {args.outline_color}")
        print(f"Source SHA-256 unchanged: {digest}")
    except (ValueError, OSError, IndexError, KeyError) as error:
        parser.exit(1, f"toon_postprocess: {error}\n")


if __name__ == "__main__":
    main()
