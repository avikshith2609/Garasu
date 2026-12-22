"""Garasu: large scenes to train the shading model on (shade_net.py), with what the app's 8-bit model makes of them.

The 8-bit model sees 18 pixels each way, and a dark gradient can stretch over hundreds, so it can't tell faint shading
that was drawn from what a site's compression left. The shading model gets a page the 8-bit model is done with, shrunk
to cells of 4 x 4 pixels, and says how far each cell is from the drawing.

A scene is [EDGE] pixels of the page as downloaded, twice that upscaled and [CELLS] cells. The drawings are those of
tools/train/scenes.py, with wider glows, auras and slower gradients."""
import os
import sys

import cv2
import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "train"))

import scenes as S  # noqa: E402

EDGE = 320
CELLS = EDGE // 2
ONE = 64                                         # a level, as stored
SPARE = 16                                       # room to move a page off the grid of its compression

KINDS = {"dark": 0.18, "bright over dark": 0.20, "aura": 0.12, "fade to black": 0.14, "night": 0.10, "day": 0.16,
         "inked": 0.10}


def drawing(rng, frames, pages, size):
    if pages and (not frames or rng.random() < 0.7):
        image = pages[rng.integers(len(pages))]
        cut = int(size / rng.uniform(0.5, 0.9))
        if min(image.shape[:2]) > cut:
            y, x = rng.integers(0, image.shape[0] - cut + 1), rng.integers(0, image.shape[1] - cut + 1)
            part = image[y:y + cut, x:x + cut].astype(np.float32)
            return cv2.bilateralFilter(cv2.resize(part, (size, size), interpolation=cv2.INTER_AREA), 7, 7, 3)
        return drawing(rng, frames, pages, size) if rng.random() < 0.9 else S.night(rng, size)
    part = cv2.bilateralFilter(frames[rng.integers(len(frames))].astype(np.float32), 7, 7, 3)
    return np.clip(cv2.resize(part, (size, size), interpolation=cv2.INTER_CUBIC), 0, 255)


def slow(rng, size):
    """A night scene, often looked at closely: ramps that go on past the edges."""
    image = S.night(rng, size)
    if rng.random() < 0.5:
        cut = int(size / rng.uniform(1.3, 3.5))
        y, x = rng.integers(0, size - cut + 1, 2)
        image = cv2.resize(image[y:y + cut, x:x + cut], (size, size), interpolation=cv2.INTER_CUBIC)
        image = S.marks(rng, np.clip(image, 0, 255))
    return image


def aura(rng, size):
    """Light around a figure or an effect: wide glows of one or two colours into the dark, often smoky."""
    yy, xx = np.mgrid[0:size, 0:size].astype(np.float32)
    image = np.repeat(rng.uniform(0, 40, 3).astype(np.float32)[None, None], size, 0).repeat(size, 1)
    for _ in range(rng.integers(1, 4)):
        c = rng.uniform(-0.2, 1.2, 2) * size
        a, wide, long = rng.uniform(0, np.pi), rng.uniform(25, 170), rng.uniform(25, 260)
        u = (np.cos(a) * (xx - c[0]) + np.sin(a) * (yy - c[1])) / wide
        v = (-np.sin(a) * (xx - c[0]) + np.cos(a) * (yy - c[1])) / long
        r = np.sqrt(u * u + v * v)
        glow = [np.exp(-r * r / 2), np.exp(-r), 1 / (1 + r * r) ** 1.5][rng.integers(3)]
        if rng.random() < 0.5:
            smoke = cv2.GaussianBlur(rng.normal(0, 1, (size, size)).astype(np.float32), (0, 0), rng.uniform(8, 50))
            glow = glow * np.clip(1 + smoke / smoke.std() * rng.uniform(0.1, 0.5), 0, 2)
        colour = rng.uniform(0, 1, 3) * rng.choice([20, 45, 90, 200])
        image = image + glow[..., None] * colour.astype(np.float32)
    if rng.random() < 0.5:
        shape = np.zeros((size * 2, size * 2), np.float32)
        for _ in range(rng.integers(1, 3)):
            cv2.fillPoly(shape, [S.blob(rng, size * 2)], 1.0)
        shape = cv2.resize(shape, (size, size), interpolation=cv2.INTER_AREA)[..., None]
        image = image * (1 - shape) + shape * rng.uniform(0, 30, 3)
    return np.clip(image, 0, 255).astype(np.float32)


def scene(rng, kind, frames, pages, size=EDGE + SPARE):
    if kind == "dark":
        image = slow(rng, size)
    elif kind == "aura":
        image = aura(rng, size)
        if rng.random() < 0.5:
            image = S.bright(rng, image, drawing(rng, frames, pages, size))
    elif kind == "bright over dark":
        under = [slow, aura][int(rng.random() < 0.3)](rng, size) if rng.random() < 0.75 else S.fade(
            rng, drawing(rng, frames, pages, size))
        image = S.bright(rng, under, drawing(rng, frames, pages, size))
    elif kind == "fade to black":
        image = S.fade(rng, drawing(rng, frames, pages, size))
    elif kind == "night":
        image = S.dim(rng, drawing(rng, frames, pages, size))
    elif kind == "inked":
        image = S.inked(rng, size)
    else:                                        # (the comic only: at full brightness, the frames' own JPEG shows)
        image = drawing(rng, [], pages, size)
        if rng.random() < 0.2:
            image = S.crisp(rng, image)
    if rng.random() < 0.3:
        image = image[..., rng.permutation(3)]
    return np.ascontiguousarray(image, np.float32)


def page_of(rng, clean):
    """[clean] as a site serves it, and the same part of [clean]: mostly on the grid of the page's compression."""
    page = S.served(rng, clean)
    y, x = rng.integers(0, SPARE + 1, 2) if rng.random() < 0.25 else (0, 0)
    return page[y:y + EDGE, x:x + EDGE], clean[y:y + EDGE, x:x + EDGE]


def cells(image):
    """[2 EDGE] square RGB as the app sums it up: brightness (R + 2G + B) / 4 and colour (R - B) / 2, (2G - R - B) / 4
    of each cell, and how far apart its four 2 x 2 parts are in brightness."""
    a = np.asarray(image, np.float32)
    r, g, b = a[..., 0], a[..., 1], a[..., 2]
    planes = np.stack([(r + 2 * g + b) / 4, (r - b) / 2, (2 * g - r - b) / 4], -1)
    half = (planes[::2, ::2] + planes[1::2, ::2] + planes[::2, 1::2] + planes[1::2, 1::2]) / 4
    parts = np.stack([half[::2, ::2], half[1::2, ::2], half[::2, 1::2], half[1::2, 1::2]])
    light = parts[..., 0]
    return np.concatenate([parts.mean(0), (light.max(0) - light.min(0))[..., None]], -1)


def example(clean, upscaled):
    """What's kept of a scene: its cells upscaled, its cells as drawn, and per cell how smooth the drawing is there and
    whether it's flat enough to be scored (0 to 255)."""
    big = np.clip(cv2.resize(clean, None, fx=2, fy=2, interpolation=cv2.INTER_CUBIC), 0, 255)
    smooth = cv2.resize(S.smooth_share(clean), (CELLS, CELLS), interpolation=cv2.INTER_AREA)
    flat = cv2.resize(S.flat_part(big).astype(np.float32), (CELLS, CELLS), interpolation=cv2.INTER_AREA)
    values = np.concatenate([cells(upscaled), cells(big)[..., :3]], -1)
    return (np.round(values * ONE).astype(np.int16),
            np.round(np.stack([smooth, flat], -1) * 255).astype(np.uint8))
