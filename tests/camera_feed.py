"""Generate deterministic video inputs for an Android emulator's rear camera."""
import argparse
from pathlib import Path
import subprocess

import cv2 as cv


def pages(root, scenario):
    if scenario == 'series':
        # Includes six pages with unchanged outer columns. Pause on every sixth
        # item to distinguish a genuine page turn from extended dwell time.
        for n in range(1, 31):
            pose = [0, 25, 40][(n - 1) // 10]
            hold = 76 if n == 1 else 122 if n == 30 else 37 if n % 6 == 0 else 19
            yield root / 'motion' / f'series-{pose}-{n}.jpg', hold
        return
    if scenario == 'stripe':
        prefix = 'border-stripe'
        plan = [('black', 91), ('gradient', 42), ('white', 43), ('low', 146)]
    else:
        prefix = 'night-01'
        plan = [('white', 70), ('black', 39), ('low', 39), ('gradient', 100)]
    for name, hold in plan:
        yield root / 'night' / f'{prefix}-{name}.jpg', hold


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=Path, help='Generated directory printed by tests/run.sh')
    parser.add_argument('scenario', choices=['night', 'stripe', 'series'])
    parser.add_argument('output', type=Path, help='A new, non-existing .mp4 file')
    args = parser.parse_args()
    if args.output.exists():
        parser.error('Use a new output path')
    plan = list(pages(args.root, args.scenario))
    for filename, _ in plan:
        if not filename.is_file():
            parser.error(f'Missing generated image {filename}')
    series = args.scenario == 'series'
    previous = None
    clock = 0
    # Android Emulator on ARM64 with a 1280 x 960 stream and rotation 90.
    # The emulator reads the left side of the square sensor texture.
    cmd = ['ffmpeg', '-loglevel', 'error', '-n', '-f', 'rawvideo', '-pix_fmt', 'gray',
           '-s', '1280x1280', '-r', '10', '-i', '-', '-an', '-vcodec', 'libx264',
           '-preset', 'veryfast', '-crf', '12' if series else '13',
           '-pix_fmt', 'yuv420p', '-movflags', 'faststart', str(args.output)]
    with subprocess.Popen(cmd, stdin=subprocess.PIPE) as encoder:
        for filename, count in plan:
            image = cv.imread(str(filename), cv.IMREAD_GRAYSCALE)
            if image is None or image.shape != (640, 480):
                raise ValueError(filename)
            frame = cv.copyMakeBorder(cv.resize(image, (720, 960)),
                                      160, 160, 0, 560, cv.BORDER_REPLICATE)
            if series and previous is not None:
                for weight in (.25, .55, .8):
                    blend = cv.addWeighted(previous, 1 - weight, frame, weight, 0)
                    encoder.stdin.write(blend.tobytes())
                    clock += 1
            print(f'{clock / 10:5.1f} s  {filename.name}  hold={count / 10:.1f} s')
            pixels = frame.tobytes()
            for _ in range(count):
                encoder.stdin.write(pixels)
            clock += count
            previous = frame
        encoder.stdin.close()
        if encoder.wait():
            raise RuntimeError('ffmpeg failed')


if __name__ == '__main__':
    main()
