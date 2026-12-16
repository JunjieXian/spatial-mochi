"""Orthographic preview from composed USD geometry and PICO unlit colors."""
from pathlib import Path
import numpy as np
from PIL import Image
from pxr import Usd, UsdGeom, UsdShade

folder = Path(__file__).resolve().parents[2]/'docs/open-studio'
stage = Usd.Stage.Open(str(folder.parents[1]/'editor-scene/Sources/Scenes/Default.usda'))
cache = UsdGeom.XformCache()
width,height = 3600,2250
pixels = np.full((height,width,3),[201,224,229],dtype=np.uint8)
depth = np.full((height,width),-np.inf)
eye = np.array([.33,1.88,2.4])
eye /= np.linalg.norm(eye)
right = np.cross([0,1,0],eye)
right /= np.linalg.norm(right)
axes = np.stack([right,np.cross(right,eye),eye],axis=1)

def paint(prim):
    mat = UsdShade.MaterialBindingAPI(prim).ComputeBoundMaterial()[0]
    texture = mat.GetPrim().GetChild('ImageTex').GetAttribute('inputs:file').Get()
    pixels = np.array(Image.open(texture.resolvedPath))
    uv = np.array(UsdGeom.PrimvarsAPI(prim).GetPrimvar('st').Get()).reshape(-1,3,2)
    assert np.all(uv==uv[:,:1,:])
    xy = (uv[:,0]*pixels.shape[0]).astype(int)
    return pixels[xy[:,1],xy[:,0]]

def draw(a,b,c,color):
    u,v = b-a,c-a
    det = u[0]*v[1]-v[0]*u[1]
    if det>=-1e-8: return
    x,y = max(0,int(min(a[0],b[0],c[0]))),max(0,int(min(a[1],b[1],c[1])))
    w,h = min(width,int(max(a[0],b[0],c[0]))+1),min(height,int(max(a[1],b[1],c[1]))+1)
    dx = np.arange(x,w)-a[0]
    dy = np.arange(y,h)[:,None]-a[1]
    s = (dx*v[1]-dy*v[0])/det
    t = (dy*u[0]-dx*u[1])/det
    z = a[2]+s*u[2]+t*v[2]
    region = depth[y:h,x:w]
    visible = (s>=0)&(t>=0)&(s+t<=1)&(z>region)
    region[visible] = z[visible]
    pixels[y:h,x:w][visible] = color

for prim in stage.Traverse():
    if not prim.IsA(UsdGeom.Mesh): continue
    mesh = UsdGeom.Mesh(prim)
    matrix = np.array(cache.GetLocalToWorldTransform(prim))
    points = np.array(mesh.GetPointsAttr().Get()) @ matrix[:3,:3]+matrix[3,:3]
    projected = (points+[0,.142,0]) @ axes * (width/.918)+[width/2,height/2,0]
    faces = np.array(mesh.GetFaceVertexIndicesAttr().Get()).reshape(-1,3)
    colors = paint(prim)
    for tri,col in zip(projected[faces],colors): draw(*tri,col)
Image.fromarray(pixels).resize((1600,1000),Image.Resampling.LANCZOS).save(folder/'Toon.png')
