"""Dark OLED, dim wallpaper and mixed light. All images are generated locally."""
import os
from pathlib import Path
import cv2 as cv
import numpy as np
out = Path('../night')
out.mkdir(exist_ok=True)
rng = np.random.default_rng(int(os.environ.get('NIGHT_SEED', '3129')))
cv.setNumThreads(2)
ratio = 1260/2736
w, h = round(880*ratio), 880
yy, xx = np.indices((640, 480))
table = (out/'night.txt').open('w')
cards = (out/'cards.txt').open('w')
pictures = np.random.default_rng(5017)
for case in range(20):
    a = np.radians([rng.uniform(-33,33),rng.uniform(-36,36),rng.uniform(-10,10)])
    corners = np.float64([[-ratio,-1,0],[ratio,-1,0],[ratio,1,0],[-ratio,1,0]])
    p = cv.projectPoints(corners, a, np.array([0.,0.,3.35]), np.eye(3), np.zeros(5))[0].reshape(4,2)
    p *= min(392/np.ptp(p[:,0]),rng.uniform(368,554)/np.ptp(p[:,1]))
    p += [239,319]+rng.uniform(-20,20,2)-(p.max(0)+p.min(0))/2
    T = cv.getPerspectiveTransform(np.float32([[0,0],[w-1,0],[w-1,h-1],[0,h-1]]),np.float32(p))
    x,y = cv.perspectiveTransform(np.float32(np.dstack((xx,yy))),np.linalg.inv(T)).transpose(2,0,1)
    dx,dy = abs(x-w/2)-w/2+46,abs(y-h/2)-h/2+46
    sdf = np.hypot(dx.clip(0),dy.clip(0))+np.minimum(np.maximum(dx,dy),0)-46
    background = np.full(xx.shape,[150,68,26,115,38][case%5],float)
    background[(xx>210)&(yy<345)] = [38,18,55,50,26][case%5]
    background[(yy>380)&(xx<300)] = 22
    background[yy>506] = 90
    background[(xx>282)&(yy>400)] = 64+(yy[(xx>282)&(yy>400)]%43<4)*63
    background += 5*np.sin(.062*xx+.046*yy)
    background[sdf<15] = [49,76,44,59][case%4]
    background[sdf<11] = 6
    for kind in ['white','black','low','gradient']:
        page = np.full((h,w),dict(white=239,black=5,low=21,gradient=15)[kind],np.uint8)
        ink = 20 if kind=='white' else 236
        if kind=='gradient':
            Y,X = np.indices((h,w))
            page[:] = 15+np.exp(-((Y-300-90*np.sin(X/120))/260)**2)*105
            cv.putText(page,'21:58',(16,350),cv.FONT_HERSHEY_SIMPLEX,4.1,195,9,cv.LINE_AA)
            cv.ellipse(page,(0,360),(485,150),-12,0,180,183,3)
            cv.circle(page,(310,250),27,250,11)
        else:
            for j in range(1,26):
                z = rng.integers(1,9999999)
                cv.putText(page,f'{j:02d}   {z}   test text',(24,33*j),cv.FONT_HERSHEY_DUPLEX,.77,ink,1,cv.LINE_AA)
        cv.rectangle(page,(140,10),(262,33),5,-1)
        cv.line(page,(130,h-10),(270,h-10),ink,5)
        if kind=='gradient': cv.putText(page,'65%',(180,h-115),0,.8,245,2)
        frame=background.copy()
        content = cv.warpPerspective(page,T,(480,640))
        frame[sdf<0] = content[sdf<0]
        frame=cv.GaussianBlur(frame,(5,5),rng.uniform(.55,1.18))
        frame+=rng.normal(0,2.4,frame.shape)
        fn=f'night-{case:02d}-{kind}.jpg'
        cv.imwrite(str(out/fn),np.uint8(frame.clip(0,255)),[cv.IMWRITE_JPEG_QUALITY,91])
        print(fn,kind,*(p/[479,639]).ravel(),file=table)
    # Bright inset pictures with bars above and below. Shapes inside the
    # image meet the right edge of the screen without crossing the bezel.
    for level in (7, 228):
        page = np.full((h,w),level,np.uint8)
        top, bottom = 95, 723
        page[top:bottom] = 176
        cv.rectangle(page,(0,top+24),(w-1,top+222),52,-1)
        cv.rectangle(page,(0,top+294),(w-1,top+335),18,-1)
        cv.rectangle(page,(0,top+370),(w-1,bottom),222,-1)
        for i in range(4):
            cv.rectangle(page,(22,top+63+28*i),(137+15*i,top+73+28*i),185,-1)
        cv.rectangle(page,(276,top+19),(369,top+296),15,-1)
        cv.rectangle(page,(285,top+46),(360,top+162),78,-1)
        cv.putText(page,'24',(298,top+99),0,1,248,2)
        for by in (top+23, top+197):
            cv.line(page,(w-1,by),(330,by+16),146,51,cv.LINE_AA)
            cv.line(page,(w-1,by-5),(336,by+11),197,25,cv.LINE_AA)
        frame=background.copy()
        content=cv.warpPerspective(page,T,(480,640))
        frame[sdf<0]=content[sdf<0]
        frame=cv.GaussianBlur(frame,(5,5),pictures.uniform(.6,1.1))
        frame+=pictures.normal(0,2.,frame.shape)
        fn=f'inset-{case:02d}-{level}.jpg'
        cv.imwrite(str(out/fn),np.uint8(frame.clip(0,255)),[cv.IMWRITE_JPEG_QUALITY,91])
        print(fn,*(p/[479,639]).ravel(),file=cards)
table.close()
cards.close()
