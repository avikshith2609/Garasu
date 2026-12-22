"""Garasu: the shading model, and its training in PyTorch on what make_data.py made.

It gets an upscaled page as cells of 4 x 4 pixels (brightness, two colour values, and how uneven the cell is) and gives
the change each cell needs, in levels, to be what was drawn: next to nothing on lines and detail, and in faint shading
whatever takes out the blocks, bands and tints a site's compression left. The change is spread smoothly over the pixels.
A small U-Net, so its deepest layers see about 250 pixels each way at little cost; with one width (variant e) it has
three layers and what it sees of its surroundings are means over 16 and 64 pixels.

The app has variant e (shade_net.npz; export.py writes it as a header). In the first run the deeper ones scored 4 to 8%
better here, for 1.7 to 26 times the work, but a and b no better on whole pages, once the app's smoothing followed.
Scores and weights of all: branch train/wide, tools/shade/results/3.

    python tools/shade/shade_net.py --data <folder of part*.npz> --variant b --out <dir> --minutes 90

Writes <dir>/<variant>/metrics.jsonl, best.npz and final.npz (load() reads them).
"""
import argparse
import copy
import glob
import json
import os
import time
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F

ONE = 64.0                                       # a level, as make_data.py stores them
LIMIT = 8.0                                      # the most a cell can change, in levels

# width: channels at 8, 16, 32 and 64 pixels a cell; low: how much averaged differences count; quiet: how much a change
# on lines and detail costs
VARIANTS = {
    "a": dict(width=(16, 24, 32, 32), lr=2e-3, batch=24, low=3.0, quiet=0.3),
    "b": dict(width=(24, 32, 48, 48), lr=2e-3, batch=24, low=3.0, quiet=0.3),
    "c": dict(width=(32, 48, 64, 64), lr=2e-3, batch=16, low=3.0, quiet=0.3),
    "d": dict(width=(64, 96, 128, 128), lr=1e-3, batch=8, low=3.0, quiet=0.3),      # too slow for the app: the ceiling
    "e": dict(width=(24,), lr=2e-3, batch=24, low=3.0, quiet=0.3),                  # sees little: does the view matter?
}


def soft(x):
    return x / (1 + x.abs())


