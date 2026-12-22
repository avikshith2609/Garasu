"""Garasu: images to train the 8-bit model on faint shading, each a clean drawing (float RGB, 0 to 255, not rounded)
from which a page as a site would serve it (JPEG or WebP) is made afterwards.

Pages go wrong most in dark, nearly flat panels (deep purple, soft streaks, smoke, a picture fading to black), alone or
with something bright drawn over them. Those are made up here, and made from real drawings: frames of four anime films
(AnimeGAN's dataset) and pages of Pepper&Carrot by David Revoy (CC BY 4.0, https://www.peppercarrot.com), evened out,
darkened, tinted or faded in full precision, which leaves their own compression far below one level."""
import glob
import io
import os

import cv2
import numpy as np
from PIL import Image

FILMS = ["Hayao", "Paprika", "Shinkai", "SummerWar"]
HELD_EPISODES = ("ep08", "ep17")

# (scenes are made in several processes at once, forked: OpenCV's own threads would hang in them)
cv2.setNumThreads(1)


# ---- drawings -------------------------------------------------------------------------------------------------------

def frame_number(path):
    return int(os.path.basename(path).split(".")[0].split("_")[0])


def film_frames(root, held):
    """Frames for training, or ([held]) those from the last 12% of each film, never trained on."""
    out = []
    for film in FILMS:
        files = sorted(glob.glob(os.path.join(root, film, "style", "*.jpg")))
        numbers = [frame_number(f) for f in files]
        cut = np.quantile(numbers, 0.88)
        gap = (cut - min(numbers)) * 0.02
        out += [f for f, n in zip(files, numbers) if (n >= cut if held else n < cut - gap)]
    return out


def comic_pages(root, held):
    files = sorted(glob.glob(os.path.join(root, "*", "gfx_*E[0-9][0-9]P*.png")))
    return [f for f in files if any(e in f for e in HELD_EPISODES) == held and os.path.getsize(f) > 200_000]


def drawing(rng, frames, pages, size):
    """A crop of a real drawing, its own compression evened out."""
    if pages and rng.random() < 0.5:
        image = pages[rng.integers(len(pages))]
        cut = int(size / rng.uniform(0.5, 0.9))          # (shrunk, so its own blocks mostly average out)
        y, x = rng.integers(0, image.shape[0] - cut + 1), rng.integers(0, image.shape[1] - cut + 1)
        part = cv2.resize(image[y:y + cut, x:x + cut].astype(np.float32), (size, size), interpolation=cv2.INTER_AREA)
    else:
        image = frames[rng.integers(len(frames))]
        y, x = rng.integers(0, image.shape[0] - size + 1), rng.integers(0, image.shape[1] - size + 1)
        part = image[y:y + size, x:x + size].astype(np.float32)
    return cv2.bilateralFilter(part, 7, 7, 3)


# ---- dark scenes ----------------------------------------------------------------------------------------------------

def night(rng, size):
    """A dark, nearly flat panel: a base colour, a slow ramp, soft streaks, smoke, sometimes petals or a line."""
    yy, xx = np.mgrid[0:size, 0:size].astype(np.float32)
    k = size / 160
    if rng.random() < 0.25:                              # nearly black
        base = rng.uniform(0, 16, 3).astype(np.float32)
    else:
        base = np.array([rng.uniform(10, 60), rng.uniform(8, 50), rng.uniform(12, 80)], np.float32)
    img = np.repeat(base[None, None], size, 0).repeat(size, 1)
    a = rng.uniform(0, 2 * np.pi)
    img += ((np.cos(a) * xx + np.sin(a) * yy) / size)[..., None] * rng.uniform(-9, 9, 3)
    kind = rng.integers(3)
    if kind != 1:
        slant = rng.choice([0, 0, rng.uniform(-0.8, 0.8)])
        u = xx + slant * yy if rng.random() < 0.7 else yy + slant * xx
        for _ in range(rng.integers(2, 6)):
            c, w, s = rng.uniform(0, size), rng.uniform(6, 45) * k, rng.uniform(1.0, 9) * k
            band = 0.5 * (np.tanh((u - c + w / 2) / (2 * s)) - np.tanh((u - c - w / 2) / (2 * s)))
            img += band[..., None] * (rng.uniform(-7, 8, 3) if rng.random() < 0.5 else
                                      rng.uniform(-6, 8) * rng.uniform(0.6, 1.2, 3))
    if kind != 0:
        for _ in range(rng.integers(1, 4)):
            n = cv2.GaussianBlur(rng.normal(0, 1, (size, size)).astype(np.float32), (0, 0), rng.uniform(5, 30) * k)
            n = np.clip((n - n.mean()) / n.std() * rng.uniform(0.2, 0.6) + rng.uniform(-0.3, 0.4), 0, 1)
            img += n[..., None] * np.array([rng.uniform(-4, 28), rng.uniform(-6, 12), rng.uniform(-4, 32)], np.float32)
    img = np.clip(img, 0, 255)
    return marks(rng, img)


