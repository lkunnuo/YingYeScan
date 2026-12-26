import os,math,cv2 as cv,numpy as np
from pathlib import Path
from PIL import Image,ImageDraw,ImageFont
out=Path('../fixtures')
out.mkdir(exist_ok=True)
fontfile=os.environ.get("FONT","/System/Library/Fonts/STHeiti Medium.ttc")
rng=np.random.default_rng(412)
def render(n,night=False,quiet=False):
    bg,ink=((32,34,39),(244,244,249)) if night else ((248,249,251),(29,35,40))
    im=Image.new("RGB",(660,1434),bg)
    d=ImageDraw.Draw(im)
    def txt(x,y,s,b=20,c=ink):d.text((x,y),s,fill=c,font=ImageFont.truetype(fontfile,b))
    txt(60,27,"09:41",23)
    d.rounded_rectangle((237,16,423,66),25,fill='#050607')
    txt(520,27,"5G   85%",19)
    txt(45,118,'光学与成像  /  第 %02d 页'%n,33)
    txt(46,182,'屏幕小字与斜拍测试     YINGYE SCAN    %02d'%n,21,(17,157,125))
    d.line((48,235,612,235),fill=ink,width=1)
    lines=["圆角显示屏的四条边应当笔直，注意上方的小字。","使用不同的焦距，记录中心和边缘的文字清晰度。","ABCD  QHKW   0123456789   8B  0O   3.1415926", "12 × 35 = 420   测量结果   0.025 mm   ± 5%","根据实际画面选择曝光，保留文字笔画中的空隙。"]
    for i in range(21):
        txt(46,267+i*51,lines[(i+(0 if quiet else n))%5],17+i%5)
    txt(46,1355,"档案  6407   ·   试验样张    %02d/99"%n,21)
    d.rounded_rectangle((220,1410,440,1417),3,fill=ink)
    return np.asarray(im)[:,:,::-1].copy()
def compose(num,ax,ay,az,dx,dy,style,scale=1,doc=0):
    alpha,beta,gamma=np.radians([ax,ay,az]);ca,sa=np.cos(alpha),np.sin(alpha);cb,sb=np.cos(beta),np.sin(beta);cg,sg=np.cos(gamma),np.sin(gamma)
    R=np.array([[cg,-sg,0],[sg,cg,0],[0,0,1]]) @ np.array([[cb,0,sb],[0,1,0],[-sb,0,cb]]) @ np.array([[1,0,0],[0,ca,-sa],[0,sa,ca]])
    W,H=480*scale,640*scale
    pts=np.array([[-.46,-1,0],[.46,-1,0],[.46,1,0],[-.46,1,0]]) @ R.T
    xy=(pts[:,:2]/(pts[:,2:]+2.83))*590
    xy*=min(1.26,534/np.ptp(xy[:,1]),387/np.ptp(xy[:,0]))
    xy+=np.array([240+dx,320+dy])-(xy.max(axis=0)+xy.min(axis=0))*.5
    dest=np.float32(xy*scale)
    src=np.float32([[0,0],[659,0],[659,1433],[0,1433]])
    M=cv.getPerspectiveTransform(src,dest)
    paper=render(doc,style in [2,4],doc>=10)
    frame=np.zeros((H,W,3),np.uint8)
    frame[:]=[(40,38,36),(236,237,241),(142,138,124),(66,115,156),(20,19,17),(184,169,186)][style]
    if style==3:
        for z in range(0,H,9*scale):cv.line(frame,(0,z),(W,z+110*scale),(53,99,149),scale)
    if style==5:
        cv.rectangle(frame,(0,60*scale),(310*scale,550*scale),(244,244,244),-1)
        cv.circle(frame,(450*scale,540*scale),72*scale,(35,33,32),-1)
    def box(m,r,color):
        u=Image.new("L",(820,1594));ImageDraw.Draw(u).rounded_rectangle((80-m,80-m,739+m,1513+m),r,fill=255)
        mask=cv.warpPerspective(np.asarray(u),M@np.array([[1,0,-80],[0,1,-80],[0,0,1]]),(W,H))
        frame[mask>127]=color
    box(37,126,(65,63,68));box(29,118,(9,8,7))
    u=Image.new("L",(660,1434));ImageDraw.Draw(u).rounded_rectangle((0,0,659,1433),88,fill=255)
    mask=cv.warpPerspective(np.asarray(u),M,(W,H))
    content=cv.warpPerspective(paper,M,(W,H),flags=cv.INTER_CUBIC)
    frame[mask>127]=content[mask>127]
    frame=cv.GaussianBlur(frame,(5,5),.72 if scale==1 else .95)
    frame=cv.add(frame,rng.normal(0,2.0,frame.shape).astype(np.int16),dtype=cv.CV_8U)
    cv.imwrite(str(out/(num+'.jpg')),frame,[cv.IMWRITE_JPEG_QUALITY,96])
    return dest.flatten()/np.array([W-1,H-1]*4)
with open(out/'cases.txt','w') as f:
    for i,(ax,ay,az) in enumerate([(0,0,0),(-20,0,2),(30,0,-4),(40,0,6),(0,32,4),(0,-40,-3),(-20,26,9),(28,-20,-6)]):
        for st in range(6):
            name='a%02d_%d'%(i,st)
            p=compose(name,ax,ay,az,int(rng.integers(-24,25)),int(rng.integers(-29,30)),st)
            f.write(name+' '+' '.join(map(str,p))+'\n')
    for n in [1,2,3,10,11]: compose('turn%d'%n,28,-17,3,2,0,1,doc=n)
for i,angles in enumerate([(30,0,-4),(0,40,5),(-33,12,3)]):compose('full%d'%i,*angles,0,0,1,scale=6,doc=i+1)
