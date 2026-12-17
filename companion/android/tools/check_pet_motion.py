"""Check 0.25 atlas margins and compare idle sizes with the 0.23 assets."""
import argparse
import io
import json
import subprocess
from pathlib import Path
from statistics import mean

from PIL import Image, ImageDraw

from sample_pet_motion import COLS, LIMIT, OUT, ROOT, SIZE, STATES, WINDOW

OLD = 'e837d936c04958e7e61a56860a366910acb8727e'


def read(base, old=False):
    def blob(ext):
        path = base.with_suffix(ext)
        if old:
            ref = OLD + ':' + path.relative_to(ROOT).as_posix()
            return subprocess.check_output(['git', 'show', ref], cwd=ROOT)
        return path.read_bytes()

    meta = json.loads(blob('.json'))
    frames = []
    with Image.open(io.BytesIO(blob('.png'))) as sheet:
        n = len(meta['durations'])
        assert 1 < n <= LIMIT and min(meta['durations']) > 0
        assert meta['size'] == SIZE and meta['columns'] == COLS
        assert sheet.size == (SIZE * COLS, SIZE * ((n + COLS - 1) // COLS))
        for i in range(n):
            x, y = i % COLS * SIZE, i // COLS * SIZE
            cell = sheet.crop((x, y, x + SIZE, y + SIZE))
            left, top, right, bottom = cell.getchannel('A').getbbox()
            assert min(left, top, SIZE - right, SIZE - bottom) >= 4, (base, i)
            frames.append(cell)
    return frames, 1 if old else meta['canvasScale']


def mean_span(frames, side):
    lengths = []
    for frame in frames:
        alpha = frame.getchannel('A').resize((side, side), Image.Resampling.BILINEAR)
        l, t, r, b = alpha.point(lambda a: 255 if a >= 128 else 0).getbbox()
        lengths.append(max(r - l, b - t))
    return mean(lengths)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--reference', type=Path)
    args = parser.parse_args()
    ref = Image.new('RGB', (9 * 168, 3 * 194), '#868797')
    draw = ImageDraw.Draw(ref)
    for row, theme in enumerate(WINDOW):
        folder = OUT / theme
        idle, scale = read(folder / 'idle')
        original, _ = read(folder / 'idle', old=True)
        assert 1 <= scale <= 4
        print(theme, scale)
        for dp in (32, 64, 96, 128):
            side = round(dp * scale)
            before, after = mean_span(original, dp), mean_span(idle, side)
            print(f'{dp} dp @ mdpi: canvas {side}, old {before:.2f}, new {after:.2f}')
            assert abs(after / before - 1) <= 0.05
        count = 0
        for col, state in enumerate(STATES):
            frames, actual = read(folder / state)
            assert actual == scale
            count += len(frames)
            x, y = col * 168, row * 194
            draw.text((x + 8, y + 4), theme + ' / ' + state, fill='white')
            side = round(64 * scale)
            frame = frames[len(frames) // 2].resize((side, side), Image.Resampling.BILINEAR)
            ref.paste(frame, (x + (168 - side) // 2, y + 24 + (168 - side) // 2), frame)
        print(count, 'frames checked')
    if args.reference:
        ref.save(args.reference)


if __name__ == '__main__':
    main()