def marks(rng, img):
    """A few petals, sparks or thin lines, a little darker or lighter than what's under them."""
    size = img.shape[0]
    ink = np.zeros((size * 4, size * 4), np.float32)
    for _ in range(rng.integers(0, 4)):
        c = tuple(int(v) for v in rng.uniform(0, size * 4, 2))
        cv2.ellipse(ink, c, (int(rng.uniform(8, 30)), int(rng.uniform(5, 14))), rng.uniform(0, 180), 0, 360, 1.0, -1)
    for _ in range(rng.integers(0, 3)):
        p = np.cumsum(np.concatenate([rng.uniform(0, size * 4, (1, 2)), rng.normal(0, size / 3, (5, 2))]), 0)
        cv2.polylines(ink, [p.astype(np.int32).reshape(-1, 1, 2)], False, 1.0, int(rng.integers(3, 12)), cv2.LINE_AA)
    ink = cv2.resize(ink, (size, size), interpolation=cv2.INTER_AREA)[..., None]
    colour = img.mean((0, 1)) * rng.choice([0.0, 0.3, 1.6, 2.5])
    return np.clip(img * (1 - ink) + ink * colour, 0, 255).astype(np.float32)


def bright(rng, img, inside=None):
    """Something bright drawn over [img]: brush lettering with a pale outline, a big shape, petals and sparks, light
    streaks; often with a glow. [inside]: a drawing to fill it with."""
    size = img.shape[0]
    k = 4
    fill = np.zeros((size * k, size * k), np.float32)
    kind = rng.integers(4)
    if kind == 0:
        for _ in range(rng.integers(1, 4)):
            p = np.cumsum(np.concatenate([rng.uniform(0.1, 0.9, (1, 2)), rng.normal(0, 0.18, (4, 2))]), 0) * size * k
            t = np.linspace(0, 4, 48)
            q = np.stack([np.interp(t, range(5), p[:, i]) for i in (0, 1)], 1)
            w = np.interp(t / 4, [0, 0.3, 1], [rng.uniform(4, 12), rng.uniform(8, 26), 2]) * k / 2
            for (x, y), r in zip(q, w):
                cv2.circle(fill, (int(x), int(y)), int(r), 1.0, -1)
    elif kind == 1:
        a = rng.uniform(0, 2 * np.pi)
        c = size * k * (0.5 + rng.uniform(0.2, 0.6) * np.array([np.cos(a), np.sin(a)]))
        points = [c + rng.uniform(0.3, 0.65) * size * k * np.array([np.cos(b), np.sin(b)])
                  for b in np.linspace(0, 2 * np.pi, int(rng.integers(7, 16)))[:-1]]
        cv2.fillPoly(fill, [np.array(points, np.int32)], 1.0)
    elif kind == 2:
        for _ in range(rng.integers(3, 10)):
            c = tuple(int(v) for v in rng.uniform(0, size * k, 2))
            axes = (int(rng.uniform(8, 50)), int(rng.uniform(4, 22)))
            cv2.ellipse(fill, c, axes, rng.uniform(0, 180), 0, 360, 1.0, -1)
    else:
        a = rng.uniform(-0.8, 0.8)
        for _ in range(rng.integers(1, 6)):
            x = rng.uniform(0, size * k)
            cv2.line(fill, (int(x), 0), (int(x + a * size * k), size * k), 1.0, int(rng.uniform(2, 24)), cv2.LINE_AA)
    outline = rng.random() < 0.6
    line = cv2.dilate(fill, np.ones((3, 3), np.uint8), iterations=int(rng.integers(3, 9))) if outline else fill
    fill = cv2.resize(fill, (size, size), interpolation=cv2.INTER_AREA)[..., None]
    line = cv2.resize(line, (size, size), interpolation=cv2.INTER_AREA)[..., None]
    pale = np.array([rng.uniform(170, 255), rng.uniform(140, 255), rng.uniform(140, 255)], np.float32)
    if inside is None or rng.random() < 0.5:
        inside = [pale, img.mean((0, 1)) * rng.uniform(0.1, 0.6), rng.uniform(40, 255, 3)][rng.integers(3)]
    out = img
    if rng.random() < 0.6:
        glow = cv2.GaussianBlur(line, (0, 0), rng.uniform(1.5, 16))[..., None] * rng.uniform(0.15, 0.9)
        out = out + (pale * rng.uniform(0.5, 1.0, 3) - out) * glow
    out = out * (1 - line) + pale * line
    out = out * (1 - fill) + inside * fill
    return np.clip(out, 0, 255).astype(np.float32)


