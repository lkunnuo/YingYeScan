"""A fully synthetic, shareable screen scene for end-to-end camera and album QA."""
from functools import lru_cache
import os
from pathlib import Path

import cv2 as cv
import numpy as np
from PIL import Image, ImageDraw, ImageFont

out = Path("../demo")
out.mkdir(exist_ok=True)
face = os.environ.get("FONT", "/System/Library/Fonts/STHeiti Medium.ttc")

@lru_cache(None)
def font(pt):
    return ImageFont.truetype(face, pt)

def sample(number, title, subtitle, rows):
    bg, ink, dark, green, muted = "#f9f8f3","#23323b","#102934","#08745d","#54676e"
    width, height = 1320, 2868
    page = Image.new("RGB", (width, height), bg)
    d = ImageDraw.Draw(page)
    def text(x, y, msg, size, color=ink, weight=0):
        d.text((x, y), msg, font=font(size), fill=color, stroke_width=weight,
               stroke_fill=color, anchor="lt")
    text(101, 54, "09:41", 46, dark, 1)
    d.rounded_rectangle((449, 31, 872, 147), radius=59, fill="#090e10")
    text(1018, 56, "5G   87%", 41, dark, 1)
    text(93, 232, "摄影手记     /     FIELD NOTES", 40, green, 1)
    text(1132, 229, f"0{number}", 44, green, 1)
    d.line((92, 324, 1227, 324), fill="#aac6bb", width=3)
    text(88, 397, title, 98, dark, 3)
    text(95, 567, subtitle, 44, muted)
    d.rounded_rectangle((90, 706, 1230, 1236), 38, fill="#dcebe1")
    # Optical paths, perspective quadrilateral and a small corrected page.
    for x in range(134, 1220, 42):
        for y in range(752, 1210, 42):
            d.ellipse((x, y, x+3, y+3), fill="#a9cbbd")
    edges = [(241, 855), (489, 772), (571, 1126), (351, 1172)]
    d.polygon(edges, fill="#f8f9f4", outline=green, width=6)
    for i in range(1, 6):
        d.line((293+i*15, 859+i*44, 456+i*12, 811+i*45), fill=green, width=6)
    for x, y in edges:
        d.ellipse((x-12,y-12,x+12,y+12), fill=green)
    d.line((630, 952, 767, 952), fill=green, width=9)
    d.line((724, 909, 767, 952, 724, 995), fill=green, width=9)
    d.rectangle((868, 783, 1078, 1158), fill="#f8f9f4", outline=green, width=6)
    for i in range(6):
        d.line((906, 845+i*47, 1038, 845+i*47), fill=green, width=6)
    for i, (heading, body) in enumerate(rows):
        y = 1333+399*i
        text(93,y+7, f"0{i+1}", 45,green,1)
        text(207,y,heading,56,dark,2)
        for j, line in enumerate(body):
            text(206, y+107+j*74, line, 42, ink)
        d.line((95, y+337, 1219, y+337), fill="#cfdcd6", width=3)
    text(93, 2570, "映页扫描     ·     合成测试页", 37, muted)
    text(1088, 2570, f"{number} / 3", 37, muted)
    d.rounded_rectangle((443, 2814, 876, 2830), 9, fill=dark)
    page.save(out/f"screen-{number}.png")
    w,h = width, height
    quad = np.float32([[548,562],[2175,172],[2370,3482],[1118,3627]])
    if number==2:
        quad=np.float32([[656,341],[2145,566],[2460,3375],[527,3546]])
    if number==3:
        quad=np.float32([[605,239],[2561,486],[2055,3556],[452,3223]])
    H=cv.getPerspectiveTransform(np.float32([[0,0],[w-1,0],[w-1,h-1],[0,h-1]]),quad)
    big=Image.new("RGB",(w+200,h+200),"#c9c4b9")
    draw=ImageDraw.Draw(big)
    for inset,radius,fill in [(60,211,"#928779"),(52,201,"#302f2c"),(42,190,"#0c0e10")]:
        draw.rounded_rectangle((100-inset,100-inset,99+w+inset,99+h+inset),radius,fill=fill)
    mask=Image.new('L',(w,h))
    ImageDraw.Draw(mask).rounded_rectangle((0,0,w-1,h-1),151,fill=255)
    big.paste(page,(100,100),mask)
    frame=cv.warpPerspective(np.asarray(big)[:,:,::-1],H@np.array([[1.,0,-100],[0,1,-100],[0,0,1]]),
                           (2880,3840),borderMode=cv.BORDER_REPLICATE,flags=cv.INTER_CUBIC)
    gain=np.linspace(.81,1.01,3840)[:,None,None]
    frame=cv.convertScaleAbs(frame*gain)
    frame=cv.GaussianBlur(frame,(5,5),.85)
    cv.imwrite(str(out/f"angle-{number}.jpg"),frame,[cv.IMWRITE_JPEG_QUALITY,96])
    if number==1:
        preview=cv.copyMakeBorder(cv.resize(frame,(720,960),interpolation=cv.INTER_AREA),
                                  160,160,0,560,cv.BORDER_REPLICATE)
        cv.imwrite(str(out/"camera.png"),preview)

sample(1, "从斜拍到正面", "透视变化中的线条、比例与细节", [
    ("先看四角",["让四条边都在画面里，四角附近留些空隙。","屏幕轮廓完整，选框才容易贴合边缘。"]),
    ("对准远端的小字",["轻点远处靠近中间的一行文字，等字体清晰","后按下快门。固定机位时可尝试锁焦。"]),
    ("检查校正效果",["检查横线是否平直、圆点是否变形。放大后","对比画面两端，确认细小笔画都能看清。"])])
sample(2, "让文字更清楚", "先控制反光，再选择合适的扫描效果", [
    ("调整光线",["把屏幕移出灯光的反射位置，避免高光覆盖","笔画。上下移动手机，观察明暗变化。"]),
    ("保留颜色和层次",["彩色扫描适合含有插图、曲线的页面。图片","较多时，先对比彩色和灰度两种效果。"]),
    ("检查小字",["纯文字可尝试黑白扫描。放大细小的标点，","如果浅色笔画丢失，可以切换到净白灰度。"])])
sample(3, "整理多页文档", "按顺序选页，生成独立的扫描副本", [
    ("留意翻页节奏",["待画面稳定再拍摄，滑动时尽量避开文字。","翻到相似页面，检查页数是否已经增加。"]),
    ("先预览再裁边",["翻看第一页和最后一页，检查页眉和页脚。","确定没有切掉正文后，再应用到多页。"]),
    ("导出与核对",["原比例便于在手机上阅读，A4 适合打印。","打开导出的文件，核对标题、页数和顺序。"])])
