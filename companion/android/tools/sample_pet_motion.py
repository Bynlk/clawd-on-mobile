"""Offline Android pet atlas builder. See README.md for sampling and verification."""
import argparse
import base64
import io
import json
import math
import subprocess
from pathlib import Path

from PIL import Image
from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[3]
OUT = ROOT / 'companion/android/app/src/main/assets/pet-motion'
REV = 'bb0f7767121baea962322d232a3181195fe49d43'
STATES = 'idle thinking working juggling sweeping carrying notification error attention'.split()
# Primary timeline windows in ms. APNG uses its own frame timestamps.
WINDOW = {
    'clawd': [4000, 12000, 4200, 1600, 10000, 2400, 6000, 3000, 3000],
    'calico': [5000] + [None] * 8,
    'cloudling': [5000, 6000, 4450, 5200, 4550, 4500, 2600, 4000, 3660],
}
SIZE, COLS, LIMIT = 192, 6, 48
CLOCK = """
(() => {
    let seed = 17, id = 0, now = 1000;
    const queue = new Map();
    Math.random = () => ((seed = Math.imul(1664525, seed) + 1013904223 >>> 0) / 4294967296);
    performance.now = () => now;
    window.requestAnimationFrame = fn => { queue.set(++id, fn); return id; };
    window.cancelAnimationFrame = key => queue.delete(key);
    let last = -1;
    window.advancePet = ms => {
        // Integrate scripted animations at <= 1/60 s steps, even for sparse captures.
        do {
            last = last < 0 ? 0 : Math.min(last + 1000/60, ms);
            now = 1000 + last;
            const callbacks = Array.from(queue.values());
            queue.clear();
            callbacks.forEach(fn => fn(now));
        } while (last < ms);
        for (const anim of document.getAnimations()) {
            anim.pause();
            anim.currentTime = ms;
        }
    };
})();
"""


def source(path):
    return subprocess.check_output(['git', 'show', REV + ':' + path], cwd=ROOT)


def svg_frames(browser, data, period):
    page = browser.new_page(viewport={'width': 576, 'height': 576})
    errors = []
    page.on('pageerror', lambda e: errors.append(str(e)))
    try:
        page.route('**/*', lambda route: route.abort())
        page.add_init_script(CLOCK)
        page.goto('data:image/svg+xml;base64,' + base64.b64encode(data).decode())
        page.evaluate("""async () => {
            const root = document.documentElement;
            root.style.width = root.style.height = '100%';
            root.setAttribute('preserveAspectRatio', 'xMidYMid meet');
            const animations = document.getAnimations();
            for (const animation of animations) {
                animation.pause();
                animation.currentTime = 0;
            }
            await Promise.all(animations.map(animation => animation.ready));
        }""")
        cdp = page.context.new_cdp_session(page)
        cdp.send('Emulation.setDefaultBackgroundColorOverride',
                 {'color': dict(r=0, g=0, b=0, a=0)})
        count = min(LIMIT, round(period * 12 / 1000))
        stamps = [round(i * period / count) for i in range(count + 1)]
        frames = []
        for start, end in zip(stamps, stamps[1:]):
            page.evaluate('ms => window.advancePet(ms)', start)
            if errors:
                raise RuntimeError(errors)
            shot = cdp.send('Page.captureScreenshot', {'format': 'png', 'optimizeForSpeed': True})
            frame = Image.open(io.BytesIO(base64.b64decode(shot['data']))).convert('RGBA')
            frames.append((frame, end - start))
        return frames
    finally:
        page.close()


def apng_frames(data):
    with Image.open(io.BytesIO(data)) as im:
        frames = []
        elapsed = 0
        for i in range(int(im.info.get('default_image', False)), im.n_frames):
            im.seek(i)  # Pillow composites APNG blend/dispose operations.
            start = elapsed
            elapsed += im.info['duration']
            frames.append((im.convert('RGBA'), round(elapsed) - round(start)))
    count = min(len(frames), LIMIT, round(elapsed * 12 / 1000))
    cuts = [round(i * len(frames) / count) for i in range(count + 1)]
    return [(frames[a][0], sum(ms for _, ms in frames[a:b])) for a, b in zip(cuts, cuts[1:])]


def union(boxes):
    x, y, r, b = zip(*boxes)
    return min(x), min(y), max(r), max(b)


def span(box):
    return max(box[2] - box[0], box[3] - box[1])


def project(box, scale, dx, dy):
    return tuple(p * scale + shift for p, shift in zip(box, (dx, dy, dx, dy)))