def fade(rng, img):
    """[img] dimmed and fading to black."""
    n = img.shape[0]
    yy, xx = np.mgrid[0:n, 0:n].astype(np.float32) / n
    a = rng.uniform(0, 2 * np.pi)
    t = np.cos(a) * (xx - .5) + np.sin(a) * (yy - .5)
    g = 1 / (1 + np.exp(-(t - rng.uniform(-.3, .3)) * rng.uniform(3, 14)))
    return (img * (g * rng.uniform(0.08, 0.8))[..., None]).astype(np.float32)


def dim(rng, img):
    """[img] at night: dimmed, often tinted one colour."""
    grey = img @ np.array([.299, .587, .114], np.float32)
    keep = rng.uniform(0.1, 1.0)
    tint = rng.uniform(0.4, 1.3, 3)
    out = (img * keep + grey[..., None] * (1 - keep)) * tint * rng.uniform(0.12, 0.45)
    return np.clip(out + rng.uniform(0, 14, 3), 0, 255).astype(np.float32)


def crisp(rng, img):
    """[img] as some sites sharpen or resize it: with halos, or with stepped edges."""
    if rng.random() < 0.6:
        soft = cv2.GaussianBlur(img, (0, 0), rng.uniform(0.6, 1.5))
        return np.clip(img + (img - soft) * rng.uniform(0.4, 1.8), 0, 255)
    size = img.shape[0]
    k = rng.uniform(1.15, 1.8)
    big = cv2.resize(img, None, fx=k, fy=k, interpolation=cv2.INTER_CUBIC)
    how = [cv2.INTER_NEAREST, cv2.INTER_LINEAR][rng.integers(2)]
    return np.clip(cv2.resize(big, (size, size), interpolation=how), 0, 255)


def blob(rng, n):
    """A rounded random outline over an [n] px square."""
    c = rng.uniform(-0.1, 1.1, 2) * n
    angles = np.sort(rng.uniform(0, 2 * np.pi, int(rng.integers(5, 12))))
    radius = rng.uniform(0.15, 0.55) * n
    p = np.stack([c + radius * rng.uniform(0.6, 1.2) * np.array([np.cos(a), np.sin(a)]) for a in angles])
    closed = np.concatenate([p, p[:1]])
    t = np.linspace(0, len(p), 80, endpoint=False)
    q = np.stack([np.interp(t, range(len(closed)), closed[:, i]) for i in (0, 1)], 1)
    q = np.concatenate([q[-4:], q, q[:4]])
    q = np.stack([np.convolve(q[:, i], np.ones(9) / 9, "valid") for i in (0, 1)], 1)
    return q.astype(np.int32)


