"""Saving and loading the 8-bit model's trained weights: the network's layers (as export_models.read_ncnn gives them,
channel-equalized and fine-tuned) and the tail (qat.train's: features kernel, bias, input kernel)."""
import json

import numpy as np


def save(path, layers, tail):
    arrays = {"kinds": np.array(json.dumps([layer[0] for layer in layers]))}
    for index, layer in enumerate(layers):
        for part, value in enumerate(layer[1:]):
            arrays[f"layer{index}_{part}"] = np.asarray(value, np.float32)
    for name, value in zip(("tail_weight", "tail_bias", "tail_image"), tail):
        arrays[name] = np.asarray(value, np.float32)
    np.savez_compressed(path, **arrays)


def load(path):
    data = np.load(path)
    kinds = json.loads(str(data["kinds"]))
    layers = []
    for index, kind in enumerate(kinds):
        parts = []
        while f"layer{index}_{len(parts)}" in data:
            parts.append(data[f"layer{index}_{len(parts)}"])
        layers.append((kind, *parts))
    return layers, (data["tail_weight"], data["tail_bias"], data["tail_image"])
