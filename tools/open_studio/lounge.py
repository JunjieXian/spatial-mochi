"""Tea corner and cat nap nook. All dimensions and placements are in mm."""
from math import cos, radians, sin

from shapes import ball, box, disc, model, place, put


def ring(radius, count, start=0):
    for i in range(count):
        a = start + 360 * i / count
        yield radius * cos(radians(a)), radius * sin(radians(a)), a


# Low two-seat sofa. The loose cushions sit on top of the seat at z=44.
model('Sofa')
for x in (-69, 69):
    for y in (-29, 29):
        put('toast', x, y, 7, 'cone(5,7,14,segs=12)')
box('teal', 0, 0, 19, 178, 85, 18, 8)
box('mint', 0, 32, 54, 174, 27, 80, 13)
for sign in (-1, 1):
    box('pine', 35 * sign, -10, 34, 69.5, 68, 20, 9)
    box('mint', 81 * sign, -4, 41, 23, 83, 51, 11)
    box('pine', 38 * sign, 20, 68, 75.5, 24, 54, 11, rx=-9)
    for offset in (-15, 15):
        ball('mint', 38 * sign + offset, 8, 69, 3, 1.7, 3)
place('Sofa', 234, 147)

model('DaisyPillow')
for x, z, a in ring(14, 7, 90):
    ball('ice', x, 0, 23 + z, 10, 8, 9, ry=-a)
ball('gold', 0, -5, 23, 12, 7, 12)
for x in (-4, 4):
    ball('cocoa', x, -11.5, 24, 1.2, 1, 2)
place('DaisyPillow', 188, 143, 44, 12)

model('PeachPillow')
box('pink', 0, 0, 21, 37, 19, 36, 9, ry=13)
for x in (-8, 0, 8):
    box('cream', x, -9.4, 21, 4, 2, 17, .85, ry=13)
place('PeachPillow', 279, 142, 44, -10)

# Mushroom lamp with a pull chain and brass finial.
model('MushroomLamp')
disc('toast', 0, 0, 2, 18, 4)
ball('oak', 0, 0, 4, 17, 17, 4)
disc('toast', 0, 0, 73, 2.7, 136, 12)
disc('gold', 0, 0, 125, 5, 10, 16)
ball('butter', 0, 0, 136, 13, 13, 14)
put('gold', 0, 0, 146, 'cone(24,14,26,segs=24)')
put('cream', 0, 0, 133, 'torus(23,2,segs=24,rings=6)')
disc('cream', 0, 0, 159, 14.4, 2)
ball('toast', 0, 0, 161, 4, 4, 4)
disc('cocoa', -15, -6, 120, .75, 32, 8)
ball('pink', -15, -6, 104, 3, 3, 4)
place('MushroomLamp', 126, 170)

model('RubberTree')
put('cream', 0, 0, 17, 'cone(15,20,34,segs=20)')
disc('pink', 0, 0, 31, 21, 6, 20)
disc('cocoa', 0, 0, 34, 18, 2, 20)
disc('toast', 0, 0, 75, 2.7, 82, 12)
for i, (x, y, a) in enumerate(ring(14, 7, 8)):
    ball(('moss', 'leaf', 'teal')[i % 3], x, y, 60 + i * 9,
         19, 11, 5, ry=-32, rz=a)
ball('leaf', 0, 0, 126, 9, 6, 17, ry=12)
place('RubberTree', 350, 135)

# Embroidered rug. The inner surface is 3 mm above the floor.
model('SunRug')
disc('oak', 0, 0, 1, 97, 2, 48)
disc('butter', 0, 0, 2.25, 94, .5, 48)
disc('cream', 0, 0, 2.75, 80, .5, 48)
for x, y, a in ring(87, 24):
    box('ice', x, y, 2.7, 8, 4, .5, .2, rz=a)
place('SunRug', 218, 0)

model('TeaTable')
for x, y, _ in ring(34, 3, 90):
    put('toast', x, y, 15, 'cone(4,6,30,segs=12)')
disc('oak', 0, 0, 34, 49, 8, 36)
put('oak', 0, 0, 34, 'torus(49,3.9,segs=36,rings=8)')
place('TeaTable', 211, 7, 3)

model('MatchaCup')
disc('teal', 0, 0, 1, 14, 2)
put('ice', 0, 0, 9, 'cone(7,10,14,segs=16)')
disc('sage', 0, 0, 16, 8.3, .6, 16)
put('ice', 10, 0, 10, 'torus(4,1.6,segs=12,rings=6)', rx=90)
place('MatchaCup', 186, 16, 41, 170)
place('MatchaCup', 238, 17, 41, -12)

model('BerryCake')
disc('ice', 0, 0, 1, 19, 2)
disc('oak', 0, 0, 8, 13, 12)
disc('pink', 0, 0, 8, 13.3, 3)
disc('ice', 0, 0, 15, 13.5, 3)
for x, y, a in ring(6, 3):
    ball('coral', x, y, 20, 4, 4, 5)
    ball('moss', x, y, 24, 3, 2, 1.3, rz=a)
place('BerryCake', 211, -10, 41)

model('Pouf')
disc('grape', 0, 0, 8, 27, 16)
disc('lilac', 0, 0, 20, 31, 22)
ball('lilac', 0, 0, 30, 31, 31, 9)
put('cream', 0, 0, 27, 'torus(31,1.4,segs=24,rings=6)')
ball('grape', 0, 0, 39, 4, 4, 1.5)
place('Pouf', 342, 13)

# A recessed cat bed with a warm inner cushion and two upright ears.
model('KittenBed')
disc('pink', 0, 0, 6, 62, 12, 36)
put('peach', 0, 0, 16, 'torus(58,12,segs=36,rings=10)')
ball('cream', 0, 0, 12, 50, 50, 6)
for sign in (-1, 1):
    box('peach', 32 * sign, 48, 30, 25, 16, 25, 6, ry=45)
    box('pink', 32 * sign, 40, 31, 14, 3, 14, 1, ry=45)
    ball('cocoa', 14 * sign, -68, 17, 2.4, 2, 4)
    ball('pink', 22 * sign, -66, 14, 4, 2, 2)
ball('cocoa', 0, -70, 15, 3, 1.4, 2)
place('KittenBed', 305, -144, 0, -10)

model('BunnyPlush')
for sign in (-1, 1):
    ball('cream', 10 * sign, -7, 6, 9, 11, 6)
    ball('cream', 17 * sign, -2, 18, 6, 6, 10, ry=-sign * 26)
    ball('cream', sign * 9, 1, 60, 7, 6, 17, ry=sign * 10)
    ball('pink', sign * 9, -4, 60, 3, 2, 12, ry=sign * 10)
ball('blue', 0, 0, 18, 16, 14, 17)
ball('gold', 0, -14, 20, 2, 1, 2)
ball('cream', 0, 0, 40, 21, 17, 17)
for sign in (-1, 1):
    ball('cocoa', sign * 8, -15.5, 42, 2, 2, 3)
    ball('pink', sign * 12, -13, 37, 3, 1.5, 2)
ball('toast', 0, -17, 38, 2.5, 1.5, 2)
place('BunnyPlush', 159, -135, 0, 22)

model('ToyBall')
ball('mint', 0, 0, 12, 12, 12, 12)
put('cream', 0, 0, 12, 'torus(11.5,1.4,segs=16,rings=6)', ry=52)
place('ToyBall', 194, -160)
