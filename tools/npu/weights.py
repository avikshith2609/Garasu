"""Garasu: the 8-bit model's trained weights, kept in tools/npu/int8_weights.npz: the network's layers (as
export_models.read_ncnn gives them, channel-equalized and fine-tuned), the tail (qat.train's: features kernel, bias,
input kernel) and, when stored, the 8-bit ranges to write in (as export_models.clipped_ranges gives them)."""
import json

import numpy as np


def save(path, layers, tail, ranges=None):
    arrays = {"kinds": np.array(json.dumps([layer[0] for layer in layers]))}
    for index, layer in enumerate(layers):
        for part, value in enumerate(layer[1:]):
            arrays[f"layer{index}_{part}"] = np.asarray(value, np.float32)
    for name, value in zip(("tail_weight", "tail_bias", "tail_image"), tail):
        arrays[name] = np.asarray(value, np.float32)
    if ranges is not None:
        arrays["ranges"] = np.array([[index, low, high] for index, low, high in ranges], np.float64)
    np.savez_compressed(path, **arrays)


def load(path):
    """(layers, tail, ranges); ranges is None if none were stored."""
    data = np.load(path)
    kinds = json.loads(str(data["kinds"]))
    layers = []
    for index, kind in enumerate(kinds):
        parts = []
        while f"layer{index}_{len(parts)}" in data:
            parts.append(data[f"layer{index}_{len(parts)}"])
        layers.append((kind, *parts))
    tail = (data["tail_weight"], data["tail_bias"], data["tail_image"])
    ranges = [(int(index), float(low), float(high)) for index, low, high in data["ranges"]] if "ranges" in data else None
    return layers, tail, ranges
