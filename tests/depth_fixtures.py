import cv2 as cv, numpy as np
from pathlib import Path
out=Path('../fixtures')
a=cv.imread(str(out/'full0.jpg'));h,w=a.shape[:2]
blur=cv.GaussianBlur(a,(15,15),3.0)
coord=np.linspace(0,1,w)[None,:,None]
for name,center in [('base',.5),('focus0',.27),('focus1',.73)]:
    mask=np.minimum(1,np.maximum(0,(np.abs(coord-center)-.015)/.18))
    b=np.uint8(a*(1-mask)+blur*mask)
    if name!='base':
        dx=5 if name=='focus0' else -4
        M=np.array([[1.001,.0003,dx],[.0002,1.001,-1.6*dx],[0,0,1.0]])
        b=cv.warpPerspective(b,M,(w,h),borderMode=cv.BORDER_REFLECT)
    cv.imwrite(str(out/(name+'.jpg')),b,[cv.IMWRITE_JPEG_QUALITY,97])
