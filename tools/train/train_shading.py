"""Garasu: trains the 8-bit Real-ESRGAN on faint shading (dark panels, fades to black, bright drawings over dark
gradients) in PyTorch, on the images scenes.py makes.

What's different from qat.py and train_anime.py, which taught the 8-bit model to copy full precision:
- the model sees pages as they're served (JPEG or WebP), and learns to give what the drawing was before that, so the
  blocks and tints compression leaves in faint shading go, which full precision keeps;
- where a drawing is smooth, the target is the drawing itself, as full precision shifts dark colours (scenes.target);
- the rounding after the last convolutions is simulated too, in the ranges export_models.set_tail_ranges writes;
- differences count more in dark and flat parts, beside something bright, and averaged over 7, 15 and 31 pixels.

    python tools/train/train_shading.py --frames <AnimeGAN dataset> --pages <Pepper&Carrot repositories>
        --ncnn-model <...x2> --variant a --out <dir> --minutes 150

The first round (five variants, 150 minutes each, all level after about 1,500 steps) made shading better but moved
lines away from the ideal: 8% of its images had ink lines, and a pixel on a line counted a tenth of a flat one. The
second round has many more, counts them more, and scores them on their own: with its variant i, 39 pieces of manhwa
came out 0.55 dB closer to the ideal than with the app's model and with a fifth fewer blotches, but strong lines 0.47 dB
further from it. The third went on from there and counted strong lines more again. The app has three quarters of its
variant n and a quarter of the model before: 0.72 dB closer to the ideal on those pieces, a sixth fewer blotches, and
strong lines within 0.14 dB. Most of the gain came in the first round; the third's scores were nearly level. Every
round's scores and weights are on the branch train/shading, under tools/train/results/ (4 to 6).

Starts from tools/npu/int8_weights.npz; writes <dir>/<variant>/metrics.jsonl, best.npz and final.npz (to ship one, it
replaces tools/npu/int8_weights.npz).
"""
import argparse
import copy
import json
import os
import queue
import sys
import threading
import time
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "npu"))
sys.path.insert(0, HERE)

import export_models as m  # noqa: E402
import qat  # noqa: E402
import scenes as S  # noqa: E402
import weights  # noqa: E402

# lr: the start of a cosine down to a fiftieth; low: how much the averaged differences count; flat: how much more a
# flat pixel counts than one on a line; ema: the running average kept
# line: how much more a pixel on a line or detail counts; ink: how much more again one on a strong, steep line;
# first: the weights to start from, a path from this folder (the app's otherwise)
VARIANTS = {
    "k": dict(lr=3e-5, batch=10, patch=80, low=4.0, flat=2.0, line=6.0, ink=10.0, ema=0.998),
    "m": dict(lr=6e-5, batch=10, patch=80, low=4.0, flat=2.0, line=4.0, ink=25.0, ema=0.998),
    "n": dict(lr=3e-5, batch=10, patch=80, low=4.0, flat=2.0, line=6.0, ink=15.0, ema=0.998),
    "o": dict(lr=1e-4, batch=10, patch=80, low=6.0, flat=2.0, line=6.0, ink=15.0, ema=0.998),
}
MARGIN = 8                                       # source pixels at a patch's edge that aren't scored
SIZE = 128


# ---- the network ----------------------------------------------------------------------------------------------------

def ste(rounded, value):
    return value + (rounded - value).detach()


def round_values(x, low, high):
    """8-bit values in [low, high], as qat.fq (zero is always one of them)."""
    low, high = min(low, 0.0), max(high, 0.0)
    scale = (high - low) / 255.0
    zero = round(-128 - low / scale)
    bottom, top = (-128 - zero) * scale, (127 - zero) * scale
    x = x.clamp(bottom, top)
    return ste(torch.round(x / scale) * scale, x)


def round_weights(w):
    """A step per output channel, as qat.wq."""
    scale = w.detach().abs().amax(dim=(1, 2, 3), keepdim=True) / 127.0
    scale = torch.where(scale == 0, torch.ones_like(scale), scale)
    return ste(torch.round(w / scale) * scale, w)


