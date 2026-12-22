"""Garasu: fine-tunes the 8-bit Real-ESRGAN further, on anime film frames as well as the tiles qat.py uses.

qat.py trains on a few hundred made-up tiles (line art, soft shading, dark scenes). Here most tiles come from about
5,500 frames of four anime films (AnimeGAN's dataset: Hayao, Paprika, Shinkai, Summer Wars), the closest public
images to manhwa, cropped, flipped, sometimes darkened and JPEG-compressed again. The frames from the end of each film
are held out and never trained on: the model is scored on them (and on dark scenes) every few hundred steps, against
the full-precision model, after the app's smoothing.

    python tools/train/train_anime.py --frames <AnimeGAN dataset folder> --ncnn-model <...x2> --variant a --out <dir>

Starts from the 8-bit model the app ships (tools/npu/int8_weights.npz) and writes <dir>/<variant>/: metrics.jsonl,
final.npz, and best.npz (the checkpoint with the least blotches on the held-out frames for its sharpness). To ship
one, it replaces tools/npu/int8_weights.npz.
"""
import argparse
import copy
import glob
import io
import json
import os
import sys
import time
from pathlib import Path

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "npu"))

import export_models as m  # noqa: E402
import qat  # noqa: E402
import weights  # noqa: E402

# lr falls from lr to lr_end along a cosine; ema: the running average's decay (what's kept); anime: share of tiles
# from the frames; darken: share of those darkened (dark coats, night scenes); jpeg: share compressed again
VARIANTS = {
    "a": dict(steps=6000, lr=1e-5, lr_end=1e-5, batch=8, patch=48, ema=0.95, anime=0.65, darken=0.0, jpeg=0.3),
    "b": dict(steps=6000, lr=3e-5, lr_end=3e-6, batch=8, patch=48, ema=0.98, anime=0.65, darken=0.15, jpeg=0.3),
    "c": dict(steps=3000, lr=2e-5, lr_end=2e-6, batch=16, patch=48, ema=0.98, anime=0.65, darken=0.15, jpeg=0.3),
    "d": dict(steps=3500, lr=2e-5, lr_end=2e-6, batch=8, patch=64, ema=0.98, anime=0.8, darken=0.15, jpeg=0.3),
}
SMOOTH_WEIGHT = 3.0
LOWPASS_WEIGHT = 4.0
BOX = 7
FILMS = ["Hayao", "Paprika", "Shinkai", "SummerWar"]


# ---- frames ---------------------------------------------------------------------------------------------------------

def frame_number(path):
    return int(os.path.basename(path).split(".")[0].split("_")[0])


def split(root, film, held=0.12):
    """A film's frames: those for training, and those held out (the last 12% of the film, after a small gap)."""
    files = sorted(glob.glob(os.path.join(root, film, "style", "*.jpg")))
    numbers = [frame_number(f) for f in files]
    cut = np.quantile(numbers, 1 - held)
    gap = (cut - min(numbers)) * 0.02
    return [f for f in files if frame_number(f) < cut - gap], [f for f in files if frame_number(f) >= cut]


def load(path):
    from PIL import Image

    return np.asarray(Image.open(path).convert("RGB"))


def jpeg(image, quality):
    from PIL import Image

    buffer = io.BytesIO()
    Image.fromarray(np.clip(image * 255 + 0.5, 0, 255).astype(np.uint8)).save(buffer, "JPEG", quality=int(quality))
    return np.asarray(Image.open(io.BytesIO(buffer.getvalue())).convert("RGB")).astype(np.float32) / 255


# ---- scoring (as the app: smoothed 8-bit results) ------------------------------------------------------------------

def to_image(sub):
    return m.depth_to_space_numpy(sub, 2)


def run(P, image, ranges=None, quant=False):
    out = qat.forward(P, image[None].astype(np.float32), ranges, quant=quant)[0][0]
    return np.clip(to_image(out), 0, 1)


def u8(x):
    return (np.clip(x, 0, 1) * 255 + 0.5).astype(np.uint8)


def smoothing(image, r=2, levels=5):
    """The app's smoothing (npu_runner.cpp smoothInto): each value the mean of those within [levels] of it nearby."""
    a = image.astype(np.int32)
    pad = np.pad(a, ((r, r), (r, r), (0, 0)), mode="reflect")
    total = np.zeros_like(a)
    count = np.zeros_like(a)
    h, w = a.shape[:2]
    for dy in range(-r, r + 1):
        for dx in range(-r, r + 1):
            b = pad[r + dy:r + dy + h, r + dx:r + dx + w]
            close = np.abs(a - b) <= levels
            total += np.where(close, b, 0)
            count += close
    return np.floor(total / count + 0.5).astype(np.uint8)


def flat_mask(reference):
    import cv2

    g = reference.astype(np.float32).mean(-1)
    mean = cv2.blur(g, (7, 7))
    spread = np.sqrt(np.maximum(cv2.blur(g * g, (7, 7)) - mean * mean, 0))
    return spread < 1.0


