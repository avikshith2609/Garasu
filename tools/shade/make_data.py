"""Garasu: makes one part of what shade_net.py is trained on: scenes (wide_scenes.py), served, upscaled with the app's
8-bit model as the app runs it (its rounding included) and smoothed as the app does, kept as cells.

    python tools/shade/make_data.py --frames <AnimeGAN dataset> --pages <Pepper&Carrot repositories>
        --part 3 --scenes 1500 --minutes 60 --out part3.npz        (--part 0: the held-out scenes)
"""
import argparse
import os
import sys
import time
from concurrent.futures import ProcessPoolExecutor

import numpy as np
import torch
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
for folder in ("npu", "train"):
    sys.path.insert(0, os.path.join(HERE, "..", folder))
sys.path.insert(0, HERE)

import export_models as m  # noqa: E402
import scenes as S  # noqa: E402
import weights  # noqa: E402
import wide_scenes as wide  # noqa: E402
from train_shading import Net, tensor  # noqa: E402

SOURCES = {}
HELD = ["dark"] * 24 + ["bright over dark"] * 30 + ["aura"] * 16 + ["fade to black"] * 22 + ["night"] * 14
HELD += ["day"] * 20 + ["inked"] * 14


def make(job):
    seed, kind = job
    rng = np.random.default_rng(seed)
    return kind, *wide.page_of(rng, wide.scene(rng, kind, SOURCES["frames"], SOURCES["pages"]))


def finish(job):
    kind, clean, upscaled = job
    return kind, *wide.example(clean, S.app_smoothing(upscaled))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--frames", required=True)
    parser.add_argument("--pages", required=True)
    parser.add_argument("--part", type=int, required=True)
    parser.add_argument("--scenes", type=int, default=1500)
    parser.add_argument("--minutes", type=float, default=60)
    parser.add_argument("--few", action="store_true", help="only three scenes of each kind, to try things out")
    parser.add_argument("--out", required=True)
    args = parser.parse_args()
    began = time.time()
    held = args.part == 0
    SOURCES["frames"] = [np.asarray(Image.open(f).convert("RGB")) for f in S.film_frames(args.frames, held)]
    SOURCES["pages"] = [np.asarray(Image.open(f).convert("RGB")) for f in S.comic_pages(args.pages, held)]
    print(len(SOURCES["frames"]), "frames,", len(SOURCES["pages"]), "pages", flush=True)
    names, shares = zip(*wide.KINDS.items())
    kinds = HELD if held else list(np.random.default_rng(args.part).choice(names, args.scenes,
                                                                          p=np.array(shares) / sum(shares)))
    if args.few:
        kinds = list(names) * 3
    jobs = [(1_000_000 * (args.part + 1) + i, k) for i, k in enumerate(kinds)]
    layers, tail, _ = weights.load(os.path.join(HERE, "..", "npu", "int8_weights.npz"))
    net = Net(layers, tail).eval()
    ranges = net.ranges(tensor(np.stack(list(m.calibration_images(128, 12))).astype(np.float32)))
    out = []
    with ProcessPoolExecutor(os.cpu_count()) as workers, torch.no_grad():       # (forked, so they have SOURCES)
        for i in range(0, len(jobs), 32):
            made = list(workers.map(make, jobs[i:i + 32]))
            upscaled = []
            for j in range(0, len(made), 2):
                x = net(tensor(np.stack([page for _, page, _ in made[j:j + 2]])), ranges).clamp(0, 1)
                upscaled += list(S.rounded(x.permute(0, 2, 3, 1).numpy() * 255))
            out += list(workers.map(finish, [(k, c, u) for (k, _, c), u in zip(made, upscaled)]))
            minutes = (time.time() - began) / 60
            print(f"[{minutes:5.1f} min] {len(out)} scenes", flush=True)
            if minutes > args.minutes:
                break
    kinds, values, shares = zip(*out)
    np.savez_compressed(args.out, kinds=np.array(kinds), values=np.stack(values), shares=np.stack(shares))


if __name__ == "__main__":
    main()