def placement(theme, name, frames):
    """Map source pixels to desktop CSS pixels relative to centerX and baselineY."""
    layout = theme['layout']
    view = theme.get('fileViewBoxes', {}).get(name, theme['viewBox'])
    obj = theme['objectScale']
    factor = obj.get('fileScales', {}).get(name, 1)
    shift = obj.get('fileOffsets', {}).get(name, {})
    unit = 576 * layout['visibleHeightRatio'] / layout['contentBox']['height'] * factor
    width, height = frames[0][0].size
    # Desktop IMG aligns the intrinsic image bottom to the viewBox bottom.
    # Our 576 square Calico SVG capture contains vertical letterboxing (4:3).
    if name == 'calico-idle-follow.svg':
        bottom = (height + width * 1152 / 1536) / 2
    elif name.endswith('.apng'):
        bottom = height
    else:
        bottom = (height + width * view['height'] / view['width']) / 2
    scale = unit * view['width'] / width
    dx = (view['x'] - layout['centerX']) * unit + shift.get('x', 0)
    dy = (view['y'] + view['height'] - layout['baselineY']) * unit - shift.get('y', 0) - bottom * scale
    bounds = [im.getbbox() for im, _ in frames]
    if not all(bounds):
        raise ValueError(f'Blank frame in {name}')
    box = union(bounds)
    # Keep the crop origin. Cropping here only reduces intermediate memory.
    cropped = [(im.crop(box), ms) for im, ms in frames]
    return cropped, project(box, scale, dx, dy)


def raster_mapping(source_size, bounds, common):
    # Preserve subpixel alignment. Round only the enclosing destination rectangle.
    scale = (SIZE - 8) / span(common)
    dx = (SIZE - (common[0] + common[2]) * scale) / 2
    dy = (SIZE - (common[1] + common[3]) * scale) / 2
    l, t, r, b = project(bounds, scale, dx, dy)
    x, y = math.floor(l + 1e-8), math.floor(t + 1e-8)
    right, bottom = math.ceil(r - 1e-8), math.ceil(b - 1e-8)
    if min(x, y, SIZE - right, SIZE - bottom) < 4:
        raise ValueError(f'Insufficient margin for {bounds}')
    w, h = source_size
    ratio = w / (r - l)
    if abs(h / (b - t) - ratio) > 1e-6:
        raise ValueError('Nonuniform scaling')
    dims = right - x, bottom - y
    pad = math.ceil(ratio) + 1
    sample = project((x - l, y - t, right - l, bottom - t), ratio, pad, pad)
    return (x, y), dims, pad, sample, (dx, dy)


def atlas(frames, dest, bounds, common, canvas_scale, verify=None):
    (x, y), dims, pad, sample, (dx, dy) = raster_mapping(frames[0][0].size, bounds, common)
    w, h = frames[0][0].size
    right, bottom = x + dims[0], y + dims[1]
    cells, durations = [], []
    for frame, ms in frames:
        cell = Image.new('RGBA', (SIZE, SIZE))
        src = Image.new('RGBA', (w + 2 * pad, h + 2 * pad))
        src.paste(frame, (pad, pad))
        cell.paste(src.resize(dims, Image.Resampling.LANCZOS, box=sample), (x, y))
        if cells and cells[-1].tobytes() == cell.tobytes():
            durations[-1] += ms
        else:
            cells.append(cell)
            durations.append(ms)
    if len(cells) < 2 or min(durations) <= 0 or any(c.getpixel((0, 0))[3] for c in cells):
        raise ValueError(f'Invalid animation: {dest}')
    sheet = Image.new('RGBA', (SIZE * COLS, SIZE * math.ceil(len(cells) / COLS)))
    for i, cell in enumerate(cells):
        sheet.paste(cell, (i % COLS * SIZE, i // COLS * SIZE))
    meta = dict(size=SIZE, columns=COLS, canvasScale=canvas_scale, durations=durations)
    if verify is not None:
        verify(dest, sheet, meta, (x, y), dims, pad, sample)
        return
    dest.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(dest.with_suffix('.png'), compress_level=9)
    dest.with_suffix('.json').write_text(json.dumps(meta) + '\n', encoding='utf8')
    print(f'{dest.parent.name}/{dest.name}: {len(cells)} frames {sum(durations)}ms bounds={(x, y, right, bottom)} anchor={dx:.3f},{dy:.3f}', flush=True)


def generate(browser, theme, windows, only_state=None, audit=None):
    config = json.loads(source(f'themes/{theme}/theme.json'))
    mapping = config['states']
    poses = {}
    prefix = 'assets/svg/' if theme == 'clawd' else f'themes/{theme}/assets/'
    for state, period in zip(STATES, windows):
        name = mapping[state][0]
        data = source(prefix + name)
        frames = apng_frames(data) if name.endswith('.apng') else svg_frames(browser, data, period)
        if audit:
            audit.record(config, state, name, frames)
        else:
            print(name, flush=True)
        poses[state] = placement(config, name, frames)
        del frames
    common = union(bounds for _, bounds in poses.values())
    canvas_scale = round(span(common) / span(poses['idle'][1]), 7)
    if not 1 <= canvas_scale <= 4:
        raise ValueError(f'Unsupported multiplier: {canvas_scale}')
    print(f'{theme}: canvasScale={canvas_scale} joint={common}', flush=True)
    for state, (frames, bounds) in poses.items():
        if only_state is None or only_state == state:
            atlas(frames, OUT / theme / state, bounds, common, canvas_scale,
                  verify=audit.verify if audit else None)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--theme', choices=WINDOW)
    parser.add_argument('--state', choices=STATES)
    parser.add_argument('--channel', default='msedge')
    args = parser.parse_args()
    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel=args.channel, headless=True, args=['--disable-gpu'])
        for theme, windows in WINDOW.items():
            if args.theme and theme != args.theme:
                continue
            generate(browser, theme, windows, args.state)
        browser.close()


if __name__ == '__main__':
    main()