class Net(torch.nn.Module):
    def __init__(self, layers, tail):
        super().__init__()
        last = max(i for i, layer in enumerate(layers) if layer[0] == "conv")
        self.kinds = [layer[0] for layer in layers[:last]]
        self.rest = layers[last:]
        self.w = torch.nn.ParameterList()
        self.b = torch.nn.ParameterList()
        for layer in layers[:last]:
            self.w.append(torch.nn.Parameter(torch.tensor(np.array(layer[1], np.float32))))
            self.b.append(torch.nn.Parameter(torch.tensor(np.array(layer[2] if layer[0] == "conv" else [0.0],
                                                                   np.float32)), requires_grad=layer[0] == "conv"))
        self.tw = torch.nn.Parameter(torch.tensor(np.array(tail[0], np.float32)).permute(3, 2, 0, 1).contiguous())
        self.tb = torch.nn.Parameter(torch.tensor(np.array(tail[1], np.float32)))
        self.register_buffer("img", torch.tensor(np.array(tail[2], np.float32)).permute(3, 2, 0, 1).contiguous())

    def body(self, x, ranges=None):
        """Every layer's output, one at a time (rounded, with [ranges])."""
        h = x
        for n, kind in enumerate(self.kinds):
            if kind == "conv":
                h = F.conv2d(h, round_weights(self.w[n]) if ranges else self.w[n], self.b[n], padding=1)
            else:
                h = F.prelu(h, self.w[n])
            if ranges:
                h = round_values(h, *ranges[n])
            yield h

    def forward(self, x, ranges=None):
        """The page at twice its size, [B, 3, 2H, 2W], 0 to 1 (not clipped, when not rounded)."""
        h = x
        for h in self.body(x, ranges):
            pass
        out = F.conv2d(h, round_weights(self.tw) if ranges else self.tw, self.tb, padding=2)
        image = F.conv2d(x, self.img, padding=2)
        if ranges:
            out = round_values(out, *m.TAIL_FEATURES) + round_values(image, *m.TAIL_IMAGE)
            out = round_values(out, 0.0, 1.0)
        else:
            out = out + image
        b, _, height, width = out.shape
        return out.reshape(b, 2, 2, 3, height, width).permute(0, 3, 4, 1, 5, 2).reshape(b, 3, 2 * height, 2 * width)

    @torch.no_grad()
    def ranges(self, images, percentile=99.99):
        """Each body layer's range, as export_models.clipped_ranges."""
        out = []
        x = images
        for h in self.body(x):
            v = h.flatten()[::5]
            k = max(1, int(round(v.numel() * (1 - percentile / 100))))
            out.append((float(torch.topk(v, k, largest=False).values[-1]), float(torch.topk(v, k).values[-1])))
        return out

    def layers(self):
        kept = []
        for kind, w, b in zip(self.kinds, self.w, self.b):
            w, b = w.detach().numpy().copy(), b.detach().numpy().copy()
            kept.append((kind, w, b) if kind == "conv" else (kind, w))
        return kept + list(self.rest)

    def tail(self):
        def back(t):
            return t.detach().permute(2, 3, 1, 0).contiguous().numpy().copy()
        return back(self.tw), self.tb.detach().numpy().copy(), back(self.img)


def tensor(images):
    """[N, H, W, 3] 0 to 255, or 0 to 1 when float32 already, as [N, 3, H, W] 0 to 1."""
    x = torch.from_numpy(np.ascontiguousarray(images))
    x = x.float() / 255 if x.dtype != torch.float32 else x
    return x.permute(0, 3, 1, 2).contiguous()


# ---- images ---------------------------------------------------------------------------------------------------------

SOURCES = {}


def load_sources(frames_root, pages_root, held):
    SOURCES["frames"] = [np.asarray(Image.open(f).convert("RGB")) for f in S.film_frames(frames_root, held)]
    SOURCES["pages"] = [np.asarray(Image.open(f).convert("RGB")) for f in S.comic_pages(pages_root, held)]
    rng = np.random.default_rng(3 if held else 4)
    first = 900 if held else 500
    SOURCES["made"] = list(m.calibration_images(160, 8 if held else 48)) + [
        m.test_image(first + i, 160) for i in range(8 if held else 16)] + [
        qat.organic(rng, 160) for _ in range(8 if held else 32)]


def make_scenes(job):
    seed, kinds = job
    rng = np.random.default_rng(seed)
    clean = [S.scene(rng, k, SOURCES["frames"], SOURCES["pages"], SOURCES["made"], SIZE) for k in kinds]
    return np.stack(clean).astype(np.float16), np.stack([S.smooth_share(c) for c in clean]).astype(np.float16)


@torch.no_grad()
def targets(teacher, clean):
    out = []
    for i in range(0, len(clean), 16):
        part = clean[i:i + 16].astype(np.float32)
        full = teacher(tensor(part / 255)).clamp(0, 1).permute(0, 2, 3, 1).numpy() * 255
        out.append(np.stack([S.target(c, f) for c, f in zip(part, full)]).astype(np.float16))
    return np.concatenate(out)


