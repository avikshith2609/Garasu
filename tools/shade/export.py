"""Garasu: writes the shading model's weights (shade_net.npz) as the header the app is built with, in the order
garasu_gradients.h takes them.

    python tools/shade/export.py [shade_net.npz] [garasu_shade_weights.h]
"""
import os
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
SEEN = 32


def order():
    """Where each value the first layer takes in PyTorch (Shade.seen) is in the app: for each of the 2 x 2 cells k, its
    three near differences, how uneven it is, its three wide differences; and at the end of the first three, a colour.
    The last place stays empty."""
    to = np.empty(31, int)
    for k in range(4):
        for c in range(3):
            to[4 * c + k] = 8 * k + c
            to[12 + 4 * c + k] = 8 * k + 4 + c
        to[24 + k] = 8 * k + 3
    for c in range(3):
        to[28 + c] = 8 * c + 7
    return to


def packed(weight, bias):
    """[outputs][inputs][rows][columns] as [outputs / 8][rows][columns][inputs][8], and the biases, filled up to 8."""
    outside, inside, h, w = weight.shape
    groups = -(-outside // 8)
    full = np.zeros((groups * 8, inside, h, w), np.float32)
    full[:outside] = weight
    biases = np.zeros(groups * 8, np.float32)
    biases[:outside] = bias
    return full.reshape(groups, 8, inside, h, w).transpose(0, 3, 4, 2, 1).ravel(), biases


def header(path):
    with np.load(path) as f:
        width = [int(w) for w in f["width"]]
        assert len(width) == 1 and width[0] % 8 == 0, f"the app takes one width, a multiple of 8: {width}"
        enter = np.zeros((width[0], SEEN, 1, 1), np.float32)
        enter[:, order()] = f["enter.weight"]
        layers = {"Enter": packed(enter, f["enter.bias"]), "First": packed(f["first.weight"], f["first.bias"]),
                  "Leave": packed(f["leave.weight"], f["leave.bias"])}
    out = ["// Garasu: the shading model's weights, written by tools/shade/export.py from tools/shade/shade_net.npz",
           "#pragma once", "", "namespace garasu::shade {", "", f"constexpr int kSeen = {SEEN};",
           f"constexpr int kWidth = {width[0]};"]
    for name, (weights, biases) in layers.items():
        for title, values in ((f"k{name}", weights), (f"k{name}Bias", biases)):
            out += ["", f"inline constexpr float {title}[{len(values)}] = {{"]
            texts = [f"{v:.8g}" for v in values]
            texts = [(t if "." in t or "e" in t else t + ".") + "f" for t in texts]
            line = "   "
            for t in texts:
                if len(line) + len(t) + 2 > 120:
                    out.append(line)
                    line = "   "
                line += f" {t},"
            out += [line, "};"]
    return "\n".join(out + ["", "}  // namespace garasu::shade", ""])


if __name__ == "__main__":
    source = sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, "shade_net.npz")
    target = sys.argv[2] if len(sys.argv) > 2 else os.path.join(HERE, "..", "..", "app", "src", "main", "cpp",
                                                                 "garasu_shade_weights.h")
    text = header(source)
    with open(target, "w") as out:
        out.write(text)
    print(f"{target}: {len(text) // 1024} KB")
