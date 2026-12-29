"""Thirty individually numbered documents, including black pages and column-only changes."""
from pathlib import Path
import cv2 as cv
import numpy as np
from sequences import quad

cv.setNumThreads(2)
out = Path('../motion')
out.mkdir(exist_ok=True)
rng = np.random.default_rng(482672)
w, h = 540, 1173
yy, xx = np.indices((640, 480))
with (out/'series.txt').open('w') as log:
    for angle in (0, 25, 40):
        points = quad(angle, -6 if angle else 0, 3 if angle else 0)
        H = cv.getPerspectiveTransform(np.float32([[0, 0], [w-1, 0], [w-1, h-1], [0, h-1]]), points)
        x, y = cv.perspectiveTransform(np.float32(np.dstack((xx, yy))), np.linalg.inv(H)).transpose(2, 0, 1)
        dx, dy = abs(x-w/2)-w/2+60, abs(y-h/2)-h/2+60
        edge = np.hypot(dx.clip(0), dy.clip(0)) + np.minimum(np.maximum(dx, dy), 0) - 60
        desk = np.uint8(122 + 18*np.cos(.021*xx + .019*yy))
        desk[(xx > 286) & (yy % 60 < 4)] = 174
        desk[edge < 18] = 42
        desk[edge < 12] = 6
        # Repeated readings with unchanged columns on the fifth page of each group.
        for n in range(1, 31):
            seed = n - 1 if n % 5 == 0 else n
            black = seed % 4 in (1, 2)
            bg, ink = (6, 232) if black else (239, 19)
            page = np.full((h, w), bg, np.uint8)
            cv.putText(page, 'PAGE %02d' % n, (43, 68), 0, 1.4, ink, 2, cv.LINE_AA)
            cv.putText(page, '%02d  /  30' % n, (208, 1148), 0, .94, ink, 2, cv.LINE_AA)
            for row in range(24):
                for col in range(3):
                    k = n if col == 1 else seed
                    value = (3407*k + 2071*row + 923*col) % 100000
                    cv.putText(page, f'{value:05}', (36 + 166*col, 125 + row*42), 0, 1.12, ink, 2, cv.LINE_AA)
            def capture(source):
                data = cv.warpPerspective(source, H, (480, 640))
                return cv.GaussianBlur(np.where(edge < 0, data, desk), (5, 5), .71)
            clear = capture(page)
            if n in (1,3):
                # A phone on a white sheet. The sheet itself is a valid
                # document and should remain selectable in paper mode.
                sheet = np.where((xx>14) & (xx<466) & (yy>12) & (yy<623), 232, 113).astype(np.uint8)
                nested = np.where(edge<19, clear, sheet)
                assert cv.imwrite(str(out/f'sheet-{angle}-{n}.png'), nested)
                if angle==0 and n==1:
                    cv.rectangle(sheet,(120,65),(360,575),35,1)
                    cv.putText(sheet, 'TABLE', (145,180), 0, 1, 30, 2, cv.LINE_AA)
                    assert cv.imwrite(str(out/'sheet-table.png'), sheet)
            if n == 1:
                # Same content, far third defocused vs intentionally blank.
                for k, if_far in [('upper', y < .43*h), ('lower', y > .57*h), ('left', x < .43*w), ('right', x > .57*w)]:
                    blur = np.where(if_far & (edge < 0), cv.GaussianBlur(clear, (19,19), 3.5), clear)
                    cv.imwrite(str(out/f'focus-{angle}-{k}.png'), blur)
                    empty = np.where(if_far & (edge < 0), bg, clear)
                    cv.imwrite(str(out/f'focus-{angle}-{k}-blank.png'), empty)
            name = f'series-{angle}-{n}.jpg'
            frame = cv.add(clear, rng.normal(0, 1.6, clear.shape).astype(np.int16), dtype=cv.CV_8U)
            assert cv.imwrite(str(out/name), frame, [cv.IMWRITE_JPEG_QUALITY, 93])
            print(name, angle, n, *(points/[479,639]).ravel(), file=log)