def inked(rng, size):
    """Drawn like a manhwa panel: flat colours with a harder shade, ink lines that swell and thin, strands of hair,
    lettering, a speech bubble, dots; smooth-edged, or stepped as after a careless resize."""
    k = 4
    n = size * k
    img = np.full((n, n, 3), rng.uniform(40, 255, 3), np.float32)
    ink = rng.uniform(0, 40, 3)
    for _ in range(rng.integers(2, 6)):
        shape = blob(rng, n)
        colour = rng.uniform(0, 255, 3) if rng.random() < 0.7 else np.full(3, rng.uniform(0, 255))
        cv2.fillPoly(img, [shape], colour.tolist())
        if rng.random() < 0.6:
            shade, other = np.zeros((n, n), np.uint8), np.zeros((n, n), np.uint8)
            cv2.fillPoly(shade, [shape], 1)
            cv2.fillPoly(other, [blob(rng, n)], 1)
            img[(shade & other) > 0] = colour * rng.uniform(0.5, 0.85)
        cv2.polylines(img, [shape.reshape(-1, 1, 2)], True, ink.tolist(), int(rng.uniform(0.7, 4) * k))
    if rng.random() < 0.5:
        yy, xx = np.mgrid[0:n, 0:n].astype(np.float32) / n
        a = rng.uniform(0, 2 * np.pi)
        img *= (1 + rng.uniform(-0.35, 0.1) * (np.cos(a) * xx + np.sin(a) * yy))[..., None]
    for _ in range(rng.integers(2, 14)):                 # strokes that swell and thin (folds, hair)
        p = np.cumsum(np.concatenate([rng.uniform(0, n, (1, 2)), rng.normal(0, n / 6, (3, 2))]), 0)
        t = np.linspace(0, 1, 60)[:, None]
        q = (1 - t) ** 3 * p[0] + 3 * (1 - t) ** 2 * t * p[1] + 3 * (1 - t) * t ** 2 * p[2] + t ** 3 * p[3]
        most = rng.uniform(0.5, 3.0) * k
        colour = (ink if rng.random() < 0.8 else rng.uniform(150, 255, 3)).tolist()
        for (x0, y0), (x1, y1), s in zip(q[:-1], q[1:], np.sin(np.pi * t[:-1, 0])):
            cv2.line(img, (int(x0), int(y0)), (int(x1), int(y1)), colour, max(1, int(most * s)))
    if rng.random() < 0.35:
        c = tuple(int(v) for v in rng.uniform(0.2, 0.8, 2) * n)
        axes = (int(rng.uniform(0.2, 0.5) * n), int(rng.uniform(0.15, 0.35) * n))
        cv2.ellipse(img, c, axes, 0, 0, 360, [255.0] * 3, -1)
        cv2.ellipse(img, c, axes, 0, 0, 360, ink.tolist(), int(rng.uniform(0.8, 3) * k))
        words = np.zeros((n, n), np.uint8)               # (OpenCV 5 only writes on bytes)
        for row in range(rng.integers(1, 4)):
            text = "".join(chr(rng.integers(65, 91)) for _ in range(rng.integers(3, 9)))
            at = (int(c[0] - axes[0] * 0.7), int(c[1] + (row - 0.5) * 14 * k))
            cv2.putText(words, text, at, cv2.FONT_HERSHEY_DUPLEX, 0.45 * k, 1, int(1.4 * k))
        img[words > 0] = 0
    if rng.random() < 0.2:
        yy, xx = np.mgrid[0:n, 0:n].astype(np.float32)
        step = rng.uniform(3, 7) * k
        dots = np.sin(xx * 2 * np.pi / step) * np.sin(yy * 2 * np.pi / step) > rng.uniform(0, 0.6)
        part = np.zeros((n, n), np.uint8)
        cv2.fillPoly(part, [blob(rng, n)], 1)
        img[dots & (part > 0)] *= rng.uniform(0.5, 0.9)
    # (drawn at four times the size: shrinking it smooths the edges, or, by its nearest pixels, leaves them stepped)
    how = [cv2.INTER_AREA, cv2.INTER_AREA, cv2.INTER_LINEAR, cv2.INTER_NEAREST][rng.integers(4)]
    out = cv2.resize(np.clip(img, 0, 255), (size, size), interpolation=how)
    if rng.random() < 0.3:
        out = out * rng.uniform(0.2, 0.7)                # (at night)
    return np.clip(out, 0, 255).astype(np.float32)


KINDS = {"dark": 0.13, "bright over dark": 0.20, "fade to black": 0.10, "night": 0.10, "day": 0.17, "inked": 0.20,
         "made up": 0.10}


