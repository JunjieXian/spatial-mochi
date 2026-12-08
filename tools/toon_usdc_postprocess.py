#!/usr/bin/env python3
"""Post-process Environment_v1.usdc into anime-cel Unlit style with #1B264F outlines.

Reads a source USDC (read-only), generates clean procedural anime textures, converts
all materials to Spatial Editor 6.3 native ShaderGraph Unlit (ND__unlit_surfaceshader),
removes embedded DomeLight, adds clean UVs where missing, and appends smooth-normal
inverted-hull outline meshes (<Name>_Outline) with reversed winding and backface culling.

Run with:
    uv run --with usd-core --with numpy --with pillow python tools/toon_usdc_postprocess.py
"""

from __future__ import annotations

import argparse
from collections import defaultdict
import gc
import hashlib
import math
from pathlib import Path
import tempfile
import uuid

import numpy as np
from PIL import Image, ImageDraw, ImageFilter
from pxr import Gf, Sdf, Usd, UsdGeom, UsdShade, Vt


ROOT = Path(__file__).resolve().parent.parent
DEFAULT_INPUT = ROOT / "assets/Environment_v1.usdc"
DEFAULT_OUTPUT = ROOT / "spatial-app/editor-scene/Sources/Assets/ItemProps/Environment_v1.usdc"

OUTLINE_MATERIAL_NAME = "Mat_Toon_Outline"
OUTLINE_HEX_DEFAULT = "#1B264F"

# Reference-matched sRGB hex palette for all 24 existing materials.
# Textured materials bake these exact base tones into their 512x512 sRGB PNGs.
MATERIAL_SPECS: dict[str, dict] = {
    # Rug
    "Mat_Rug_Body": {"hex": "#7285B5", "texture": "toon_rug_body.png", "wrap": "periodic"},
    "Mat_Rug_Border": {"hex": "#EDE8DF"},
    "Mat_Rug_Stitch": {"hex": "#F5F2EB"},
    # Plant
    "Mat_Ceramic_Pot": {"hex": "#EFE4D6"},
    "Mat_Plant_Soil": {"hex": "#6B4E38"},
    "Mat_Plant_Stem": {"hex": "#6E9A4E"},
    "Mat_Plant_Leaf": {"hex": "#6F9E54", "texture": "toon_plant_leaf.png", "wrap": "clamp"},
    # Desk & Chair
    "Mat_Wood_Honey": {"hex": "#EEA957", "texture": "toon_wood_honey.png", "wrap": "periodic"},
    "Mat_Cream_Frame": {"hex": "#EFE7DA"},
    "Mat_SlateBlue_Foot": {"hex": "#6B82A1"},
    "Mat_Chair_Fabric": {"hex": "#6F8FA6", "texture": "toon_chair_fabric.png", "wrap": "periodic"},
    "Mat_Chair_Piping": {"hex": "#4E677D"},
    # Monitor & UI
    "Mat_Monitor_Screen": {"hex": "#2E3C57"},
    "Mat_UI_Gold": {"hex": "#F4B049"},
    "Mat_UI_Badge": {"hex": "#596D8E"},
    "Mat_UI_White": {"hex": "#F7F9FC"},
    "Mat_UI_Bar": {"hex": "#8798B4"},
    # Keyboard / Mouse / Mug / Books
    "Mat_Keycap_Ivory": {"hex": "#F5EFE4"},
    "Mat_Periwinkle_Blue": {"hex": "#8DAAD0"},
    "Mat_Mug_Water": {"hex": "#A9CBE8", "opacity": 0.84, "transparent": True},
    "Mat_Book_Slate": {"hex": "#8EA5C4"},
    "Mat_Book_Navy": {"hex": "#3B5077"},
    "Mat_Book_Pages": {"hex": "#EFE8DA"},
    "Mat_Book_GoldTrim": {"hex": "#E4B45E"},
}

# Thin decals, stitches, trims, water, and recessed soil are exempt from inverted-hull outlines.
OUTLINE_EXEMPT_SUBSETS = frozenset(
    {
        "Mat_UI_Gold",
        "Mat_UI_Badge",
        "Mat_UI_White",
        "Mat_UI_Bar",
        "Mat_Rug_Stitch",
        "Mat_Mug_Water",
        "Mat_Book_GoldTrim",
        "Mat_Chair_Piping",
        "Mat_Plant_Soil",
    }
)

# Local-space extrusion distances (world scale in Default.usda is 0.12).
DEFAULT_MESH_OUTLINE_OFFSET: dict[str, float] = {
    "Rug_Mesh": 0.0065,
    "Desk_Mesh": 0.0060,
    "Chair_Mesh": 0.0055,
    "Monitor_Mesh": 0.0050,
    "Mouse_Mesh": 0.0038,
    "Mug_Mesh": 0.0038,
    "Book_Bottom_Mesh": 0.0038,
    "Book_Top_Mesh": 0.0038,
    "Keyboard_Mesh": 0.0035,
    "Plant_Mesh": 0.0060,
}

