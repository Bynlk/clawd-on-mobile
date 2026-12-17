"""Read-only registration check against 0.25's frozen desktop-space reference."""
import json
import math

from PIL import Image, ImageChops
from playwright.sync_api import sync_playwright

from sample_pet_motion import COLS, SIZE, WINDOW, generate

# Desktop-space span of the full union and idle, then projected (centerX, baselineY).
# Frozen checkpoints avoid a moving target if sampler placement changes.
REFERENCE = {
    'clawd': (606.825, 197 * 576 * .58 / 20 * 45 / 576, 101.144, 185.468),
    'calico': (439.236, 426 * 266 / 576 * 1.015 * 576 * .35 / 160, 99.773, 146.029),
    'cloudling': (527.67, 140 * 88 * .41 / 24, 94.165, 137.175),
}
SIZES = (32, 64, 96, 128)


def centroid(alpha):
    # Compare the same time sample, never centers across different poses.
    x, y = alpha.getprojection()  # verify a nonempty frame before normalization
    if not any(x) or not any(y):
        raise ValueError('Blank frame')
    def center(strip):
        weights = list(strip.get_flattened_data())
        return sum((i + .5) * a for i, a in enumerate(weights)) / sum(weights)
    plane = alpha.convert('F')
    return (center(plane.resize((SIZE, 1), Image.Resampling.BOX)),
            center(plane.resize((1, SIZE), Image.Resampling.BOX)))


def body_mask(cell):
    # clawd-happy.svg: #DE886D body; gold step-end flashes appear independently.
    mask = cell.getchannel('A')
    for channel, target in zip('RGB', (222, 136, 109)):
        keep = cell.getchannel(channel).point(lambda c: 255 if abs(c - target) <= 12 else 0)
        mask = ImageChops.multiply(mask, keep)
    return mask


class Registration:
    def __init__(self, theme):
        self.reference = REFERENCE[theme]
        self.records = {}
        self.maxima = [0.] * len(SIZES)

    def record(self, config, state, name, frames):
        # Independently invert renderer.js's center / bottom placement.
        layout = config['layout']
        view = config['viewBox']
        obj = config['objectScale']
        shift = obj.get('fileOffsets', {}).get(name, {})
        factor = obj.get('fileScales', {}).get(name, 1.)
        w, h = frames[0][0].size
        unit = layout['visibleHeightRatio'] * 576 / layout['contentBox']['height'] * factor
        px = w / view['width']
        height = h if name.endswith('.apng') else w * (
            .75 if name.startswith('calico-') else view['height'] / view['width'])
        cx = (layout['centerX'] - view['x'] - shift.get('x', 0) / unit) * px
        baseline = (h + height) / 2 - (
            view['y'] + view['height'] - layout['baselineY'] - shift.get('y', 0) / unit) * px
        left = min(im.getbbox()[0] for im, _ in frames)
        top = min(im.getbbox()[1] for im, _ in frames)
        self.records[state] = (cx, baseline), (left, top), unit / px

    def verify(self, dest, sheet, meta, offset, dims, pad, sample):
        if json.loads(dest.with_suffix('.json').read_bytes()) != meta:
            raise ValueError(f'{dest}: metadata or time samples changed')
        anchor, origin, step = self.records[dest.name]
        joint, idle, ref_x, ref_y = self.reference
        ratio = [dims[i] / (sample[i + 2] - sample[i]) for i in range(2)]
        translate = [offset[i] + (pad - origin[i] - sample[i]) * ratio[i] for i in range(2)]
        fixed = [anchor[i] * ratio[i] + translate[i] for i in range(2)]
        scale_error = max(abs(v / (step * (SIZE - 8) / joint) - 1) for v in ratio)
        if scale_error > .05:
            raise ValueError(f'{dest}: scale drift {scale_error}')
        residuals, silhouettes = [], []
        with Image.open(dest.with_suffix('.png')) as saved:
            if saved.size != sheet.size:
                raise ValueError(f'{dest}: grid mismatch')
            for i in range(len(meta['durations'])):
                x, y = i % COLS * SIZE, i // COLS * SIZE
                box = (x, y, x + SIZE, y + SIZE)
                pair = saved.crop(box), sheet.crop(box)
                silhouettes.append(math.dist(*(centroid(c.getchannel('A')) for c in pair)))
                if dest.parent.name == 'clawd' and dest.name == 'attention':
                    residuals.append(math.dist(*(centroid(body_mask(c)) for c in pair)))
                else:
                    residuals.append(silhouettes[-1])
        residual = max(residuals)
        errors = []
        for i, dp in enumerate(SIZES):
            side = round(dp * meta['canvasScale'])
            expected = [p * dp * joint / idle / SIZE for p in (ref_x, ref_y)]
            mapped = [p * side / SIZE for p in fixed]
            error = math.dist(mapped, expected) + residual * side / SIZE
            errors.append(error)
            self.maxima[i] = max(self.maxima[i], error)
        print(f'{dest.parent.name}/{dest.name} source=({anchor[0]:.4f},{anchor[1]:.4f}) '
              f'k={ratio[0]:.7f} translate=({translate[0]:.4f},{translate[1]:.4f}) '
              f'anchor=({fixed[0]:.4f},{fixed[1]:.4f}) residual_px={residual:.4f} '
              f'all_alpha_px={max(silhouettes):.4f} error_dp=' + ','.join(f'{e:.5f}' for e in errors), flush=True)
        if max(errors) > 2:
            raise ValueError(f'{dest}: anchor drift over 2 dp')


if __name__ == '__main__':
    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel='msedge', headless=True, args=['--disable-gpu'])
        for theme, windows in WINDOW.items():
            audit = Registration(theme)
            generate(browser, theme, windows, audit=audit)
            print(theme, 'max dp', audit.maxima)
        browser.close()