def scene(rng, kind, frames, pages, made, size=128):
    if kind == "dark":
        return night(rng, size)
    if kind == "bright over dark":
        under = night(rng, size) if rng.random() < 0.75 else fade(rng, drawing(rng, frames, pages, size))
        return bright(rng, under, drawing(rng, frames, pages, size))
    if kind == "fade to black":
        return fade(rng, drawing(rng, frames, pages, size))
    if kind == "night":
        return dim(rng, drawing(rng, frames, pages, size))
    if kind in ("day", "inked"):
        image = inked(rng, size) if kind == "inked" else drawing(rng, frames, pages, size)
        return crisp(rng, image) if rng.random() < 0.3 else image
    image = made[rng.integers(len(made))] * 255
    y, x = rng.integers(0, image.shape[0] - size + 1, 2)
    return image[y:y + size, x:x + size].astype(np.float32)


# ---- as a site serves it --------------------------------------------------------------------------------------------

def rounded(image):
    return np.clip(image + 0.5, 0, 255).astype(np.uint8)


def encoded(image, kind, **options):
    buffer = io.BytesIO()
    Image.fromarray(image).save(buffer, kind, **options)
    buffer.seek(0)
    return np.asarray(Image.open(buffer).convert("RGB"))


def served(rng, clean):
    """[clean] as downloaded: rounded, and mostly JPEG or WebP, sometimes twice."""
    page = rounded(clean)
    if rng.random() < 0.08:
        return page
    for _ in range(2 if rng.random() < 0.15 else 1):
        if rng.random() < 0.5:
            page = encoded(page, "WEBP", quality=int(rng.integers(65, 96)), method=int(rng.integers(0, 5)))
        else:
            page = encoded(page, "JPEG", quality=int(rng.integers(65, 97)), subsampling=int(rng.choice([2, 2, 2, 0])))
    return page


# ---- the target -----------------------------------------------------------------------------------------------------

def smooth_share(clean):
    """1 where the clean drawing is smooth around a pixel (5 x 5 within a few levels), 0 on lines and detail."""
    k = np.ones((5, 5), np.uint8)
    spread = (cv2.dilate(clean, k) - cv2.erode(clean, k)).max(-1)
    return cv2.GaussianBlur(np.clip((14 - spread) / 8, 0, 1).astype(np.float32), (0, 0), 1.0)


def target(clean, full):
    """What the upscaled page should be: the clean drawing itself, enlarged, where it's smooth (full precision shifts
    dark colours by about a level, and unevenly), and [full], what full precision makes of it, on lines and detail."""
    big = np.clip(cv2.resize(clean, None, fx=2, fy=2, interpolation=cv2.INTER_CUBIC), 0, 255)
    w = cv2.resize(smooth_share(clean), None, fx=2, fy=2, interpolation=cv2.INTER_LINEAR)[..., None]
    return w * big + (1 - w) * full


# ---- scoring --------------------------------------------------------------------------------------------------------

def flat_part(truth):
    g = truth.mean(-1)
    mean = cv2.blur(g, (15, 15))
    spread = np.sqrt(np.maximum(cv2.blur(g * g, (15, 15)) - mean * mean, 0))
    return cv2.erode((spread < 2.0).astype(np.uint8), np.ones((5, 5), np.uint8)) > 0


def beside_bright(truth, flat, reach=28):
    b = (truth.max(-1) > 130).astype(np.uint8)
    disc = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (2 * reach + 1,) * 2)
    return flat & (cv2.dilate(b, disc) > 0)


def blotches(out, truth, mask):
    """What's seen of the difference in flat parts, in levels: patterns 3 to 24 px across (RMS over the channels)."""
    d = np.asarray(out, np.float32) - truth
    d = cv2.GaussianBlur(d, (0, 0), 3) - cv2.GaussianBlur(d, (0, 0), 24)
    return float(np.sqrt((d[mask] ** 2).mean()))


def app_smoothing(image, r=2, levels=5):
    """The app's smoothing (npu_runner.cpp smoothInto): each value the mean of those within [levels] of it nearby."""
    a = image.astype(np.int32)
    pad = np.pad(a, ((r, r), (r, r), (0, 0)), mode="reflect")
    total, count = np.zeros_like(a), np.zeros_like(a)
    h, w = a.shape[:2]
    for dy in range(-r, r + 1):
        for dx in range(-r, r + 1):
            b = pad[r + dy:r + dy + h, r + dx:r + dx + w]
            close = np.abs(a - b) <= levels
            total += np.where(close, b, 0)
            count += close
    return np.floor(total / count + 0.5).astype(np.uint8)
