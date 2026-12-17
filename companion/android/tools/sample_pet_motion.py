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


def atlas(frames, dest):
    bounds = [im.getbbox() for im, _ in frames]
    if not all(bounds):
        raise ValueError(f'Blank frame in {dest}')
    x, y, r, b = zip(*bounds)
    box = min(x), min(y), max(r), max(b)
    w, h = box[2] - box[0], box[3] - box[1]
    scale = (SIZE - 8) / max(w, h)
    dims = round(w * scale), round(h * scale)
    offset = [(SIZE - n) // 2 for n in dims]
    cells, durations = [], []
    for frame, ms in frames:
        cell = Image.new('RGBA', (SIZE, SIZE))
        cell.paste(frame.crop(box).resize(dims, Image.Resampling.LANCZOS), offset)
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
    dest.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(dest.with_suffix('.png'), compress_level=9)
    meta = dict(size=SIZE, columns=COLS, durations=durations)
    dest.with_suffix('.json').write_text(json.dumps(meta) + '\n', encoding='utf8')
    print(f'{dest.parent.name}/{dest.name}: {len(cells)} frames {sum(durations)}ms crop={box}', flush=True)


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
            mapping = json.loads(source(f'themes/{theme}/theme.json'))['states']
            prefix = 'assets/svg/' if theme == 'clawd' else f'themes/{theme}/assets/'
            for state, period in zip(STATES, windows):
                if args.state and state != args.state:
                    continue
                name = mapping[state][0]
                data = source(prefix + name)
                print(name, flush=True)
                frames = apng_frames(data) if name.endswith('.apng') else svg_frames(browser, data, period)
                atlas(frames, OUT / theme / state)
        browser.close()


if __name__ == '__main__':
    main()
