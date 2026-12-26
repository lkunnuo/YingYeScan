"""Deterministic, separate rendering model for oblique phones, tablets and displays."""
import os
from pathlib import Path

import cv2 as cv
import numpy as np

out = Path("../holdout")
out.mkdir(exist_ok=True)
seed = int(os.environ.get("SEED", 24930))
rng = np.random.default_rng(seed)
sizes = [(1320, 2868), (1080, 2340), (1080, 2400), (1080, 2160),
         (1080, 1920), (1600, 2560), (1536, 2048), (1440, 3200),
         (1820, 2176), (1440, 3120)]
cv.setNumThreads(2)
with open(out / "holdout.txt", "w") as table:
    for j, (px, py) in enumerate(sizes):
        for case in range(12):
            ratio = px / py
            landscape = (case % 3) == 2
            w, h = round(1000 * ratio), 1000
            if landscape:
                w, h = h, w
            dark = case in [3, 7, 11]
            lit = 40 if dark else 234
            ink = 221 if dark else 27
            # Different text geometry, buttons, menu, table and camera cutout.
            screen = np.full((h, w), lit, np.uint8)
            cv.circle(screen, (w//2, 14), 10, 10, -1)
            for line, y in enumerate(range(50, h - 20, 37)):
                text = f"{line:2d}   {px} x {py}    {rng.integers(10**6, 10**7)}"
                cv.putText(screen, text, (28, y), cv.FONT_HERSHEY_DUPLEX,
                           .63, ink, 1, cv.LINE_AA)
            if w > 690:
                cv.rectangle(screen, (425, 120), (w-40, h-60), 125, 2)
                for y in range(140, h-65, 19):
                    cv.line(screen, (430, y), (w-48, y), ink, 2)
            ax = rng.uniform(-36, 36)
            ay = rng.uniform(-32, 32)
            if case in (6, 10):
                ax, ay = (42, 3) if case == 6 else (-5, -42)
            rvec = np.radians(np.array([ax, ay, rng.uniform(-6, 6)]))
            xyz = np.array([[-w, -h, 0], [w, -h, 0], [w, h, 0], [-w, h, 0]], np.float64)
            points = cv.projectPoints(xyz / 1000, rvec, np.array([0., 0., 3.1]),
                                       np.eye(3), np.zeros(5))[0].reshape(4, 2)
            points *= min(383 / np.ptp(points[:, 0]), 530 / np.ptp(points[:, 1]))
            points += ([239, 319] + rng.uniform(-16, 16, 2) -
                       (points.min(axis=0) + points.max(axis=0)) / 2)
            yy, xx = np.indices((640, 480))
            base = [30, 190, 224, 151, 57, 113][case % 6]
            frame = base + 9*np.cos(xx*.051 + yy*.017) + yy/52.
            src = np.float32([[0, 0], [w-1, 0], [w-1, h-1], [0, h-1]])
            transform = cv.getPerspectiveTransform(src, points.astype(np.float32))
            # An analytic rounded rectangle instead of polygons drawn in the frame.
            x, y = cv.perspectiveTransform(np.float32(np.dstack((xx, yy))),
                                            np.linalg.inv(transform)).transpose(2, 0, 1)
            radius = rng.uniform(.018, .095)*min(h, w)
            dx, dy = np.abs(x-w/2)-w/2+radius, np.abs(y-h/2)-h/2+radius
            sdf = (np.hypot(np.maximum(dx, 0), np.maximum(dy, 0)) +
                   np.minimum(np.maximum(dx, dy), 0) - radius)
            edge = rng.uniform(12, 28)
            frame[sdf < edge+4] = 78
            frame[sdf < edge] = 10
            content = cv.warpPerspective(screen, transform, (480, 640))
            frame[sdf < 0] = content[sdf < 0]
            frame = cv.GaussianBlur(frame, (5, 5), rng.uniform(.5, 1.18))
            if case in [2, 8, 9]:
                frame *= 0.92+0.06*np.cos(.065*yy)
            frame += rng.normal(0, 2.6, frame.shape)
            filename = f"new{j:02d}_{case:02d}.jpg"
            cv.imwrite(str(out/filename), np.uint8(frame.clip(0, 255)),
                       [cv.IMWRITE_JPEG_QUALITY, 88])
            print(filename, ratio, int(landscape), int(dark),
                  *(points / [479, 639]).ravel(), file=table)
print("Independent geometry fixtures", seed)