# Per-(mesh, subset) overrides to keep small details (keycaps, scroll wheel, leaves) crisp.
SUBSET_OUTLINE_OVERRIDES: dict[tuple[str, str], float] = {
    ("Keyboard_Mesh", "Mat_Keycap_Ivory"): 0.0012,
    ("Mouse_Mesh", "Mat_Cream_Frame"): 0.0015,
    ("Plant_Mesh", "Mat_Plant_Leaf"): 0.0020,
    ("Plant_Mesh", "Mat_Plant_Stem"): 0.0026,
    ("Plant_Mesh", "Mat_Ceramic_Pot"): 0.0060,
}


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def srgb_to_linear_channel(c: float) -> float:
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def hex_to_srgb_rgb(color: str) -> tuple[int, int, int]:
    cleaned = color.strip().removeprefix("#")
    if len(cleaned) != 6 or any(ch not in "0123456789abcdefABCDEF" for ch in cleaned):
        raise ValueError(f"Expected 6-digit hex color, got {color!r}")
    return (
        int(cleaned[0:2], 16),
        int(cleaned[2:4], 16),
        int(cleaned[4:6], 16),
    )


def hex_to_linear_vec3(color: str) -> Gf.Vec3f:
    r, g, b = hex_to_srgb_rgb(color)
    return Gf.Vec3f(
        srgb_to_linear_channel(r / 255.0),
        srgb_to_linear_channel(g / 255.0),
        srgb_to_linear_channel(b / 255.0),
    )


