"""Sculta solids in millimetres, +Y towards the back and Z up."""
from math import radians, sin, cos

PALETTE = dict(zip(
    "cream ice pine oak toast teal ink gold mint pink lilac blue sky leaf moss coral cocoa rose peach butter denim sage grape snow".split(),
    "fff1d7 fffdf4 b3ddcd e6ab73 ba7750 347e76 203654 ffb638 64d8b0 ff907e b69bea 69baf4 88d8fb 91cb56 43a477 ed6348 794a36 d65769 ffb197 ffd274 5277a0 89bd86 8270ba d9edfa".split(), strict=True))
parts = []
models = {}
placements = []
current = None

def model(name):
    global current
    assert name not in models
    current = name
    models[name] = []

def place(name, x, y, z=0, angle=0, *, station=None):
    assert name in models
    placements.append((name, x, y, z, angle, station))

def put(c,x,y,z,expr,rx=0,ry=0,rz=0):
    assert c in PALETTE
    tag = f'p{len(parts):04d}'
    models[current].append((tag, c))
    parts.append(f'{tag} = {expr} | rot({rx},{ry},{rz}) | move({x},{y},{z}) | pivot("origin")')

def box(c,x,y,z,w,d,h,b=0,**kw):
    op = f' | bevel(all,{b},segs=2)' if b else ''
    put(c,x,y,z,f'box({w},{d},{h})'+op,**kw)

def disc(c,x,y,z,r,h,seg=24,**kw):
    put(c,x,y,z,f'cyl({r},{h},segs={seg})',**kw)

def ball(c,x,y,z,w,d,h,**kw):
    put(c,x,y,z,f'sphere(1,segs=10,rings=6) | scale({w},{d},{h})',**kw)

def flat(c,x,y,z,w,d,h,r,**kw):
    pts = []
    for i, (dx,dy) in enumerate([(1,1),(-1,1),(-1,-1),(1,-1)]):
        for j in range(7):
            a = radians(i * 90 + j * 15)
            pts.append((round((w/2-r)*dx+r*cos(a),4), round((d/2-r)*dy+r*sin(a),4)))
    put(c,x,y,z,f'extrude2d({pts},{-h/2},{h/2})',**kw)
