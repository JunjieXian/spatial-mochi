"""Blender background entry point. meshes.json is the interop file consumed by export.py."""
import json, sys, subprocess, shutil, math
from pathlib import Path
from collections import defaultdict
import bpy
from mathutils import Vector

here = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
sys.path.insert(0, str(here))
import shapes as kit
import work, lounge

out = here.parents[1]/'docs/open-studio'
out.mkdir(exist_ok=True, parents=True)
tmp = here.parents[1]/'app/build/open-studio'
tmp.mkdir(exist_ok=True, parents=True)
(tmp/'studio.sculta').write_text('\n'.join(kit.parts)+'\n', encoding='utf8')
with (tmp/'sculta.log').open('w') as log:
    subprocess.run([shutil.which('sculta.cmd') or 'sculta', 'eval','--strict','--scene','-u','mm','--smooth','48',
                    '-o','studio.glb','studio.sculta'],cwd=tmp,check=True,stdout=log)
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=str(tmp/'studio.glb'))
scene=bpy.context.scene
def mat(name, code):
    m=bpy.data.materials.new(name)
    if not m.use_nodes: m.use_nodes=True
    bs=m.node_tree.nodes.get('Principled BSDF')
    rgba=[(v/255)**2.2 for v in bytes.fromhex(code)]+[1]
    bs.inputs['Base Color'].default_value=rgba
    bs.inputs['Roughness'].default_value=.59
    m.diffuse_color=rgba
    return m
paints={key:mat(key,col) for key,col in kit.PALETTE.items()}
raw={o.name:o for o in scene.objects if o.type=='MESH'}
print('INPUT',list(raw)[:3],len(raw))
assert len(raw)==len(kit.parts)
meshes={}
library={}
for name, parts in kit.models.items():
    verts,faces,swatches=[],[],[]
    for tag, color in parts:
        item=raw[tag]
        offset=len(verts)
        verts.extend(tuple(item.matrix_world @ v.co) for v in item.data.vertices)
        faces.extend([i+offset for i in face.vertices] for face in item.data.loop_triangles)
        swatches.extend([color]*len(item.data.loop_triangles))
    bottom=min(v[2] for v in verts)
    verts=[(x,y,z-bottom) for x,y,z in verts]
    mesh=bpy.data.meshes.new(name)
    mesh.from_pydata(verts,[],faces)
    mesh.update()
    palette=list(dict.fromkeys(swatches))
    for key in palette:mesh.materials.append(paints[key])
    for face,key in zip(mesh.polygons,swatches):
        face.material_index=palette.index(key)
    meshes[name]=mesh
    library[name]=dict(points=verts,faces=faces,colors=swatches)
    assert len(faces)>0
for obj in list(scene.objects):bpy.data.objects.remove(obj,do_unlink=True)
(tmp/'meshes.json').write_text(json.dumps(library),encoding='utf8')
def collection(name):
    group=bpy.data.collections.new(name)
    scene.collection.children.link(group)
    return group
groups={i:collection(f'Station_{i+1:02d}') for i in range(4)}
groups.update({n:collection(n) for n in ['Lounge','Workspace','Deck','Studio']})
for name,x,y,z,spin,station in kit.placements:
    group=station if station is not None else ('Deck' if name=='Floor' else 'Lounge' if x>100 else 'Workspace')
    obj=bpy.data.objects.new(name,meshes[name])
    groups[group].objects.link(obj)
    obj.location=Vector((x,y,z))*.001
    obj.rotation_euler.z=math.radians(spin)
scene.render.engine='CYCLES'
scene.cycles.samples=5 if '--draft' in sys.argv else 24
scene.cycles.use_denoising=True
scene.render.resolution_x=2000
scene.render.resolution_y=1300
scene.render.resolution_percentage=55 if '--draft' in sys.argv else 100
scene.world=bpy.data.worlds.new('Skylight')
scene.world.color=(.45,.51,.68)
scene.view_settings.view_transform='AgX'
scene.view_settings.look='AgX - Medium High Contrast'
scene.view_settings.exposure=.05
def studio(o):
    for c in list(o.users_collection): c.objects.unlink(o)
    groups['Studio'].objects.link(o)
    return o
bpy.ops.mesh.primitive_plane_add(size=100,location=(0,0,-.0181))
studio(bpy.context.object).data.materials.append(mat('Backdrop','87a7b6'))
def aim(o):o.rotation_euler=(Vector((0,0,.04))-o.location).to_track_quat('-Z','Y').to_euler()
for loc,size,power,col in [((-.56,-.55,1.09),.64,24,(1,.88,.75)),((.66,-.3,.72),.58,9,(.87,.95,1)),((.2,.51,.74),.55,17,(1,.89,.69))]:
    bpy.ops.object.light_add(type='AREA', location=loc)
    lamp=studio(bpy.context.object)
    aim(lamp)
    lamp.data.energy=power
    lamp.data.size=size
    lamp.data.color=col
bpy.ops.object.camera_add(location=(.33,-2.4,1.92))
scene.camera=studio(bpy.context.object)
aim(scene.camera)
scene.camera.data.type='ORTHO'
scene.camera.data.ortho_scale=.955
scene.render.filepath=str(out/'OpenStudio.png')
if '--draft' not in sys.argv:
    scene.render.filepath='//OpenStudio.png'
    bpy.context.preferences.filepaths.save_version=0
    bpy.ops.wm.save_as_mainfile(filepath=str(out/'OpenStudio.blend'),compress=True)
bpy.ops.render.render(write_still=True)