def measure(out, reference):
    """PSNR (dB), the difference where it's flat (levels), and blotches (that, averaged over 15 x 15 pixels)."""
    import cv2

    d = out.astype(np.float32) - reference.astype(np.float32)
    mse = np.mean((d / 255) ** 2)
    psnr = 10 * np.log10(1 / max(mse, 1e-12))
    mask = flat_mask(reference)
    if not mask.any():
        return psnr, np.nan, np.nan
    low = cv2.blur(d, (15, 15))
    return psnr, float(np.sqrt((d[mask] ** 2).mean())), float(np.sqrt((low[mask] ** 2).mean()))


def test_set(root, per_film=12, size=128):
    """Held-out frames (a crop from the middle of each) and dark scenes, each with its group."""
    tests = []
    for film in FILMS:
        held = split(root, film)[1]
        for i in np.linspace(0, len(held) - 1, per_film).astype(int):
            image = load(held[i])
            y, x = (image.shape[0] - size) // 2, (image.shape[1] - size) // 2
            crop = image[y:y + size, x:x + size]
            tests.append(("anime-dark" if crop.mean() < 0.3 * 255 else "anime", crop))
    rng = np.random.default_rng(99)
    for _ in range(8):
        base = tuple(rng.uniform(20, 100, 3))
        scene = qat.dark_scene(rng, 160, base, rng.uniform(3, 9))
        tests.append(("dark", u8(jpeg(scene, rng.integers(75, 92)))))
    return tests


def score(P, tests, references, ranges):
    groups = {}
    for (group, image), reference in zip(tests, references):
        out = smoothing(u8(run(P, image / 255.0, ranges, quant=True)))
        for g in (group, "anime-all" if group.startswith("anime") else None, "all"):
            if g:
                groups.setdefault(g, []).append(measure(out, reference))
    return {g: [float(np.nanmean([r[i] for r in rows])) for i in range(3)] for g, rows in groups.items()}


