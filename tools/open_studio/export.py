"""Update toon models without rewriting the layout authored in Spatial Editor."""
from pathlib import Path
import argparse, json, sys
import numpy as np
from pxr import Sdf, Usd, UsdGeom, UsdShade, Vt
import shapes as kit
import work, lounge
ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT/'tools'))
from PIL import Image
from toon_mini_office import outline, color_hex, OUTLINE_HEX_DEFAULT
from toon_usdc_postprocess import configure_unlit_material

PROJECT = ROOT/'editor-scene'
ASSETS = PROJECT/'Sources/Assets/OpenStudio'
SCENE = PROJECT/'Sources/Scenes/Default.usda'


def stage_for(name):
    stage = Usd.Stage.CreateInMemory()
    UsdGeom.SetStageMetersPerUnit(stage, 1)
    UsdGeom.SetStageUpAxis(stage, UsdGeom.Tokens.y)
    stage.SetDefaultPrim(UsdGeom.Xform.Define(stage, '/'+name).GetPrim())
    return stage

def geometry(stage, path, points, ids):
    mesh = UsdGeom.Mesh.Define(stage, path)
    pts = Vt.Vec3fArray.FromNumpy(points.astype(np.float32))
    mesh.CreatePointsAttr(pts)
    mesh.CreateFaceVertexIndicesAttr(Vt.IntArray.FromNumpy(ids.ravel().astype(np.int32)))
    mesh.CreateFaceVertexCountsAttr(Vt.IntArray.FromNumpy(np.full(ids.size//3, 3, np.int32)))
    mesh.CreateExtentAttr(UsdGeom.PointBased.ComputeExtent(pts))
    mesh.CreateDoubleSidedAttr(False)
    mesh.CreateSubdivisionSchemeAttr(UsdGeom.Tokens.none)
    return UsdShade.MaterialBindingAPI.Apply(mesh.GetPrim())

def write_palette():
    # Mirrored rows keep the same colors when importers flip the V axis.
    colors = [OUTLINE_HEX_DEFAULT]
    for value in kit.PALETTE.values():
        rgb = np.array(list(bytes.fromhex(value)))
        colors.extend([color_hex(rgb*[.73,.73,.82]+[9,4,12]), '#'+value, color_hex(rgb*.82+[46,44,37])])
    tiles = np.zeros((8,16,3),dtype=np.uint8)
    for i,value in enumerate(colors):
        tiles[i//16,i%16] = list(bytes.fromhex(value.lstrip('#')))
    atlas = np.vstack([tiles,tiles[::-1]])
    Image.fromarray(atlas).resize((256,256),Image.Resampling.NEAREST).save(ASSETS/'Palette.png')

def paint(binding, mat, tiles):
    coords = np.column_stack([tiles%16,tiles//16]).astype(np.float32)
    uv = np.repeat((coords+.5)/16,3,axis=0)
    st = UsdGeom.PrimvarsAPI(binding.GetPrim()).CreatePrimvar(
        'st',Sdf.ValueTypeNames.TexCoord2fArray,UsdGeom.Tokens.faceVarying)
    st.Set(Vt.Vec2fArray.FromNumpy(uv))
    binding.Bind(mat)

def export_asset(name, data):
    stage = stage_for(name)
    base = '/'+name+'/'
    points = np.array(data['points'])[:,[0,2,1]] * [1,1,-1]
    faces = np.array(data['faces'])
    assert abs(points[:,1].min()) < 1e-6 and np.isfinite(points).all()
    binding = geometry(stage, base+'Body', points, faces)
    a,b,c = points[faces].transpose(1,0,2)
    normals = np.cross(b-a,c-a)
    normals /= np.maximum(np.linalg.norm(normals, axis=1, keepdims=True),1e-14)
    bands = np.digitize(normals @ [-.43,.81,.40], [.12,.72])
    mat = UsdShade.Material.Define(stage, base+'Looks/StudioPalette')
    configure_unlit_material(stage,mat.GetPrim(),hex_color='#ffffff',texture_rel_path='./Palette.png')
    indices_by_color = {key:1+3*i for i,key in enumerate(kit.PALETTE)}
    tiles = np.array([indices_by_color[key] for key in data['colors']]) + bands
    paint(binding,mat,tiles)
    pos, indices = outline(points, faces)
    if indices.size:
        pos[:,1] = np.maximum(pos[:,1],0)
        paint(geometry(stage,base+'Outline',pos,indices),mat,np.zeros(indices.size//3,dtype=int))
    stage.GetRootLayer().Export(str(ASSETS/(name+'.usdc')))

def validate():
    stage = Usd.Stage.Open(str(SCENE))
    assert not stage.GetCompositionErrors()
    models = [p for p in stage.Traverse() if p.HasAuthoredReferences()]
    triangles = 0
    for prim in models:
        body = prim.GetChild('Body')
        if prim.GetName().startswith('Monitor'):
            points = np.array(UsdGeom.Mesh(body).GetPointsAttr().Get())
            assert np.isclose(points[:,2].max(), .012), 'Geometry protrudes past screen glass'
        count = len(UsdGeom.Mesh(body).GetFaceVertexCountsAttr().Get())
        triangles += count
        for mesh in (body,prim.GetChild('Outline')):
            if not mesh: continue
            mat = UsdShade.MaterialBindingAPI(mesh).ComputeBoundMaterial()[0]
            texture = mat.GetPrim().GetChild('ImageTex').GetAttribute('inputs:file').Get()
            assert Path(texture.resolvedPath).samefile(ASSETS/'Palette.png')
            uv = UsdGeom.PrimvarsAPI(mesh).GetPrimvar('st').Get()
            assert len(uv)==len(UsdGeom.Mesh(mesh).GetFaceVertexIndicesAttr().Get())
    bounds = UsdGeom.BBoxCache(Usd.TimeCode.Default(),['default']).ComputeWorldBound(stage.GetDefaultPrim()).ComputeAlignedRange()
    print('Bounds',bounds,'body triangles',triangles)
    names = [prim.GetName().lower() for prim in stage.Traverse()]
    for key in ('worker','screen'):
        for n in range(1,5):
            assert names.count(f'{key}_{n:02d}') == 1
    relax = [name for name in names if name.startswith('relax_') and name[6:].isdigit()]
    assert relax and len(set(relax)) == len(relax)
    print(len(kit.models),'models,',len(models),'placements,',8 + len(relax),'anchors OK')

if __name__=='__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('models', nargs='*', help='Asset names. Omit to rebuild all models and the shared palette.')
    args = parser.parse_args()
    library = json.loads((ROOT/'app/build/open-studio/meshes.json').read_text())
    assert library.keys()==kit.models.keys()=={p[0] for p in kit.placements}
    if not args.models:
        write_palette()
    for name in args.models or library:
        export_asset(name,library[name])
    validate()
