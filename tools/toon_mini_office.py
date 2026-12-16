"""Convert the Blender master to a self-contained Spatial Editor cel-shaded office.

uv run --python 3.12 --with usd-core --with numpy --with pillow python tools/toon_mini_office.py
"""
from pathlib import Path
from tempfile import TemporaryDirectory

import numpy as np
from pxr import Usd, UsdGeom, UsdShade, Vt

from toon_usdc_postprocess import (
    OUTLINE_HEX_DEFAULT, compute_smooth_vertex_normals, configure_unlit_material, require,
)

ROOT = Path(__file__).resolve().parents[1]
MASTERS = ROOT / "docs/mini-office"
SCENES = ROOT / "editor-scene/Sources/Scenes"


def material(stage, path, rgb):
    mat = UsdShade.Material.Define(stage, path)
    configure_unlit_material(stage, mat.GetPrim(), hex_color=rgb)
    return mat


def color_hex(rgb):
    return "#" + "".join(f"{x:02x}" for x in np.rint(np.clip(rgb, 0, 255)).astype(int))


def shade(stage, mesh, points, faces, base, face_ids):
    """Bake three lighting bands in model coordinates, independent of the user's room light."""
    binding = UsdShade.MaterialBindingAPI.Apply(mesh.GetPrim())
    shader = base.GetPrim().GetChild("Principled_BSDF")
    linear = shader.GetAttribute("inputs:diffuseColor").Get()
    rgb = np.power(np.array(linear), 1 / 2.2) * 255
    a, b, c = points[faces[face_ids]].transpose(1, 0, 2)
    normals = np.cross(b - a, c - a)
    normals /= np.maximum(np.linalg.norm(normals, axis=1, keepdims=True), 1e-14)
    light = normals @ np.array([-0.43, 0.81, 0.40])
    bands = np.digitize(light, [0.12, 0.72])
    colors = (rgb * [0.73, 0.73, 0.82] + [9, 4, 12], rgb, rgb * 0.82 + [46, 44, 37])
    name = base.GetPrim().GetName()
    mesh.CreateDoubleSidedAttr(False)
    for level, suffix in enumerate(("_shade", "", "_sun")):
        selected = face_ids[bands == level].astype(np.int32)
        if not len(selected):
            continue
        mat = material(stage, base.GetPath().ReplaceName(name + suffix), color_hex(colors[level]))
        subset = binding.CreateMaterialBindSubset(name + suffix, Vt.IntArray.FromNumpy(selected))
        UsdShade.MaterialBindingAPI.Apply(subset.GetPrim()).Bind(mat)
    binding.SetMaterialBindSubsetsFamilyType(UsdGeom.Tokens.partition)


def outline(points, faces):
    """Limit expansion on small details and omit hairlines on keycaps and the floor seams."""
    normals, groups = compute_smooth_vertex_normals(points, np.full(len(faces), 3), faces.ravel())
    # Blender merged by pigment. Recover individual props before choosing stroke widths.
    parent = list(range(int(groups.max()) + 1))
    def root(i):
        while i != parent[i]:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i
    for a, b, c in groups[faces]:
        parent[root(b)] = parent[root(c)] = root(a)
    ids = np.array([root(i) for i in groups])
    low = np.full((len(parent), 3), np.inf)
    high = -low.copy()
    np.minimum.at(low, ids, points)
    np.maximum.at(high, ids, points)
    size = high[ids] - low[ids]
    width = np.clip(size.max(axis=1) * 0.014, 0.00038, 0.00110)
    keep = (size.max(axis=1) >= 0.012) & (size.min(axis=1) >= 0.0025)
    # Do not put a dark stripe around every plank or the thin layered desk mats.
    keep &= ~((high[ids, 1] < 0.003) & (size[:, 1] < 0.010))
    keep &= ~((size[:, 0] < 0.025) & (size[:, 1] > 0.095) & (low[ids, 2] < -0.19))
    selected = faces[keep[faces[:, 0]], ::-1]
    used, indices = np.unique(selected.ravel(), return_inverse=True)
    return points[used] + normals[used] * width[used, None], indices