def batches(pool, config, seed, threads=2):
    """Patches of pages as served, with their targets (0 to 1) and how smooth they are, made ahead in threads."""
    ready = queue.Queue(maxsize=8)
    clean, truth, smooth = pool
    patch = config["patch"]

    def work(rng):
        while True:
            xs, ts, ss = [], [], []
            for _ in range(config["batch"]):
                i = rng.integers(len(clean))
                page = S.served(rng, clean[i].astype(np.float32))
                y, x = rng.integers(0, SIZE - patch + 1, 2)
                a = page[y:y + patch, x:x + patch]
                t = truth[i, 2 * y:2 * (y + patch), 2 * x:2 * (x + patch)]
                s = smooth[i, y:y + patch, x:x + patch]
                if rng.random() < 0.5:
                    a, t, s = a[:, ::-1], t[:, ::-1], s[:, ::-1]
                order = rng.permutation(3) if rng.random() < 0.3 else slice(None)     # (other tints)
                xs.append(a[..., order])
                ts.append(t[..., order])
                ss.append(s)
            ready.put((tensor(np.stack(xs)), tensor(np.stack(ts).astype(np.float32) / 255),
                       torch.from_numpy(np.stack(ss).astype(np.float32))[:, None]))

    for n in range(threads):
        threading.Thread(target=work, args=(np.random.default_rng([seed, n]),), daemon=True).start()
    while True:
        yield ready.get()


# ---- training -------------------------------------------------------------------------------------------------------