# ---- training -------------------------------------------------------------------------------------------------------

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--frames", required=True)
    parser.add_argument("--ncnn-model", required=True)
    parser.add_argument("--variant", required=True, choices=sorted(VARIANTS))
    parser.add_argument("--out", required=True)
    parser.add_argument("--minutes", type=float, default=270)
    parser.add_argument("--eval-every", type=int, default=500)
    parser.add_argument("--steps", type=int, help="instead of the variant's (to try it out)")
    parser.add_argument("--start", default=os.path.join(HERE, "..", "npu", "int8_weights.npz"),
                        help="the weights to start from (the app's 8-bit model)")
    args = parser.parse_args()
    config = dict(VARIANTS[args.variant])
    if args.steps:
        config["steps"] = args.steps
    out = os.path.join(args.out, args.variant)
    os.makedirs(out, exist_ok=True)
    started = time.time()

    # (measuring the ranges on anime frames too gave fewer blotches with r141's model, but more with models trained
    # on these ranges)
    calibration = list(m.calibration_images(128, 12))
    base = m.read_ncnn(Path(args.ncnn_model + ".param"), Path(args.ncnn_model + ".bin"))
    equalized = m.equalize(base, calibration)
    teacher = qat.params_from(equalized)
    layers, tail, _ = weights.load(args.start)
    student = qat.params_from(layers)
    student["tw"], student["tb"], student["img"] = tail[0], tail[1], tail[2]

    # Tiles: frames of the four films (all but the held-out ones), and qat.refine's made-up tiles
    frames = [load(f) for film in FILMS for f in split(args.frames, film)[0]]
    rng = np.random.default_rng({"a": 11, "b": 12, "c": 13, "d": 14}[args.variant])
    made = list(m.calibration_images(160, 48)) + [m.test_image(500 + i, 160) for i in range(16)]
    made += [qat.organic(rng, 160) for _ in range(32)]
    made += [np.clip(qat.organic(rng, 160) * rng.uniform(0.12, 0.45) + rng.uniform(0, 0.08), 0, 1).astype(np.float32)
             for _ in range(24)]
    made += [qat.dark_scene(rng, 160, tuple(b), rng.uniform(3, 10)) for b in rng.uniform(15, 110, (24, 3))]
    made += [jpeg(image, rng.integers(60, 95)) for image in made]
    print(f"{len(frames)} frames, {len(made)} made-up tiles ({time.time() - started:.0f} s)", flush=True)

    tests = test_set(args.frames)
    references = [u8(run(teacher, image / 255.0)) for _, image in tests]
    print(f"{len(tests)} tests ({time.time() - started:.0f} s)", flush=True)

    patch = config["patch"]

    def tile():
        if rng.random() < config["anime"]:
            image = frames[rng.integers(len(frames))]
            y, x = rng.integers(0, image.shape[0] - patch), rng.integers(0, image.shape[1] - patch)
            t = image[y:y + patch, x:x + patch].astype(np.float32) / 255
            if rng.random() < 0.5:
                t = t[:, ::-1]
            if rng.random() < config["darken"]:
                t = t * rng.uniform(0.2, 0.6)
            if rng.random() < config["jpeg"]:
                t = jpeg(t, rng.integers(60, 95))
            return np.ascontiguousarray(t, np.float32)
        image = made[rng.integers(len(made))]
        y, x = rng.integers(0, image.shape[0] - patch, 2)
        return np.ascontiguousarray(image[y:y + patch, x:x + patch], np.float32)

    average = copy.deepcopy(student)
    ranges = qat.ranges_of(student, calibration)
    state = {}
    beta1, beta2, eps = 0.9, 0.999, 1e-8
    decay = config["ema"]
    metrics = open(os.path.join(out, "metrics.jsonl"), "w")

    def evaluate(step):
        result = score(average, tests, references, qat.ranges_of(average, calibration))
        line = {"step": step, "minutes": round((time.time() - started) / 60, 1), **result}
        metrics.write(json.dumps(line) + "\n")
        metrics.flush()
        print(json.dumps(line), flush=True)
        return result

    def save(name):
        trained = [list(layer) for layer in layers]
        body = iter(average["body"])
        last = max(i for i, layer in enumerate(layers) if layer[0] == "conv")
        for index in range(last):
            layer = next(body)
            if layer[0] == "conv":
                trained[index][1] = layer[1].transpose(3, 2, 0, 1).copy()
                trained[index][2] = layer[2].copy()
        weights.save(os.path.join(out, name), [tuple(layer) for layer in trained],
                     (average["tw"], average["tb"], average["img"]))

    def goodness(result):
        # Sharpness on held-out frames, less the blotches (anime, dark anime, dark scenes; ~1 dB per 0.1 level)
        return result["anime-all"][0] - 10 * (result["anime-all"][2] + result["anime-dark"][2] + result["dark"][2]) / 3

    best = goodness(evaluate(0))
    save("best.npz")
    best_step = 0
    step = 0
    for step in range(1, config["steps"] + 1):
        lr = config["lr_end"] + 0.5 * (config["lr"] - config["lr_end"]) * (1 + np.cos(np.pi * step / config["steps"]))
        inputs = np.stack([tile() for _ in range(config["batch"])])
        target = qat.forward(teacher, inputs)[0]
        output, cache = qat.forward(student, inputs, ranges, quant=True, keep=True)
        difference = output - target
        flat = qat.smoothness(target)
        gradient = (1.0 + SMOOTH_WEIGHT * flat) * np.sign(difference) / difference.size
        b, h, w, _ = difference.shape
        colours = difference.reshape(b, h, w, 4, 3).mean(3)
        low = qat._box(np.sign(qat._box(colours, BOX)) * flat, BOX) / colours.size
        gradient = gradient + LOWPASS_WEIGHT * np.repeat(low[..., None, :], 4, 3).reshape(b, h, w, 12) / 4
        grads, tail_weight, tail_bias = qat.backward(student, cache, gradient.astype(np.float32))

        def adam(key, value, grad):
            first, second = state.get(key, (np.zeros_like(value), np.zeros_like(value)))
            first = beta1 * first + (1 - beta1) * grad
            second = beta2 * second + (1 - beta2) * grad * grad
            state[key] = (first, second)
            size = (first / (1 - beta1 ** step)) / (np.sqrt(second / (1 - beta2 ** step)) + eps)
            return (value - lr * size).astype(np.float32)

        for n, grad in enumerate(grads):
            if grad is not None:
                layer = student["body"][n]
                layer[1] = adam(("w", n), layer[1], grad[0])
                layer[2] = adam(("b", n), layer[2], grad[1])
                average["body"][n][1] = decay * average["body"][n][1] + (1 - decay) * layer[1]
                average["body"][n][2] = decay * average["body"][n][2] + (1 - decay) * layer[2]
        student["tw"] = adam("tw", student["tw"], tail_weight)
        student["tb"] = adam("tb", student["tb"], tail_bias)
        average["tw"] = decay * average["tw"] + (1 - decay) * student["tw"]
        average["tb"] = decay * average["tb"] + (1 - decay) * student["tb"]
        if step % 25 == 0:
            ranges = qat.ranges_of(student, calibration)
        if step % 100 == 0:
            print(f"step {step}: off by {np.abs(difference).mean():.5f}, lr {lr:.2e} "
                  f"({time.time() - started:.0f} s)", flush=True)
        if step % args.eval_every == 0 or step == config["steps"]:
            result = goodness(evaluate(step))
            if result > best:
                best, best_step = result, step
                save("best.npz")
        if time.time() - started > args.minutes * 60:
            print(f"out of time at step {step}", flush=True)
            evaluate(step)
            break
    save("final.npz")
    with open(os.path.join(out, "summary.json"), "w") as f:
        json.dump({"variant": args.variant, "config": config, "steps": step, "best_step": best_step,
                   "best_goodness": best}, f)
    print(f"best at step {best_step}", flush=True)


if __name__ == "__main__":
    main()