def convert(filename):
    target = SCENES / ("MiniOffice_Toon.usdc" if filename.endswith(".usdc") else filename)
    stage = Usd.Stage.Open(str(MASTERS / filename))
    require(stage and stage.GetDefaultPrim(), "Wrong office master")
    # The Editor's optimised USDC has one mesh under a Z-up wrapper. Local mesh axes
    # are the same as the Blender master. Keep that wrapper for the Editor collider.
    if stage.GetPrimAtPath("/root/env_light"):
        stage.RemovePrim("/root/env_light")
    office = stage.GetPrimAtPath("/root/MiniOffice") or stage.GetDefaultPrim()
    meshes = [UsdGeom.Mesh(p) for p in stage.Traverse() if p.IsA(UsdGeom.Mesh)]
    vertices, indices = [], []
    count = 0
    for mesh in meshes:
        cache = UsdGeom.XformCache()
        require(cache.GetLocalToWorldTransform(mesh.GetPrim()) == cache.GetLocalToWorldTransform(office),
                "Bake object transforms in Blender before joining outline meshes")
        points = np.array(mesh.GetPointsAttr().Get(), dtype=np.float64)
        require(all(n == 3 for n in mesh.GetFaceVertexCountsAttr().Get()), "Triangulate before shading")
        faces = np.array(mesh.GetFaceVertexIndicesAttr().Get()).reshape(-1, 3)
        api = UsdShade.MaterialBindingAPI.Apply(mesh.GetPrim())
        subsets = api.GetMaterialBindSubsets()
        groups = [(UsdShade.MaterialBindingAPI(sub.GetPrim()).ComputeBoundMaterial()[0],
                   np.array(sub.GetIndicesAttr().Get())) for sub in subsets]
        for sub in subsets:
            stage.RemovePrim(sub.GetPath())
        for base, face_ids in groups or [(api.ComputeBoundMaterial()[0], np.arange(len(faces)))]:
            shade(stage, mesh, points, faces, base, face_ids)
        pos, idx = outline(points, faces)
        vertices.append(pos)
        indices.append(idx + count)
        count += len(pos)
    # One shared ink pass for the entire room.
    hull = UsdGeom.Mesh.Define(stage, office.GetPath().AppendChild("Office_Outline"))
    points = Vt.Vec3fArray.FromNumpy(np.vstack(vertices).astype(np.float32))
    triangles = np.concatenate(indices).astype(np.int32)
    hull.CreatePointsAttr(points)
    hull.CreateFaceVertexIndicesAttr(Vt.IntArray.FromNumpy(triangles))
    hull.CreateFaceVertexCountsAttr(Vt.IntArray.FromNumpy(np.full(len(triangles) // 3, 3, dtype=np.int32)))
    hull.CreateExtentAttr(UsdGeom.PointBased.ComputeExtent(points))
    hull.CreateDoubleSidedAttr(False)
    hull.CreateSubdivisionSchemeAttr(UsdGeom.Tokens.none)
    ink = material(stage, office.GetPath().AppendPath("_materials/OfficeInk"), OUTLINE_HEX_DEFAULT)
    UsdShade.MaterialBindingAPI.Apply(hull.GetPrim()).Bind(ink)
    with TemporaryDirectory(dir=target.parent) as tmp:
        path = Path(tmp) / target.name
        stage.GetRootLayer().Export(str(path))
        check = Usd.Stage.Open(str(path))
        for prim in check.Traverse():
            if prim.IsA(UsdShade.Shader):
                require(UsdShade.Shader(prim).GetIdAttr().Get() == "ND__unlit_surfaceshader", str(prim))
            if prim.IsA(UsdGeom.Mesh):
                mesh = UsdGeom.Mesh(prim)
                valid, reason = mesh.ValidateTopology(mesh.GetFaceVertexIndicesAttr().Get(),
                    mesh.GetFaceVertexCountsAttr().Get(), len(mesh.GetPointsAttr().Get()))
                require(valid, reason)
                if prim.GetName() != "Office_Outline":
                    valid, reason = UsdGeom.Subset.ValidateFamily(mesh, "face", "materialBind")
                    require(valid, reason)
        del check, mesh, prim
        path.replace(target)
    print(f"{target}: {len(meshes)} source meshes, {len(triangles) // 3} outline triangles")


if __name__ == "__main__":
    convert("MiniOffice.usdc")
    convert("MiniOffice.usd")