def box(x, size):
    return F.avg_pool2d(x, size, 1, size // 2, count_include_pad=False)


def steepness(truth):
    """How steep the drawing is at each pixel of [B, 3, H, W], 0 to 1: 1 from about 40 levels a pixel up."""
    grey = truth.mean(1, keepdim=True)
    across = F.pad(grey[..., 2:] - grey[..., :-2], (1, 1, 0, 0)) / 2
    down = F.pad(grey[..., 2:, :] - grey[..., :-2, :], (0, 0, 1, 1)) / 2
    steep = (torch.sqrt(across ** 2 + down ** 2) * 255 / 40).clamp(0, 1)
    return F.max_pool2d(steep, 3, 1, 1)                  # (and the pixels beside it)


def loss_of(out, truth, smooth, config):
    cut = 2 * MARGIN
    difference = out - truth
    flat = F.interpolate(smooth, scale_factor=2, mode="nearest")
    with torch.no_grad():
        light = box(truth.mean(1, keepdim=True), 15)
        dark = (0.30 / (light + 0.06)).clamp(1.0, 3.5)
        near = F.max_pool2d((truth.amax(1, keepdim=True) > 0.5).float()[:, :, ::2, ::2], 29, 1, 14)
        near = F.interpolate(near, scale_factor=2, mode="nearest")
        weight = flat * dark * (1 + near * (light < 0.35))
        lines = config["line"] * (1 - flat) + config["ink"] * steepness(truth)
    inner = (slice(None), slice(None), slice(cut, -cut), slice(cut, -cut))
    loss = (difference.abs() * (1 + config["flat"] * weight + lines))[inner].mean()
    held = difference * flat
    for size in (7, 15, 31):
        loss = loss + config["low"] / 3 * (box(held, size).abs() * weight)[inner].mean()
    return loss


def score(outputs, tests):
    """Per kind of scene: blotches in flat parts (levels), and dB overall; beside something bright; dB on detail."""
    rows, beside, detail, every, lines, ink = {}, [], [], [], [], []
    for out, (kind, _, truth) in zip(outputs, tests):
        flat = S.flat_part(truth)
        d2 = (out.astype(np.float32) - truth) ** 2
        every.append(10 * np.log10(255 ** 2 / max(d2.mean(), 1e-6)))
        if kind in ("inked", "made up"):
            lines.append(every[-1])
        steep = steepness(torch.from_numpy(truth).permute(2, 0, 1)[None] / 255)[0, 0].numpy() > 0.5
        if steep.sum() > 500:
            ink.append(10 * np.log10(255 ** 2 / max(d2[steep].mean(), 1e-6)))
        if flat.sum() > 300:
            rows.setdefault(kind, []).append(S.blotches(out, truth, flat))
            near = S.beside_bright(truth, flat)
            if near.sum() > 300:
                beside.append(S.blotches(out, truth, near))
        if (~flat).sum() > 3000 and kind in ("day", "made up", "bright over dark", "inked"):
            detail.append(10 * np.log10(255 ** 2 / max(d2[~flat].mean(), 1e-6)))
    result = {k: round(float(np.mean(v)), 4) for k, v in rows.items()}
    result.update(beside=round(float(np.mean(beside)), 4), detail_db=round(float(np.mean(detail)), 3),
                  lines_db=round(float(np.mean(lines)), 3),
                  ink_db=round(float(np.mean(ink)), 3), db=round(float(np.mean(every)), 3))
    return result


@torch.no_grad()
def outputs_of(net, tests, ranges=None, smoothing=True):
    out = []
    for _, page, _ in tests:
        x = net(tensor(page[None]), ranges).clamp(0, 1)[0].permute(1, 2, 0).numpy() * 255
        x = S.rounded(x)
        out.append(S.app_smoothing(x) if smoothing else x)
    return out


def goodness(r):
    seen = np.mean([r["dark"], r["bright over dark"], r["fade to black"], r["night"], r["beside"]])
    return -10 * seen + 0.25 * r["detail_db"] + 0.25 * r["lines_db"] + r["ink_db"]


def check(net, layers, tail, page):
    """The same as qat.forward (which export_models' models were checked against)? The two were written apart, and
    training on a different network would be for nothing. Rounded, only the first layers can be compared closely: a
    value on the edge between two steps goes either way, and that spreads (qat.forward itself, given its input a
    millionth off, is 2% off by the 13th layer and 8% by the last)."""
    P = qat.params_from(layers)
    P["tw"], P["tb"], P["img"] = tail
    x = (page / 255.0).astype(np.float32)
    ranges = qat.ranges_of(P, [x])
    ours = net.ranges(tensor(x[None]))
    worst = max(max(abs(a - c), abs(b - d)) / (b - a) for (a, b), (c, d) in zip(ranges, ours))
    reference = m.depth_to_space_numpy(qat.forward(P, x[None])[0][0], 2)
    apart = []
    body = x[None]
    with torch.no_grad():
        full = net(tensor(x[None]))[0].permute(1, 2, 0).numpy()
        for n, (layer, h) in enumerate(zip(P["body"], net.body(tensor(x[None]), ranges))):
            body = (qat.conv_f(body, qat.wq(layer[1]), layer[2], 3) if layer[0] == "conv"
                    else np.where(body >= 0, body, body * layer[1]))
            body = qat.fq(body, *ranges[n])[0]
            apart.append(float(np.abs(h[0].permute(1, 2, 0).numpy() - body[0]).mean() / np.abs(body).mean()))
    off = float(np.abs(full - reference).max())
    print(f"check: full precision {off:.6f} apart, rounded layers {[round(a, 5) for a in apart[::4]]}, "
          f"ranges {worst:.4f}", flush=True)
    if off > 1e-3 or max(apart[:4]) > 1e-3 or max(apart) > 0.15:
        raise RuntimeError("The PyTorch network differs from qat.py's")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--frames", required=True)
    parser.add_argument("--pages", required=True)
    parser.add_argument("--ncnn-model", required=True)
    parser.add_argument("--variant", required=True, choices=sorted(VARIANTS))
    parser.add_argument("--out", required=True)
    parser.add_argument("--minutes", type=float, default=150)
    parser.add_argument("--scenes", type=int, default=5000)
    parser.add_argument("--score-every", type=float, default=10, help="minutes")
    parser.add_argument("--start", default=os.path.join(HERE, "..", "npu", "int8_weights.npz"))
    args = parser.parse_args()
    config = VARIANTS[args.variant]
    out = Path(args.out) / args.variant
    out.mkdir(parents=True, exist_ok=True)
    began = time.time()

    def told(text):
        print(f"[{(time.time() - began) / 60:6.1f} min] {text}", flush=True)

    torch.manual_seed(1)
    small = list(m.calibration_images(SIZE, 12))
    calibration = tensor(np.stack(small).astype(np.float32))
    equalized = m.equalize(m.read_ncnn(Path(args.ncnn_model + ".param"), Path(args.ncnn_model + ".bin")), small)
    last = max(i for i, layer in enumerate(equalized) if layer[0] == "conv")
    kernel, bias = m.esrgan_tail(equalized[last][1].astype(np.float32), equalized[last][2].astype(np.float32))
    teacher = Net(equalized, (kernel[:, :, :64], bias, kernel[:, :, 64:])).eval()
    first = os.path.join(HERE, config["first"]) if "first" in config else args.start
    layers, tail, _ = weights.load(first)
    student = Net(layers, tail)

    # Held-out scenes first (frames and pages never trained on), the same for every variant
    load_sources(args.frames, args.pages, held=True)
    kinds = ["dark"] * 12 + ["bright over dark"] * 16 + ["fade to black"] * 12 + ["night"] * 8 + ["day"] * 10
    kinds += ["made up"] * 10 + ["inked"] * 14
    clean, _ = make_scenes((777, kinds))
    rng = np.random.default_rng(778)
    tests = [(k, S.served(rng, c.astype(np.float32)), t.astype(np.float32))
             for k, c, t in zip(kinds, clean, targets(teacher, clean))]
    check(student, layers, tail, tests[20][1])

    (out / "metrics.jsonl").unlink(missing_ok=True)

    def note(line):
        line["minutes"] = round((time.time() - began) / 60, 1)
        # (opened each time: the workflow's git puts another file in its place when it syncs)
        with open(out / "metrics.jsonl", "a") as metrics:
            metrics.write(json.dumps(line) + "\n")
        told(json.dumps(line))

    note({"what": "full precision", **score(outputs_of(teacher, tests, smoothing=False), tests)})
    start = score(outputs_of(student, tests, student.ranges(calibration)), tests)
    note({"what": "start", "step": 0, "goodness": round(goodness(start), 3), **start})

    load_sources(args.frames, args.pages, held=False)
    told(f"{len(SOURCES['frames'])} frames, {len(SOURCES['pages'])} pages")
    names, shares = zip(*S.KINDS.items())
    picks = np.random.default_rng(5).choice(names, args.scenes, p=np.array(shares) / sum(shares))
    jobs = [(10_000 + i, list(picks[i:i + 50])) for i in range(0, args.scenes, 50)]
    with ProcessPoolExecutor(os.cpu_count()) as workers:      # (forked, so they have SOURCES)
        parts = list(workers.map(make_scenes, jobs))
    clean, smooth = (np.concatenate([p[i] for p in parts]) for i in (0, 1))
    told(f"{len(clean)} scenes")
    truth = targets(teacher, clean)
    told("targets")

    average = copy.deepcopy(student)
    learned = [p for p in student.parameters() if p.requires_grad]
    kept = [p for p in average.parameters() if p.requires_grad]
    optimizer = torch.optim.Adam(learned, lr=config["lr"], betas=(0.9, 0.99))
    supply = batches((clean, truth, smooth), config, seed=ord(args.variant))
    ranges = student.ranges(calibration)
    best, best_step, step, seen = goodness(start), 0, 0, time.time()
    weights.save(out / "best.npz", layers, tail)
    training = time.time()
    total = args.minutes * 60 - (training - began)
    while True:
        done = (time.time() - training) / total
        if done >= 1:
            break
        lr = config["lr"] * (0.02 + 0.98 * 0.5 * (1 + np.cos(np.pi * done))) * min(1.0, (step + 1) / 100)
        for group in optimizer.param_groups:
            group["lr"] = lr
        page, wanted, flat = next(supply)
        loss = loss_of(student(page, ranges), wanted, flat, config)
        optimizer.zero_grad(set_to_none=True)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(learned, 1.0)
        optimizer.step()
        step += 1
        with torch.no_grad():
            decay = min(config["ema"], step / (step + 10))
            for a, p in zip(kept, learned):
                a.lerp_(p, 1 - decay)
        if step % 50 == 0:
            ranges = student.ranges(calibration)
        if step % 200 == 0:
            told(f"step {step}, loss {loss.item():.5f}, lr {lr:.2e}")
        if time.time() - seen > args.score_every * 60:
            result = score(outputs_of(average, tests, average.ranges(calibration)), tests)
            good = goodness(result)
            note({"what": "trained", "step": step, "goodness": round(good, 3), **result})
            if good > best:
                best, best_step = good, step
                weights.save(out / "best.npz", average.layers(), average.tail())
            seen = time.time()
    result = score(outputs_of(average, tests, average.ranges(calibration)), tests)
    note({"what": "final", "step": step, "goodness": round(goodness(result), 3), **result})
    weights.save(out / "final.npz", average.layers(), average.tail())
    if goodness(result) > best:
        best, best_step = goodness(result), step
        weights.save(out / "best.npz", average.layers(), average.tail())
    (out / "summary.json").write_text(json.dumps({"variant": args.variant, "config": config, "steps": step,
                                                  "best_step": best_step, "best_goodness": round(float(best), 3)}))
    told(f"best at step {best_step}")


if __name__ == "__main__":
    main()
