"""Reproducible grayscale camera input sequences. All pages are synthetic."""
import os,subprocess,math
from pathlib import Path
from PIL import Image,ImageDraw,ImageFont
import cv2 as cv,numpy as np
from functools import lru_cache
root=Path('../motion')
root.mkdir(exist_ok=True)
rng=np.random.default_rng(7340)
fontfile=os.environ.get("FONT","/System/Library/Fonts/STHeiti Medium.ttc")
@lru_cache(None)
def font(n):return ImageFont.truetype(fontfile,n)
@lru_cache(None)
def page(n,dark=False):
    bg,ink,accent=('#191d21','#ededee','#62e7bd') if dark else ('#f6f8f8','#192633','#037c67')
    im=Image.new('RGB',(660,1434),bg)
    d=ImageDraw.Draw(im)
    def text(x,y,s,size=24,color=ink):d.text((x,y),s,fill=color,font=font(size))
    text(49,29,"09:41",22)
    d.rounded_rectangle((230,14,430,62),24,fill='#080b0c')
    text(519,27,'5G   87%',19)
    text(45,110,'成像测试   /   0%d'%n,23,accent)
    text(45,165,['屏幕的采样与色彩','相机的自动对焦','照片的几何校正','纸张和手机屏幕','纸张和手机屏幕','移动与稳定','显示屏的刷新','页面的方向'][n-1],36)
    d.line((46,241,614,241),fill=accent,width=2)
    lines=['这一组用于校对文字、数字、符号和图表。','斜拍时应检查四角，避免遗漏任何内容。','倾斜角度越大，远端细节越难辨认。','边框应贴紧屏幕，文字不应被拉长。','拍摄连续页面时，每一页暂停片刻。','不要挡住正在拍摄的页面。','Aa  HN  QK  12345678   8B  0O  1l','将远处的小字与近处的小字进行比较。','倾斜画面经过校正后，应恢复正常比例。','手指离开后再扫描，可避免内容被遮挡。','页面翻动过程中保留上一张清晰的照片。','相似页面也需要保持正确的顺序。']
    z=4 if n==5 else n
    for k in range(20):
        y=270+54*k
        text(46,y,'%02d'% (k+1),16,accent)
        if k in (4,12):
            d.rounded_rectangle((99,y-5,566,y+30),5,fill=('#364740' if dark else '#dceae4'))
            text(112,y,'参数 %d   ·   0.%d mm    4.6 × 28.2'%(n,z),19,ink)
        else:text(98,y,lines[(k+3*z+k*z//3)%len(lines)],18+(k+z)%6,ink)
    text(50,1369,'PAGE   %02d  /  08'%n,20,accent)
    d.rounded_rectangle((220,1409,440,1417),4,fill=ink)
    return np.ascontiguousarray(np.asarray(im)[:,:,::-1])
def quad(ax,ay,az):
    x,y,z=np.radians([ax,ay,az]);cx,sx,cy,sy,cz,sz=np.cos(x),np.sin(x),np.cos(y),np.sin(y),np.cos(z),np.sin(z)
    r=np.array([[cz,-sz,0],[sz,cz,0],[0,0,1]]) @ np.array([[cy,0,sy],[0,1,0],[-sy,0,cy]]) @ np.array([[1,0,0],[0,cx,-sx],[0,sx,cx]])
    xyz=np.array([[-.46025,-1,0],[.46025,-1,0],[.46025,1,0],[-.46025,1,0]]) @ r.T
    p=xyz[:,:2]/(xyz[:,2:]+2.59)
    p*=min(540/np.ptp(p[:,1]),390/np.ptp(p[:,0]))
    return np.float32(p+[240,320]-(p.max(axis=0)+p.min(axis=0))*.5)
@lru_cache(None)
def screen(n,dark,pose,color):
    q=quad(*pose)
    a=cv.getPerspectiveTransform(np.float32([[0,0],[659,0],[659,1433],[0,1433]]),q)
    im=Image.new("RGB",(790,1564),color)
    draw=ImageDraw.Draw(im)
    for dx,shade in [(36,(80,80,86)),(31,(7,7,8))]:
        draw.rounded_rectangle((65-dx,65-dx,724+dx,1498+dx),radius=88+dx,fill=shade)
    u=Image.new('L',(660,1434));ImageDraw.Draw(u).rounded_rectangle((0,0,659,1433),88,fill=255)
    im.paste(Image.fromarray(page(n,dark)[:,:,::-1]),(65,65),u)
    return cv.warpPerspective(np.asarray(im)[:,:,::-1],a@np.array([[1,0,-65],[0,1,-65],[0,0,1.]]),(480,640),flags=cv.INTER_LINEAR,borderMode=cv.BORDER_REPLICATE)
def clip(key,pose,plan,noise=2,jitter=.2,color=(41,43,47),dark=False):
    frames=[]
    with open(root/(key+'.txt'),'w') as f:
        for n,length,kind in plan:
            for k in range(length):
                t=len(frames);q=quad(*pose);base=screen(n,dark,pose,color).copy()
                gain=1;offset=0;blur=.73;amount=jitter
                if kind=="swipe":
                    m=int((k+1)*480/(length+1))
                    nextFrame=screen(n+1,dark,pose,color)
                    base=np.concatenate((base[:,m:],nextFrame[:,:m]),axis=1)
                    blur=1.7
                elif kind=="blur":blur=3.2
                elif kind=="drift":gain=1-.28*min(1,k/9)
                elif kind=="shake":amount=5.5
                elif kind=="shift":offset=7
                elif kind=="finger":
                    tip=(237,390)
                    cv.line(base,(493,463),tip,(102,143,190),53,cv.LINE_AA)
                    cv.ellipse(base,(246,392),(20,16),15,0,360,(144,170,212),-1)
                elif kind=="band":
                    bands=(1+np.sin(np.arange(640)*.056+t)*.070)[:,None,None]
                    base=np.uint8(np.clip(base*bands,0,255))
                elif kind=="partial":
                    base[:115]=88
                elif kind=='blank':
                    base[:]=55
                dx,dy=rng.normal(0,amount,2);dx+=offset
                if kind=='fixed':dx=dy=0
                mat=np.float32([[1,0,dx],[0,1,dy]])
                frame=cv.warpAffine(base,mat,(480,640),borderMode=cv.BORDER_REPLICATE)
                frame=cv.GaussianBlur(frame,(0,0),blur)
                frame=cv.convertScaleAbs(frame,alpha=gain)
                gray=cv.cvtColor(frame,cv.COLOR_BGR2GRAY)
                gray=cv.add(gray,rng.normal(0,noise,(640,480)).astype(np.int16),dtype=cv.CV_8U)
                cv.imwrite(str(root/('%s%03d.jpg'%(key,t))),gray,[cv.IMWRITE_JPEG_QUALITY,91])
                f.write('%s%03d %d %s '%(key,t,n,kind)+' '.join('%.6f'%v for v in ((q+[dx,dy])/[479,639]).ravel())+'\n')
                frames.append(frame)
    return frames
def video(seq):
    cmd=['ffmpeg','-loglevel','error','-y','-f','rawvideo','-pix_fmt','bgr24','-s','1280x1280','-r','10','-i','-','-an','-vcodec','libx264','-preset','veryfast','-crf','13','-pix_fmt','yuv420p','-movflags','faststart',str(root/'pages.mp4')]
    p=subprocess.Popen(cmd,stdin=subprocess.PIPE)
    for frame in (seq[:1]*35+seq+seq[-1:]*20):
        padded=cv.copyMakeBorder(cv.resize(frame,(720,960)),160,160,0,560,cv.BORDER_REPLICATE)
        p.stdin.write(padded.tobytes())
    p.stdin.close();assert p.wait()==0
if __name__=='__main__':
    cv.setNumThreads(3)
    normal=[(n,17,'still') if t==0 else (n,4,'swipe') for n in range(1,5) for t in range(2 if n<4 else 1)]
    clip('steady',(4,0,2),normal)
    clip('angle',(12,-36,-6),normal,3,.65)
    clip('dark',(22,12,2),normal,2,.3,(131,126,117),True)
    clip('shake',(8,-30,4),[(1,25,'shake'),(1,25,'still'),(1,22,'shift'),(1,24,'drift'),(1,20,'still')],3,.52)
    clip('similar',(14,-17,3),[(4,21,'still'),(4,5,'swipe'),(5,25,'still'),(5,14,'drift'),(5,17,'still')])
    clip('obstacle',(0,22,4),[(1,18,'still'),(1,14,'finger'),(1,12,'still'),(2,18,'blur'),(2,19,'still'),(3,14,'partial'),(3,18,'still')])
    clip('bands',(28,0,1),[(1,23,'band'),(1,7,'swipe'),(2,30,'band'),(2,21,'still')])
    mix=[(1,28,'still'),(1,13,'finger'),(1,13,'still'),(1,6,'swipe'),(2,24,'still'),(2,5,'swipe'),(3,18,'blur'),(3,25,'still'),(3,5,'swipe'),(4,21,'still')]
    motion=clip('mix',(-14,29,-3),mix,1,.2)
    if os.environ.get('VIDEO')=='1':video(motion)
    print("motion data complete")
