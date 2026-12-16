"""Open studio. A workstation is a set of independent, replaceable props."""
from math import sin, cos, pi
from shapes import model, place, put, flat, box, disc, ball

XS = (-319, -199, -79, 41)
DESK_Y = 160
PAD_Y = 46
variants = [('Apricot', 'pink'), ('Honey', 'gold'), ('Lagoon', 'mint'), ('Iris', 'lilac')]

model('Floor')
flat('teal',0,0,5,784,474,10,33)
flat('oak',0,0,10,792,482,9,35)
flat('cream',0,0,15,790,480,6,34)
for y in range(-192,193,48):
    box('oak',0,y,18.03,782,.55,.06)
# Tiny brass feet and a double-line inlay on the deck edge.
for x in (-335,335):
    for y in (-190,190):
        disc('toast',x,y,1.5,20,3)
flat('butter',0,0,11,793,483,1.6,35)
place('Floor',0,0,-18)

model('DenimMat')
flat('denim',0,0,.45,482,249,.9,25)
flat('snow',0,0,1,476,243,.5,22)
flat('pine',0,0,1.4,471,238,.4,20)
for i in range(27):
    for y in (-113,113):
        box('ice',(i-13)*16,y,1.68,8,1.5,.16)
place('DenimMat',-139,98)
model('Desk')
flat('toast',0,0,51,114,81,7,9)
flat('oak',0,0,55,116,83,6,9)
box('cream',-36,0,25,33,67,48,4)
for z in (14,36):
    box('pine',-36,-34,z,29,4,19,1.95)
    box('toast',-36,-37,z+3,11,3,2.7,1)
for y in (-28,28):
    disc('teal',43,y,25,5,50,12)
    disc('gold',43,y,3,5.25,6,12)
box('toast',3,29,34,76,5,13,2)

model('Keyboard')
flat('denim',0,0,1,54,20,2,3)
flat('ice',0,0,2.2,53,19,1.6,3)
for row in range(3):
    for col in range(9):
        if row == 0 and 2 <= col <= 6:
            continue
        box('mint' if col==8 else 'sky' if row==2 else 'pine', (col-4)*5.55,(row-1)*5,3.5,4.8,4,1.45,.4)
box('pine',0,-5,3.5,27,4,1.5,.5)

model('Mouse')
ball('ice',0,0,3,6,8,4.2)
box('denim',0,2,7,1.5,4,1,.35)

model('PencilPot')
disc('teal',0,0,9,7,18,16)
disc('gold',0,0,16,7.5,2,16)
for x,y,c,a,h in [(-3,1,'pink',-12,30),(1,-1,'gold',4,33),(4,2,'blue',10,28)]:
    disc(c,x,y,h-9,1.5,17,8,ry=a)
    put('oak',x+9*sin(a*pi/180),y,h+1,'cone(1.5,0.2,4,segs=8)',ry=a)

model('Succulent')
put('ice',0,0,7,'cone(7,10,14,segs=14)')
disc('gold',0,0,13,10,2,16)
disc('cocoa',0,0,14,9,1,16)
for i in range(6):
    a=pi*i/3
    ball('moss' if i%2 else 'leaf',6*cos(a),6*sin(a),19,4,3,9,ry=47,rz=60*i)
ball('mint',0,0,23,5,5,10)

model('Coffee')
put('peach',0,0,8,'cone(7,8,16,segs=18)')
disc('cocoa',0,0,16,7,.4,16)
put('peach',-8,0,9,'torus(4,1.3,segs=12,rings=6)',rx=90)
ball('ice',0,-7.4,8,3,.9,3)

model('Notes')
for i,c in enumerate(('butter','pink','ice')):
    box(c,0,0,1.5+i*3,18,22,3,.75,rz=5*i)
box('coral',-2,-2,9.5,10,1,1)
box('coral',-3,-5,9.5,8,1,1)

for i, (title,c) in enumerate(variants):
    x = XS[i]
    model('Monitor'+title)
    flat('cream',0,0,2,39,22,4,5)
    box('toast',0,4,12,11,9,19,3)
    box(c,0,0,45,89,18,57,8)
    box('ink',0,-7,47,79,10,45,4.8)
    # Keep the glass clear for the runtime panel. Controls sit on the bezel.
    ball('ice',30,-9,20,2,1,1.4)
    for j in range(3):box('cream',-29+j*4,-9,20,2.5,1,1.3,.4)
    # Each item is editable separately, with desktop height inherited from the mat.
    place('Desk',x,DESK_Y,1.6,station=i)
    place('Monitor'+title,x,168,59.6,station=i)
    place('Keyboard',x,134,59.6,station=i)
    place('Mouse',x+36,134,59.6,station=i)
    place(['Coffee','Notes','PencilPot','Succulent'][i],x-41,135,59.6,station=i)
    model('Pad'+title)
    for radius,level,color in [(49,.2,c),(45,.5,'ice'),(43,.75,c)]:
        disc(color,0,0,level,radius,.4,40)
    ball('ice',0,-32,1,5,3,.3)
    for k in (-1,0,1):
        ball('ice',k*4,-26-abs(k),1,1.6,2,.3)
    place('Pad'+title,x,PAD_Y,1.6)

# A low printing station and a little courier bot leave the centre lane unobstructed.
model('SupplyCart')
for x in (-35,35):
    for y in (-25,25):
        disc('ink',x,y,5,5,5,12,rx=90)
        disc('teal',x,y,29,2.5,43,10)
for z in (12,46):
    flat('teal',0,0,z,83,60,6,8)
for i,c in enumerate(('gold','pink','sky')):
    box(c,0,0,18+i*7,50,42,6.8,1.4)
    box('ice',0,-21,18+i*7,42,1,4)
place('SupplyCart',-332,-133,0,-12)
model('Printer')
box('ice',0,0,14,65,44,28,6)
box('denim',0,-20,11,50,6,8,2)
box('mint',0,1,29,63,41,8,3.5)
box('ink',0,8,33,45,3,1)
box('snow',0,10,43,37,1,21,.35,rx=-9)
box('cream',0,-24,11,35,22,1,.3)
for i in range(3):
    box('denim',-3,-24-3*i,11.6,21-4*i,1,.3)
ball('gold',24,-20,24,3,2,2)
place('Printer',-332,-133,49,-12)

model('CourierBot')
disc('denim',0,0,6,27,10)
disc('mint',0,0,12,29,9)
ball('ice',0,0,17,29,29,8)
box('ink',0,-24,17,34,10,13,4)
for i in (-1,1):
    ball('sky',i*8,-29,18,2,1,3.4)
    box('mint',i*17,-5,25,12,9,12,3,ry=45)
disc('teal',0,6,25,9,5,16)
disc('butter',0,6,28,6,2,16)
place('CourierBot',-222,-170,0,23)
model('PawPrint')
ball('oak',0,0,.16,6,5,.16)
for i in (-1,0,1):ball('oak',i*5,7-abs(i)*2,.16,2,2.7,.16)
for i in range(6):
    place('PawPrint',-152+i*45,-149+12*(i%2)+4*i,0,-77+(-1)**i*9)
