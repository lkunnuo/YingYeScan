"""Hold camera pose and noise fixed while moving lines behind the screen."""
from pathlib import Path
import cv2 as cv
import numpy as np

out = Path('../night')
out.mkdir(exist_ok=True)
cv.setNumThreads(2)

# A problematic synthetic projection from night.py (seed 98203).
quad = np.float32([[92.63, 92.06], [375.52, 48.75], [413.41, 550.72], [194.17, 599.32]])
w, h = 405, 880
yy, xx = np.indices((640, 480))
T = cv.getPerspectiveTransform(np.float32([[0, 0], [w-1, 0], [w-1, h-1], [0, h-1]]), quad)
x, y = cv.perspectiveTransform(np.float32(np.dstack((xx, yy))), np.linalg.inv(T)).transpose(2, 0, 1)
dx, dy = abs(x - w/2) - w/2 + 46, abs(y - h/2) - h/2 + 46
sdf = np.hypot(dx.clip(0), dy.clip(0)) + np.minimum(np.maximum(dx, dy), 0) - 46
noise = np.random.default_rng(947).normal(0, 2.4, xx.shape)
Y, X = np.indices((h, w))
with (out/'borders.txt').open('w') as labels:
    print(*(quad/[479, 639]).ravel(), file=labels)
    for label, offset in [('clear', None), ('stripe', 0), ('up', -19), ('down', 13),
                          ('light', 0), ('glass', None)]:
        desk = np.full(xx.shape, 150., float)
        desk[(xx > 210) & (yy < 345)] = 38
        desk[(yy > 380) & (xx < 300)] = 22
        desk[yy > 506] = 90
        keys = (xx > 282) & (yy > 400)
        desk[keys] = 64
        if offset is not None:
            desk[keys & ((yy-offset) % 43 < 4)] += 63
        desk += 5*np.sin(.062*xx + .046*yy)
        desk[sdf < 15] = 44
        desk[sdf < 11] = 6
        if label == 'light':  # light case, black inner rim
            desk[sdf < 15] = 175
            desk[sdf < 6] = 10
        if label == 'glass':  # reflection along one side, no uniformly dark rim
            desk[(sdf < 15) & (x > w-14)] = 83
        for kind, level in [('white', 239), ('black', 5), ('low', 21), ('gradient', 15)]:
            page = np.full((h, w), level, np.uint8)
            ink = 20 if kind == 'white' else 236
            if kind == 'gradient':
                page[:] = level + 105*np.exp(-((Y-300-90*np.sin(X/120))/260)**2)
                cv.putText(page, '08:27', (12, 350), 0, 4.1, 195, 9, cv.LINE_AA)
                cv.ellipse(page, (0, 360), (485, 150), -12, 0, 180, 183, 3)
                cv.circle(page, (310, 250), 27, 250, 11)
            else:
                for j in range(1, 26):
                    cv.putText(page, f'{j:02d}   {123479*(j+1)}   test text', (24, 33*j),
                               cv.FONT_HERSHEY_DUPLEX, .77, ink, 1, cv.LINE_AA)
            # Preserve visible witness marks at the top, bottom and in all four corners.
            for v in [15, h - 16]:
                cv.line(page, (132, v), (271, v), ink, 5)
                for u in [44, w - 45]:
                    cv.circle(page, (u, v), 7, ink, -1)
            picture = cv.warpPerspective(page, T, (480, 640))
            frame = np.where(sdf < 0, picture, desk)
            frame = cv.GaussianBlur(frame, (5, 5), .83) + noise
            name = f'border-{label}-{kind}.jpg'
            assert cv.imwrite(str(out/name), np.uint8(frame.clip(0, 255)), [cv.IMWRITE_JPEG_QUALITY, 91])
            print(name, kind, file=labels)