def save_png_clean(arr: np.ndarray, path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    clamped = np.clip(np.rint(arr), 0, 255).astype(np.uint8)
    Image.fromarray(clamped, mode="RGB").save(path, format="PNG", optimize=True)


def generate_rug_texture(path: Path, size: int = 512) -> None:
    """Cozy soft denim-blue knitted weave (#7285B5), seamless tileable."""
    base = np.array(hex_to_srgb_rgb("#7285B5"), dtype=np.float32)
    y, x = np.mgrid[0:size, 0:size].astype(np.float32)
    u = x / size
    v = y / size

    # Seamless 16x16 knitted stitch cells with gentle alternating slant
    cells_u = 16.0
    cells_v = 16.0
    cu = (u * cells_u) % 1.0
    cv = (v * cells_v) % 1.0
    col_idx = np.floor(u * cells_u)
    row_idx = np.floor(v * cells_v)

    # Soft herringbone/knit loop modulation
    half_parity = ((cu > 0.5).astype(np.float32) * 2.0 - 1.0)
    phase = (cv + half_parity * 0.22 * (np.abs(cu - 0.5) * 2.0)) % 1.0
    rib = 0.5 + 0.5 * np.cos(2.0 * np.pi * (cu - 0.25))
    stitch = np.sin(np.pi * phase) * (0.65 + 0.35 * rib)

    # Subtle macro warp-weft warmth variation (periodic in [0, 1])
    macro = (
        0.5 * np.sin(2.0 * np.pi * u * 2.0 + 0.4 * np.sin(2.0 * np.pi * v * 3.0))
        + 0.5 * np.cos(2.0 * np.pi * v * 3.0)
    )
    row_var = 0.35 * np.sin(2.0 * np.pi * row_idx / cells_v * 4.0 + col_idx * 0.5)

    # Blend gentle light & shadow knit tones around #7285B5
    light = np.array([130.0, 149.0, 198.0], dtype=np.float32)
    shadow = np.array([99.0, 117.0, 165.0], dtype=np.float32)
    t = np.clip(0.42 + 0.36 * stitch + 0.08 * macro + 0.05 * row_var, 0.0, 1.0)
    img = shadow[None, None, :] * (1.0 - t[..., None]) + light[None, None, :] * t[..., None]
    # Pull average strictly toward target base color
    img = img * 0.65 + base[None, None, :] * 0.35

    pil = Image.fromarray(np.clip(np.rint(img), 0, 255).astype(np.uint8), mode="RGB")
    pil = pil.filter(ImageFilter.GaussianBlur(radius=0.7))
    pil.save(path, format="PNG", optimize=True)


def generate_wood_texture(path: Path, size: int = 512) -> None:
    """Warm honey-cream illustrated wood grain (#F3B867 ~ #E5A04E), seamless tileable."""
    y, x = np.mgrid[0:size, 0:size].astype(np.float32)
    u = x / size
    v = y / size

    # Soft horizontal grain waves (periodic in U and V)
    warp = (
        0.045 * np.sin(2.0 * np.pi * (u * 1.0 + 0.15))
        + 0.025 * np.sin(2.0 * np.pi * (u * 2.0 - 0.3))
        + 0.012 * np.cos(2.0 * np.pi * (u * 3.0 + v * 1.0))
    )
    vv = v + warp
    rings = (
        0.55 * np.sin(2.0 * np.pi * vv * 7.0)
        + 0.30 * np.sin(2.0 * np.pi * vv * 14.0 + 0.8)
        + 0.15 * np.cos(2.0 * np.pi * (vv * 21.0 + u * 2.0))
    )
    # Softly flatten peaks for cozy anime illustration look (no harsh dark bands)
    grain = 0.5 + 0.5 * np.tanh(rings * 1.1)

    # Gentle horizontal plank division at v=0.5 & v=0.0 (extremely subtle)
    plank_dist = np.minimum(np.abs(v - 0.5), np.minimum(v, 1.0 - v))
    seam = np.exp(-((plank_dist * 45.0) ** 2)) * 0.28

    honey_light = np.array(hex_to_srgb_rgb("#F6C174"), dtype=np.float32)
    honey_dark = np.array(hex_to_srgb_rgb("#E5A04E"), dtype=np.float32)
    t = np.clip(0.22 + 0.68 * grain - seam, 0.0, 1.0)
    img = honey_dark[None, None, :] * (1.0 - t[..., None]) + honey_light[None, None, :] * t[..., None]

    pil = Image.fromarray(np.clip(np.rint(img), 0, 255).astype(np.uint8), mode="RGB")
    pil = pil.filter(ImageFilter.GaussianBlur(radius=0.8))
    pil.save(path, format="PNG", optimize=True)


def generate_plant_leaf_texture(path: Path, size: int = 512) -> None:
    """Soft olive-to-tender-green leaf gradient with delicate pale-green midrib.

    USD V=0 (leaf base) maps to PNG bottom (row = size-1);
    USD V=1 (leaf tip) maps to PNG top (row = 0).
    U=0.5 is the leaf centerline/midrib.
    """
    row, col = np.mgrid[0:size, 0:size].astype(np.float32)
    u = col / (size - 1.0)
    v = 1.0 - row / (size - 1.0)  # v=0 at bottom, v=1 at top

    # Base gradient from olive base (#4E7A3A) to tender leaf tip (#7DB05F)
    olive = np.array(hex_to_srgb_rgb("#4E7A3A"), dtype=np.float32)
    mid_green = np.array(hex_to_srgb_rgb("#6B9B50"), dtype=np.float32)
    tip_green = np.array(hex_to_srgb_rgb("#82B364"), dtype=np.float32)

    v_smooth = np.clip(v, 0.0, 1.0)
    base_col = np.where(
        v_smooth[..., None] < 0.55,
        olive[None, None, :] * (1.0 - v_smooth[..., None] / 0.55)
        + mid_green[None, None, :] * (v_smooth[..., None] / 0.55),
        mid_green[None, None, :] * (1.0 - (v_smooth[..., None] - 0.55) / 0.45)
        + tip_green[None, None, :] * ((v_smooth[..., None] - 0.55) / 0.45),
    )

    # Gentle edge shading toward u=0 and u=1 (gives subtle cel volume)
    edge_dist = np.abs(u - 0.5) * 2.0
    edge_shade = 1.0 - 0.12 * (edge_dist ** 2.2)
    img = base_col * edge_shade[..., None]

    # Delicate central midrib at u=0.5 tapering from base (v=0.02) toward tip (v=0.90)
    vein_col = np.array(hex_to_srgb_rgb("#96C374"), dtype=np.float32)
    half_width = 0.016 * (1.0 - 0.78 * np.clip(v, 0.0, 1.0)) + 0.003
    midrib_mask = np.exp(-(((u - 0.5) / half_width) ** 2))
    midrib_mask *= np.clip((0.93 - v) * 8.0, 0.0, 1.0) * np.clip((v - 0.01) * 15.0, 0.0, 1.0)

    # Subtle curved lateral veins branching outward and upward from midrib
    lateral_mask = np.zeros_like(u)
    for v0 in (0.18, 0.34, 0.50, 0.66, 0.80):
        # Curve: v_curve(du) = v0 + 0.14 * |u - 0.5|^1.25
        du = np.abs(u - 0.5)
        v_curve = v0 + 0.22 * (du ** 1.15)
        fade_u = np.clip((du - 0.01) * 18.0, 0.0, 1.0) * np.clip((0.40 - du) * 5.0, 0.0, 1.0)
        line = np.exp(-(((v - v_curve) / 0.009) ** 2)) * fade_u
        lateral_mask = np.maximum(lateral_mask, line * 0.38)

    vein_alpha = np.clip(midrib_mask * 0.72 + lateral_mask * 0.45, 0.0, 0.75)
    img = img * (1.0 - vein_alpha[..., None]) + vein_col[None, None, :] * vein_alpha[..., None]

    pil = Image.fromarray(np.clip(np.rint(img), 0, 255).astype(np.uint8), mode="RGB")
    pil = pil.filter(ImageFilter.GaussianBlur(radius=0.6))
    pil.save(path, format="PNG", optimize=True)


def generate_chair_fabric_texture(path: Path, size: int = 512) -> None:
    """Soft Morandi dusty slate-blue woven upholstery (#6F8FA6), seamless tileable."""
    base = np.array(hex_to_srgb_rgb("#6F8FA6"), dtype=np.float32)
    y, x = np.mgrid[0:size, 0:size].astype(np.float32)
    u = x / size
    v = y / size

    # Fine 32x32 linen weave
    w1 = np.sin(2.0 * np.pi * u * 32.0) * np.cos(2.0 * np.pi * v * 32.0)
    w2 = 0.5 * np.sin(2.0 * np.pi * (u + v) * 16.0)
    soft = 0.4 * np.sin(2.0 * np.pi * u * 2.0) * np.sin(2.0 * np.pi * v * 2.0)

    light = np.array(hex_to_srgb_rgb("#7C9CB3"), dtype=np.float32)
    dark = np.array(hex_to_srgb_rgb("#628198"), dtype=np.float32)
    t = np.clip(0.50 + 0.26 * w1 + 0.10 * w2 + 0.06 * soft, 0.0, 1.0)
    img = dark[None, None, :] * (1.0 - t[..., None]) + light[None, None, :] * t[..., None]
    img = img * 0.65 + base[None, None, :] * 0.35

    pil = Image.fromarray(np.clip(np.rint(img), 0, 255).astype(np.uint8), mode="RGB")
    pil = pil.filter(ImageFilter.GaussianBlur(radius=0.6))
    pil.save(path, format="PNG", optimize=True)


def generate_all_textures(textures_dir: Path) -> dict[str, Path]:
    generators = {
        "toon_rug_body.png": generate_rug_texture,
        "toon_wood_honey.png": generate_wood_texture,
        "toon_plant_leaf.png": generate_plant_leaf_texture,
        "toon_chair_fabric.png": generate_chair_fabric_texture,
    }
    outputs: dict[str, Path] = {}
    for filename, fn in generators.items():
        out_path = textures_dir / filename
        fn(out_path)
        outputs[filename] = out_path
    return outputs


def clear_material_children_and_legacy_outputs(mat_prim: Usd.Prim) -> None:
    for child in list(mat_prim.GetChildren()):
        mat_prim.GetStage().RemovePrim(child.GetPath())
    for attr_name in ("outputs:surface", "outputs:displacement", "outputs:volume"):
        if mat_prim.HasAttribute(attr_name):
            mat_prim.RemoveProperty(attr_name)


def configure_unlit_material(
    stage: Usd.Stage,
    mat_prim: Usd.Prim,
    *,
    hex_color: str,
    texture_rel_path: str | None = None,
    wrap_mode: str = "periodic",
    opacity: float = 1.0,
    transparent: bool = False,
) -> None:
    clear_material_children_and_legacy_outputs(mat_prim)
    mat_name = mat_prim.GetName()
    guid = str(uuid.uuid5(uuid.NAMESPACE_DNS, f"spatialpet.toon.{mat_name}"))

    mat_prim.SetCustomData(
        {
            "applyToneMapping": False,
            "blendingMode": "TRANSPARENT" if transparent else "OPAQUE",
            "cullingMode": "BACK",
            "depthTest": True,
            "depthWrite": not transparent,
            "materialType": "SHADER_GRAPH",
            "opacityThreshold": 0.0,
            "shaderGraphGuid": guid,
        }
    )

    mat = UsdShade.Material(mat_prim)
    unlit_path = mat_prim.GetPath().AppendChild("UnlitSurface")
    unlit_shader = UsdShade.Shader.Define(stage, unlit_path)
    unlit_shader.CreateIdAttr("ND__unlit_surfaceshader")
    unlit_shader.CreateInput("opacity", Sdf.ValueTypeNames.Float).Set(float(opacity))
    unlit_shader.CreateInput("opacityThreshold", Sdf.ValueTypeNames.Float).Set(0.0)
    unlit_shader.CreateInput("applyPostProcessToneMap", Sdf.ValueTypeNames.Bool).Set(False)
    unlit_shader.CreateInput("hasPremultipliedAlpha", Sdf.ValueTypeNames.Bool).Set(False)
    unlit_out = unlit_shader.CreateOutput("out", Sdf.ValueTypeNames.Token)

    color_input = unlit_shader.CreateInput("color", Sdf.ValueTypeNames.Color3f)
    if texture_rel_path is not None:
        texcoord_shader = UsdShade.Shader.Define(stage, mat_prim.GetPath().AppendChild("TexCoord"))
        texcoord_shader.CreateIdAttr("ND_texcoord_vector2")
        texcoord_shader.CreateInput("index", Sdf.ValueTypeNames.Int).Set(0)
        texcoord_out = texcoord_shader.CreateOutput("out", Sdf.ValueTypeNames.Float2)

        img_shader = UsdShade.Shader.Define(stage, mat_prim.GetPath().AppendChild("ImageTex"))
        img_shader.CreateIdAttr("ND_image_color3")
        file_input = img_shader.CreateInput("file", Sdf.ValueTypeNames.Asset)
        file_input.Set(Sdf.AssetPath(texture_rel_path))
        file_input.GetAttr().SetColorSpace("srgb_texture")
        img_shader.CreateInput("texcoord", Sdf.ValueTypeNames.Float2).ConnectToSource(texcoord_out)
        img_shader.CreateInput("uaddressmode", Sdf.ValueTypeNames.String).Set(wrap_mode)
        img_shader.CreateInput("vaddressmode", Sdf.ValueTypeNames.String).Set(wrap_mode)
        img_shader.CreateInput("filtertype", Sdf.ValueTypeNames.String).Set("linear")
        img_out = img_shader.CreateOutput("out", Sdf.ValueTypeNames.Color3f)

        color_input.ConnectToSource(img_out)
    else:
        color_input.Set(hex_to_linear_vec3(hex_color))
        color_input.GetAttr().SetColorSpace("lin_srgb")

    mtlx_surface_out = mat.CreateOutput("mtlx:surface", Sdf.ValueTypeNames.Token)
    mtlx_surface_out.ConnectToSource(unlit_out)
    mat.CreateOutput("spatial:vertex", Sdf.ValueTypeNames.Token)


def polygon_newell_vector(ring: np.ndarray) -> np.ndarray:
    """Return 2 * area * unit_normal (unnormalized Newell sum) for an N-gon ring."""
    if len(ring) < 3:
        return np.zeros(3, dtype=np.float64)
    nxt = np.roll(ring, -1, axis=0)
    return 0.5 * np.sum(np.cross(ring, nxt), axis=0)


def build_face_subset_map(mesh: UsdGeom.Mesh, face_count: int) -> list[str]:
    mapping = ["_default"] * face_count
    for subset in UsdGeom.Subset.GetAllGeomSubsets(mesh):
        sub_name = subset.GetPrim().GetName()
        for f in subset.GetIndicesAttr().Get() or ():
            mapping[int(f)] = sub_name
    return mapping


def apply_mesh_uvs(stage: Usd.Stage) -> None:
    """Author clean faceVarying primvars:st for textured meshes (Rug, Desk, Chair, Plant)."""
    # 1. Rug_Mesh: planar XY tiling across the blue rug body
    rug_prim = stage.GetPrimAtPath("/root/Rug/Rug_Mesh")
    rug_mesh = UsdGeom.Mesh(rug_prim)
    pts = np.array(rug_mesh.GetPointsAttr().Get(), dtype=np.float64)
    fvc = np.array(rug_mesh.GetFaceVertexCountsAttr().Get(), dtype=np.int64)
    fvi = np.array(rug_mesh.GetFaceVertexIndicesAttr().Get(), dtype=np.int64)
    fv_pts = pts[fvi]
    rug_u = (fv_pts[:, 0] + 1.621) / 3.242 * 4.5
    rug_v = (fv_pts[:, 1] + 0.971) / 1.942 * 2.7
    rug_st = np.column_stack([rug_u, rug_v]).astype(np.float32)
    pv = UsdGeom.PrimvarsAPI(rug_prim).CreatePrimvar(
        "st", Sdf.ValueTypeNames.TexCoord2fArray, UsdGeom.Tokens.faceVarying
    )
    pv.Set(Vt.Vec2fArray.FromNumpy(rug_st))

    # 2. Desk_Mesh & 3. Chair_Mesh: triplanar projection aligned to local axes
    def write_triplanar_uv(mesh_path: str, subset_tile_sizes: dict[str, float], default_tile: float) -> None:
        prim = stage.GetPrimAtPath(mesh_path)
        mesh = UsdGeom.Mesh(prim)
        m_pts = np.array(mesh.GetPointsAttr().Get(), dtype=np.float64)
        m_fvc = np.array(mesh.GetFaceVertexCountsAttr().Get(), dtype=np.int64)
        m_fvi = np.array(mesh.GetFaceVertexIndicesAttr().Get(), dtype=np.int64)
        starts = np.concatenate([[0], np.cumsum(m_fvc[:-1])])
        f2sub = build_face_subset_map(mesh, len(m_fvc))
        st = np.zeros((len(m_fvi), 2), dtype=np.float32)

        for f in range(len(m_fvc)):
            s, c = int(starts[f]), int(m_fvc[f])
            ring = m_pts[m_fvi[s : s + c]]
            n = np.abs(polygon_newell_vector(ring))
            tile = subset_tile_sizes.get(f2sub[f], default_tile)
            if n[2] >= n[0] and n[2] >= n[1]:
                uv = ring[:, :2] / tile
            elif n[1] >= n[0]:
                uv = ring[:, [0, 2]] / tile
            else:
                uv = ring[:, [1, 2]] / tile
            st[s : s + c] = uv.astype(np.float32)

        primvar = UsdGeom.PrimvarsAPI(prim).CreatePrimvar(
            "st", Sdf.ValueTypeNames.TexCoord2fArray, UsdGeom.Tokens.faceVarying
        )
        primvar.Set(Vt.Vec2fArray.FromNumpy(st))

    write_triplanar_uv("/root/Desk/Desk_Mesh", {"Mat_Wood_Honey": 0.45}, 0.45)
    write_triplanar_uv(
        "/root/Chair/Chair_Mesh",
        {"Mat_Wood_Honey": 0.35, "Mat_Chair_Fabric": 0.18},
        0.30,
    )

    # 4. Plant_Mesh: copy existing indexed faceVarying UVMap into flat faceVarying primvars:st
    plant_prim = stage.GetPrimAtPath("/root/Plant/Plant_Mesh")
    uv_map_pv = UsdGeom.PrimvarsAPI(plant_prim).GetPrimvar("UVMap")
    require(bool(uv_map_pv and uv_map_pv.HasValue()), "Plant_Mesh missing UVMap primvar")
    uv_vals = np.array(uv_map_pv.Get(), dtype=np.float32)
    if uv_map_pv.IsIndexed():
        uv_idx = np.array(uv_map_pv.GetIndices(), dtype=np.int64)
        plant_st = uv_vals[uv_idx]
    else:
        plant_st = uv_vals
    plant_st = np.clip(plant_st, 0.0, 1.0).astype(np.float32)
    st_pv = UsdGeom.PrimvarsAPI(plant_prim).CreatePrimvar(
        "st", Sdf.ValueTypeNames.TexCoord2fArray, UsdGeom.Tokens.faceVarying
    )
    st_pv.Set(Vt.Vec2fArray.FromNumpy(plant_st))


def compute_smooth_vertex_normals(
    pts: np.ndarray,
    fvc: np.ndarray,
    fvi: np.ndarray,
) -> tuple[np.ndarray, np.ndarray]:
    """Compute area-weighted smooth normals grouped by quantized vertex position.

    Returns (smooth_normals_per_vertex, inverse_group_indices).
    """
    starts = np.concatenate([[0], np.cumsum(fvc[:-1])])
    vert_accum = np.zeros_like(pts, dtype=np.float64)
    fallback_face_norm = np.zeros_like(pts, dtype=np.float64)

    for f in range(len(fvc)):
        s, c = int(starts[f]), int(fvc[f])
        vs = fvi[s : s + c]
        fn = polygon_newell_vector(pts[vs])
        vert_accum[vs] += fn
        fn_len = np.linalg.norm(fn)
        if fn_len > 1e-12:
            unit_fn = fn / fn_len
            for v in vs:
                if np.linalg.norm(fallback_face_norm[v]) == 0.0:
                    fallback_face_norm[v] = unit_fn

    quantized = np.rint(pts.astype(np.float64) * 100_000.0).astype(np.int64)
    _, first, group = np.unique(quantized, axis=0, return_index=True, return_inverse=True)
    group = group.reshape(-1)
    summed = np.zeros((len(first), 3), dtype=np.float64)
    np.add.at(summed, group, vert_accum)
    lengths = np.linalg.norm(summed, axis=1)

    cancelled = lengths <= 1e-10
    if cancelled.any():
        # Fall back to first usable face normal in the coincident group
        group_fallback = np.zeros((len(first), 3), dtype=np.float64)
        for v_idx, g_idx in enumerate(group):
            if np.linalg.norm(group_fallback[g_idx]) == 0.0 and np.linalg.norm(fallback_face_norm[v_idx]) > 0.0:
                group_fallback[g_idx] = fallback_face_norm[v_idx]
        summed[cancelled] = group_fallback[cancelled]
        lengths = np.linalg.norm(summed, axis=1)
        still_zero = lengths <= 1e-10
        if still_zero.any():
            summed[still_zero] = np.array([0.0, 0.0, 1.0])
            lengths[still_zero] = 1.0

    unit_group_normals = summed / lengths[:, None]
    return unit_group_normals[group], group


def add_outline_meshes(
    stage: Usd.Stage,
    outline_mat_path: Sdf.Path,
    outline_scale: float,
) -> list[tuple[str, int, int, float, float]]:
    """Create <Parent>_Outline sibling meshes with smooth-normal extrusion & reversed winding."""
    summaries: list[tuple[str, int, int, float, float]] = []
    source_meshes = [p for p in stage.Traverse() if p.GetTypeName() == "Mesh" and not p.GetName().endswith("_Outline")]

    for mesh_prim in source_meshes:
        mesh_name = mesh_prim.GetName()
        parent_prim = mesh_prim.GetParent()
        outline_name = f"{parent_prim.GetName()}_Outline"
        outline_path = parent_prim.GetPath().AppendChild(outline_name)

        mesh = UsdGeom.Mesh(mesh_prim)
        pts = np.array(mesh.GetPointsAttr().Get(), dtype=np.float64)
        fvc = np.array(mesh.GetFaceVertexCountsAttr().Get(), dtype=np.int64)
        fvi = np.array(mesh.GetFaceVertexIndicesAttr().Get(), dtype=np.int64)
        starts = np.concatenate([[0], np.cumsum(fvc[:-1])])

        f2sub = build_face_subset_map(mesh, len(fvc))
        smooth_n, group = compute_smooth_vertex_normals(pts, fvc, fvi)

        base_dist = DEFAULT_MESH_OUTLINE_OFFSET[mesh_name] * outline_scale
        included_faces: list[int] = []
        group_max_dist = np.zeros(int(group.max()) + 1, dtype=np.float64)

        for f in range(len(fvc)):
            sub_name = f2sub[f]
            if sub_name in OUTLINE_EXEMPT_SUBSETS:
                continue
            dist = SUBSET_OUTLINE_OVERRIDES.get((mesh_name, sub_name), base_dist / outline_scale) * outline_scale
            included_faces.append(f)
            s, c = int(starts[f]), int(fvc[f])
            g_ids = group[fvi[s : s + c]]
            np.maximum.at(group_max_dist, g_ids, dist)

        require(bool(included_faces), f"No outline faces selected for {mesh_name}")

        # Collect compacted vertex indices referenced by included faces
        used_mask = np.zeros(len(pts), dtype=bool)
        new_fvc: list[int] = []
        rev_faces: list[np.ndarray] = []
        for f in included_faces:
            s, c = int(starts[f]), int(fvc[f])
            vs = fvi[s : s + c]
            used_mask[vs] = True
            new_fvc.append(c)
            rev_faces.append(vs[::-1])

        old_to_new = np.full(len(pts), -1, dtype=np.int64)
        kept_indices = np.flatnonzero(used_mask)
        old_to_new[kept_indices] = np.arange(len(kept_indices), dtype=np.int64)

        kept_dists = group_max_dist[group[kept_indices]]
        out_pts = (pts[kept_indices] + smooth_n[kept_indices] * kept_dists[:, None]).astype(np.float32)
        out_norms = (-smooth_n[kept_indices]).astype(np.float32)
        out_fvi = old_to_new[np.concatenate(rev_faces)].astype(np.int32)
        out_fvc = np.array(new_fvc, dtype=np.int32)

        outline_mesh = UsdGeom.Mesh.Define(stage, outline_path)
        outline_mesh.CreatePointsAttr(Vt.Vec3fArray.FromNumpy(out_pts))
        outline_mesh.CreateFaceVertexCountsAttr(Vt.IntArray.FromNumpy(out_fvc))
        outline_mesh.CreateFaceVertexIndicesAttr(Vt.IntArray.FromNumpy(out_fvi))
        outline_mesh.CreateNormalsAttr(Vt.Vec3fArray.FromNumpy(out_norms))
        outline_mesh.SetNormalsInterpolation(UsdGeom.Tokens.vertex)
        outline_mesh.CreateDoubleSidedAttr(False)
        outline_mesh.CreateOrientationAttr(UsdGeom.Tokens.rightHanded)
        outline_mesh.CreateSubdivisionSchemeAttr(UsdGeom.Tokens.none)

        bmin = out_pts.min(axis=0).tolist()
        bmax = out_pts.max(axis=0).tolist()
        outline_mesh.CreateExtentAttr([Gf.Vec3f(*bmin), Gf.Vec3f(*bmax)])

        binding_api = UsdShade.MaterialBindingAPI.Apply(outline_mesh.GetPrim())
        binding_api.Bind(UsdShade.Material(stage.GetPrimAtPath(outline_mat_path)))

        summaries.append(
            (
                outline_name,
                len(out_pts),
                len(out_fvc),
                float(kept_dists.min()),
                float(kept_dists.max()),
            )
        )
    return summaries


def validate_output(
    output_path: Path,
    source_path: Path,
    textures_dir: Path,
    outline_hex: str,
) -> None:
    src = Usd.Stage.Open(str(source_path))
    dst = Usd.Stage.Open(str(output_path))
    require(dst is not None, "Failed to reopen output USDC")
    require(not dst.GetPrimAtPath("/root/env_light").IsValid(), "DomeLight /root/env_light was not removed")
    require(dst.GetDefaultPrim().GetPath() == src.GetDefaultPrim().GetPath(), "defaultPrim changed")
    require(UsdGeom.GetStageMetersPerUnit(dst) == UsdGeom.GetStageMetersPerUnit(src), "metersPerUnit changed")
    require(UsdGeom.GetStageUpAxis(dst) == UsdGeom.GetStageUpAxis(src), "upAxis changed")

    # Verify all Xforms and original Mesh geometry/transforms are preserved identically
    for prim in src.Traverse():
        p_path = prim.GetPath()
        t = prim.GetTypeName()
        if t == "Xform":
            dst_prim = dst.GetPrimAtPath(p_path)
            require(dst_prim.IsValid() and dst_prim.GetTypeName() == "Xform", f"Missing Xform {p_path}")
            src_ops = [(op.GetOpName(), op.Get()) for op in UsdGeom.Xformable(prim).GetOrderedXformOps()]
            dst_ops = [(op.GetOpName(), op.Get()) for op in UsdGeom.Xformable(dst_prim).GetOrderedXformOps()]
            require(src_ops == dst_ops, f"Transform ops changed on {p_path}")
        elif t == "Mesh":
            dst_prim = dst.GetPrimAtPath(p_path)
            require(dst_prim.IsValid() and dst_prim.GetTypeName() == "Mesh", f"Missing Mesh {p_path}")
            sm, dm = UsdGeom.Mesh(prim), UsdGeom.Mesh(dst_prim)
            require(len(sm.GetPointsAttr().Get()) == len(dm.GetPointsAttr().Get()), f"Point count changed on {p_path}")
            require(
                list(sm.GetFaceVertexCountsAttr().Get()) == list(dm.GetFaceVertexCountsAttr().Get()),
                f"Face counts changed on {p_path}",
            )
            require(
                list(sm.GetFaceVertexIndicesAttr().Get()) == list(dm.GetFaceVertexIndicesAttr().Get()),
                f"Face indices changed on {p_path}",
            )
            # Check primvars:st on textured meshes
            if prim.GetName() in ("Rug_Mesh", "Desk_Mesh", "Chair_Mesh", "Plant_Mesh"):
                st_pv = UsdGeom.PrimvarsAPI(dst_prim).GetPrimvar("st")
                require(bool(st_pv and st_pv.HasValue()), f"Missing primvars:st on {p_path}")
                st_arr = np.array(st_pv.Get())
                require(np.isfinite(st_arr).all(), f"Non-finite UVs on {p_path}")
                require(len(st_arr) == len(dm.GetFaceVertexIndicesAttr().Get()), f"UV length mismatch on {p_path}")

    # Verify all 24 materials + Mat_Toon_Outline
    expected_mats = set(MATERIAL_SPECS.keys()) | {OUTLINE_MATERIAL_NAME}
    actual_mats = {p.GetName() for p in dst.GetPrimAtPath("/root/_materials").GetChildren()}
    require(actual_mats == expected_mats, f"Material set mismatch: {actual_mats ^ expected_mats}")

    for mat_name in expected_mats:
        mat_prim = dst.GetPrimAtPath(f"/root/_materials/{mat_name}")
        require(mat_prim.GetCustomDataByKey("materialType") == "SHADER_GRAPH", f"{mat_name}: not SHADER_GRAPH")
        surf_attr = mat_prim.GetAttribute("outputs:surface")
        require(not (surf_attr and surf_attr.IsAuthored()), f"{mat_name}: legacy outputs:surface still authored")
        mtlx_out = UsdShade.Material(mat_prim).GetOutput("mtlx:surface")
        require(bool(mtlx_out and mtlx_out.HasConnectedSource()), f"{mat_name}: missing outputs:mtlx:surface connection")
        unlit_prim = mat_prim.GetChild("UnlitSurface")
        require(unlit_prim.IsValid(), f"{mat_name}: missing UnlitSurface")
        require(unlit_prim.GetAttribute("info:id").Get() == "ND__unlit_surfaceshader", f"{mat_name}: wrong shader id")
        img_prim = mat_prim.GetChild("ImageTex")
        if img_prim.IsValid():
            asset_path = img_prim.GetAttribute("inputs:file").Get().path
            require(asset_path.startswith("./textures/"), f"{mat_name}: expected ./textures/ path, got {asset_path!r}")
            tex_file = (textures_dir / Path(asset_path).name).resolve()
            require(tex_file.is_file(), f"{mat_name}: missing texture {tex_file}")
            require(img_prim.GetAttribute("inputs:file").GetColorSpace() == "srgb_texture", f"{mat_name}: texture not srgb_texture")

    # Verify outline color & winding attributes
    outline_mat_prim = dst.GetPrimAtPath(f"/root/_materials/{OUTLINE_MATERIAL_NAME}/UnlitSurface")
    actual_outline_col = outline_mat_prim.GetAttribute("inputs:color").Get()
    expected_outline_col = hex_to_linear_vec3(outline_hex)
    for i in range(3):
        require(abs(actual_outline_col[i] - expected_outline_col[i]) < 1e-6, "Outline color mismatch")

    outline_meshes = [p for p in dst.Traverse() if p.GetTypeName() == "Mesh" and p.GetName().endswith("_Outline")]
    require(len(outline_meshes) == 10, f"Expected 10 outline meshes, found {len(outline_meshes)}")
    for om_prim in outline_meshes:
        om = UsdGeom.Mesh(om_prim)
        require(om.GetDoubleSidedAttr().Get() is False, f"{om_prim.GetName()}: doubleSided must be False")
        require(om.GetOrientationAttr().Get() == UsdGeom.Tokens.rightHanded, f"{om_prim.GetName()}: orientation must be rightHanded")
    del src, dst
    gc.collect()


def sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("-i", "--input", type=Path, default=DEFAULT_INPUT, help="read-only source USDC")
    parser.add_argument("-o", "--output", type=Path, default=DEFAULT_OUTPUT, help="output USDC path")
    parser.add_argument("--textures-dir", type=Path, default=None, help="directory for generated toon_*.png textures")
    parser.add_argument("--outline-color", default=OUTLINE_HEX_DEFAULT, help=f"sRGB hex outline (default: {OUTLINE_HEX_DEFAULT})")
    parser.add_argument("--outline-scale", type=float, default=1.0, help="multiplier for outline offsets (default: 1.0)")
    parser.add_argument("--skip-textures", action="store_true", help="reuse existing toon_*.png without regenerating")
    args = parser.parse_args()

    require(math.isfinite(args.outline_scale) and args.outline_scale > 0.0, "--outline-scale must be finite positive")
    input_path = args.input.resolve(strict=True)
    output_path = args.output.resolve()
    require(
        output_path != input_path and not (output_path.exists() and output_path.samefile(input_path)),
        f"Refusing to overwrite read-only input source: {input_path}",
    )

    textures_dir = (args.textures_dir or (output_path.parent / "textures")).resolve()
    source_digest = sha256_file(input_path)

    if not args.skip_textures:
        generated_textures = generate_all_textures(textures_dir)
        for name, tpath in generated_textures.items():
            print(f"Generated texture: {tpath} ({tpath.stat().st_size:,} bytes)")

    stage = Usd.Stage.Open(str(input_path))
    require(stage is not None, f"Failed to open {input_path}")

    # 1. Remove embedded DomeLight
    env_light = stage.GetPrimAtPath("/root/env_light")
    if env_light.IsValid():
        stage.RemovePrim(env_light.GetPath())
        print("Removed /root/env_light (DomeLight)")

    # 2. Convert all 24 existing materials to Spatial Editor 6.3 ShaderGraph Unlit
    mats_scope = stage.GetPrimAtPath("/root/_materials")
    require(mats_scope.IsValid(), "Missing /root/_materials")
    for mat_name, spec in MATERIAL_SPECS.items():
        mat_prim = stage.GetPrimAtPath(f"/root/_materials/{mat_name}")
        require(mat_prim.IsValid(), f"Missing expected material {mat_name}")
        tex_rel = f"./textures/{spec['texture']}" if "texture" in spec else None
        configure_unlit_material(
            stage,
            mat_prim,
            hex_color=spec["hex"],
            texture_rel_path=tex_rel,
            wrap_mode=spec.get("wrap", "periodic"),
            opacity=spec.get("opacity", 1.0),
            transparent=spec.get("transparent", False),
        )

    # 3. Create Mat_Toon_Outline (#1B264F)
    outline_mat_path = Sdf.Path(f"/root/_materials/{OUTLINE_MATERIAL_NAME}")
    outline_mat_prim = UsdShade.Material.Define(stage, outline_mat_path).GetPrim()
    configure_unlit_material(
        stage,
        outline_mat_prim,
        hex_color=args.outline_color,
        opacity=1.0,
        transparent=False,
    )

    # 4. Generate primvars:st for textured meshes
    apply_mesh_uvs(stage)

    # 5. Append <Name>_Outline meshes with smooth normals & reversed winding
    outline_summaries = add_outline_meshes(stage, outline_mat_path, args.outline_scale)

    # 6. Export atomically to output USDC (falling back to a staged copy if locked by Spatial Editor)
    output_path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".env_toon_", dir=output_path.parent) as tmp_dir:
        tmp_path = Path(tmp_dir) / output_path.name
        exported = stage.GetRootLayer().Export(str(tmp_path))
        require(exported, f"Failed to export temporary USDC to {tmp_path}")
        del stage
        gc.collect()
        validate_output(tmp_path, input_path, textures_dir, args.outline_color)
        try:
            tmp_path.replace(output_path)
            final_path = output_path
        except PermissionError as exc:
            staged_path = ROOT / "assets/Environment_v1_toon.usdc"
            staged_path.write_bytes(tmp_path.read_bytes())
            final_path = staged_path
            print(
                f"WARNING: Target {output_path} is locked by another process (e.g. Spatial Editor): {exc}\n"
                f"Wrote validated output to staged file: {staged_path}"
            )
        finally:
            gc.collect()

    require(sha256_file(input_path) == source_digest, "Input source USDC changed unexpectedly!")

    print(f"\nWrote {final_path} ({final_path.stat().st_size:,} bytes)")
    print(f"Source SHA-256 unchanged: {source_digest}")
    print(f"Outline color: {args.outline_color} -> linear {tuple(round(c, 5) for c in hex_to_linear_vec3(args.outline_color))}")
    for name, vcount, fcount, dmin, dmax in outline_summaries:
        print(f"  {name:20s}: {vcount:5d} verts, {fcount:5d} faces, offset=[{dmin:.4f}, {dmax:.4f}]")


if __name__ == "__main__":
    main()