def conv(inside, outside, size):
    return torch.nn.Conv2d(inside, outside, size, padding=size // 2, padding_mode="replicate")


class Shade(torch.nn.Module):
    def __init__(self, width):
        super().__init__()
        self.width = tuple(width)
        self.enter = conv(4 * 7 + 3, width[0], 1)
        self.first = conv(width[0], width[0], 3)
        self.down = torch.nn.ModuleList(conv(a, b, 3) for a, b in zip(width[:-1], width[1:]))
        self.deep = torch.nn.ModuleList(conv(b, b, 3) for b in width[1:])
        self.up = torch.nn.ModuleList(conv(b, a, 1) for a, b in zip(width[:-1], width[1:]))
        self.join = torch.nn.ModuleList(conv(a, a, 3) for a in width[:-1])
        self.leave = conv(width[0], 12, 1)
        torch.nn.init.zeros_(self.leave.weight)
        torch.nn.init.zeros_(self.leave.bias)

    @staticmethod
    def seen(c):
        """What the first layer gets of [B, 4, H, W] cells, in levels: how each differs from its surroundings (near: a
        level counts, wide: ten do), how uneven it is, and its colour. [B, 31, H / 2, W / 2]"""
        colour = c[:, :3]
        near = F.interpolate(F.avg_pool2d(colour, 4), scale_factor=4, mode="bilinear", align_corners=False)
        wide = F.interpolate(F.avg_pool2d(colour, 16), scale_factor=16, mode="bilinear", align_corners=False)
        parts = torch.cat([soft(colour - near), soft((colour - wide) / 8), soft(c[:, 3:] / 2)], 1)
        return torch.cat([F.pixel_unshuffle(parts, 2), F.avg_pool2d(colour, 2) / 128], 1)

    def forward(self, c):
        """The change for each cell, [B, 3, H, W], in levels. H and W are multiples of 16."""
        act = F.relu
        h = act(self.first(act(self.enter(self.seen(c)))))
        kept = []
        for down, deep in zip(self.down, self.deep):
            kept.append(h)
            h = act(down(F.avg_pool2d(h, 2)))
            h = h + act(deep(h))
        for up, join, k in zip(reversed(self.up), reversed(self.join), reversed(kept)):
            h = k + F.interpolate(up(h), scale_factor=2, mode="bilinear", align_corners=False)
            h = h + act(join(h))
        return F.pixel_shuffle(self.leave(h), 2).clamp(-LIMIT, LIMIT)

    def cost(self):
        """Multiplications per cell of 4 x 4 pixels."""
        total, share = 0.0, {}
        for i, w in enumerate(self.width):
            share[i] = 1 / 4 ** (i + 1)
        def of(layer, level):
            return layer.weight.numel() * share[level]
        total += of(self.enter, 0) + of(self.first, 0) + of(self.leave, 0)
        for i in range(len(self.down)):
            total += of(self.down[i], i + 1) + of(self.deep[i], i + 1) + of(self.up[i], i + 1) + of(self.join[i], i)
        return total


def save(path, net):
    values = {k: v.detach().numpy().astype(np.float32) for k, v in net.state_dict().items()}
    np.savez(path, width=np.array(net.width), **values)


def load(path):
    with np.load(path) as f:
        net = Shade([int(w) for w in f["width"]])
        net.load_state_dict({k: torch.from_numpy(f[k]) for k in f.files if k != "width"})
    return net.eval()


# ---- training -------------------------------------------------------------------------------------------------------

def rgb(d):
    """Differences of (brightness, colour, colour) cells in red, green and blue."""
    y, u, v = d[:, 0], d[:, 1], d[:, 2]
    return torch.stack([y - v + u, y + v, y - v - u], 1)


def box(x, size):
    return F.avg_pool2d(x, size, 1, size // 2, count_include_pad=False)


def loss_of(change, cells, truth, smooth, config):
    left = rgb(cells[:, :3] + change - truth)
    with torch.no_grad():
        light = box(truth[:, :1], 9)
        dark = (75 / (light + 15)).clamp(0.7, 3.5)
        near = F.max_pool2d(F.max_pool2d((truth[:, :1] > 125).float(), 4), 5, 1, 2)       # (within about 10 cells)
        near = F.interpolate(near, scale_factor=4, mode="nearest")
        weight = smooth * dark * (1 + near * (light < 90))
    held = left * smooth
    loss = (left.abs() * weight).mean() + config["quiet"] * (change.abs() * (1 - smooth)).mean()
    # (averages over 3, 7, about 14 and 28 cells; the wide ones from cells averaged already, or they'd take most of the
    # time)
    for size, first in ((3, 1), (7, 1), (7, 2), (7, 4)):
        d, w = (held, weight) if first == 1 else (F.avg_pool2d(held, first), F.avg_pool2d(weight, first))
        loss = loss + config["low"] / 4 * (box(d, size).abs() * w).mean()
    return loss


def blurred(d, sigma):
    r = int(3 * sigma + 1)
    x = torch.arange(-r, r + 1, dtype=torch.float32)
    k = torch.exp(-x * x / (2 * sigma * sigma))
    k = (k / k.sum()).repeat(d.shape[1], 1, 1)
    d = F.conv2d(F.pad(d, (r, r, 0, 0), mode="replicate"), k[:, :, None, :], groups=d.shape[1])
    return F.conv2d(F.pad(d, (0, 0, r, r), mode="replicate"), k[:, :, :, None], groups=d.shape[1])


@torch.no_grad()
def score(net, held):
    """What's left in flat parts, in levels: patterns 3 to 24 px across, and wider ones (24 to 100); beside something
    bright; and how much cells on lines and detail change."""
    rows, wide, beside, moved = {}, {}, [], []
    for kind, cells, truth, smooth, flat in held:
        change = net(cells) if net else torch.zeros_like(truth)
        moved.append(float((change.abs() * (smooth < 0.05)).sum() / (3 * (smooth < 0.05).sum() + 1)))
        left = rgb(cells[:, :3] + change - truth)
        mask = flat[0, 0] > 0.99
        if mask.sum() < 400:
            continue
        a, b, c = blurred(left, 0.75), blurred(left, 6), blurred(left, 25)
        def rms(d, where):
            return float(torch.sqrt((d[0][:, where] ** 2).mean()))
        rows.setdefault(kind, []).append(rms(a - b, mask))
        wide.setdefault(kind, []).append(rms(b - c, mask))
        near = mask & (F.max_pool2d((truth[:, :1] > 125).float(), 15, 1, 7)[0, 0] > 0)
        if near.sum() > 100:
            beside.append(rms(a - b, near))
    out = {k: round(float(np.mean(v)), 4) for k, v in rows.items()}
    out.update({f"{k}, wide": round(float(np.mean(v)), 4) for k, v in wide.items()})
    out.update(beside=round(float(np.mean(beside)), 4), moved=round(float(np.mean(moved)), 4))
    return out


def goodness(r):
    seen = ["dark", "bright over dark", "aura", "fade to black", "night", "beside"]
    return -float(np.mean([r[k] for k in seen]) + 0.5 * np.mean([r[f"{k}, wide"] for k in seen[:-1]])) - 0.2 * r["day"]


def split(values, shares):
    """Stored examples as (cells, truth, smooth, flat)."""
    v = torch.from_numpy(values.astype(np.float32) / ONE).permute(0, 3, 1, 2).contiguous()
    s = torch.from_numpy(shares.astype(np.float32) / 255).permute(0, 3, 1, 2).contiguous()
    return v[:, :4], v[:, 4:], s[:, :1], s[:, 1:]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", required=True)
    parser.add_argument("--variant", required=True, choices=sorted(VARIANTS))
    parser.add_argument("--out", required=True)
    parser.add_argument("--minutes", type=float, default=90)
    parser.add_argument("--score-every", type=float, default=6, help="minutes")
    args = parser.parse_args()
    config = VARIANTS[args.variant]
    out = Path(args.out) / args.variant
    out.mkdir(parents=True, exist_ok=True)
    (out / "metrics.jsonl").unlink(missing_ok=True)
    began = time.time()

    def note(line):
        line["minutes"] = round((time.time() - began) / 60, 1)
        # (opened each time: the workflow's git puts another file in its place when it syncs)
        with open(out / "metrics.jsonl", "a") as metrics:
            metrics.write(json.dumps(line) + "\n")
        print(json.dumps(line), flush=True)

    files = sorted(glob.glob(os.path.join(args.data, "**", "part*.npz"), recursive=True))
    test = next(f for f in files if os.path.basename(f) == "part0.npz")
    with np.load(test) as f:
        kinds = [str(k) for k in f["kinds"]]
        held = [(k, *split(f["values"][i:i + 1], f["shares"][i:i + 1])) for i, k in enumerate(kinds)]
    parts = []
    for path in files:
        if path != test:
            with np.load(path) as f:
                parts.append((f["values"], f["shares"]))
    count = sum(len(v) for v, _ in parts)
    where = [(i, j) for i, (v, _) in enumerate(parts) for j in range(len(v))]
    torch.manual_seed(1)
    rng = np.random.default_rng(ord(args.variant))
    net = Shade(config["width"])
    average = copy.deepcopy(net).eval()
    note({"what": "start", "scenes": count, "cost per cell": round(net.cost()), **score(None, held)})
    optimizer = torch.optim.AdamW(net.parameters(), lr=config["lr"], betas=(0.9, 0.99), weight_decay=1e-4)
    best, step, seen, training = -1e9, 0, time.time(), time.time()
    total = args.minutes * 60
    while True:
        done = (time.time() - training) / total
        if done < 1:
            lr = config["lr"] * (0.01 + 0.99 * 0.5 * (1 + np.cos(np.pi * done))) * min(1.0, (step + 1) / 200)
            for group in optimizer.param_groups:
                group["lr"] = lr
            values, shares = [], []
            turn, mirror, aside = rng.random(3) < 0.5
            for k in rng.integers(len(where), size=config["batch"]):
                i, j = where[k]
                v, s = parts[i][0][j], parts[i][1][j]
                if turn:
                    v, s = v.transpose(1, 0, 2), s.transpose(1, 0, 2)
                values.append(v[::-1 if mirror else 1, ::-1 if aside else 1])
                shares.append(s[::-1 if mirror else 1, ::-1 if aside else 1])
            cells, truth, smooth, _ = split(np.stack(values), np.stack(shares))
            loss = loss_of(net(cells), cells, truth, smooth, config)
            optimizer.zero_grad(set_to_none=True)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(net.parameters(), 1.0)
            optimizer.step()
            step += 1
            with torch.no_grad():
                decay = min(0.999, step / (step + 10))
                for a, p in zip(average.parameters(), net.parameters()):
                    a.lerp_(p, 1 - decay)
        if done >= 1 or time.time() - seen > args.score_every * 60:
            result = score(average, held)
            good = goodness(result)
            note({"what": "final" if done >= 1 else "trained", "step": step, "goodness": round(good, 4),
                  "loss": round(loss.item(), 4), **result})
            if good > best:
                best = good
                save(out / "best.npz", average)
            seen = time.time()
        if done >= 1:
            break
    save(out / "final.npz", average)
    # Two pages worked through with the best weights, to check the app's own version of the network against
    with torch.no_grad():
        given = torch.cat([held[len(held) // 5][1], held[-1][1]])
        np.savez_compressed(out / "check.npz", cells=np.round(given.numpy() * ONE).astype(np.int16),
                            change=load(out / "best.npz")(given).numpy())


if __name__ == "__main__":
    main()
