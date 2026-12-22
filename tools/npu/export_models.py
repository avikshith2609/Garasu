#!/usr/bin/env python3
"""Build Garasu's NPU upscaling models (LiteRT, for MediaTek's NPU through LiteRT and NeuroPilot).

Each model takes a square tile (256 px, and 420 for Real-ESRGAN too), NHWC RGB from 0 to 1 (FP32, or bytes for
the 8-bit model), and returns its 2x upscale as sub-pixels: [1, tile, tile, 12], channel (i * 2 + j) * 3 + c
being colour c of output pixel (2y + i, 2x + j). The app spreads them out while it turns them into bytes, so the
NPU never moves pixels around.

Real-ESRGAN comes four ways: 256 px tiles, 420 px tiles (two cover an 800 px wide page exactly), and 420 px tiles
in integers, calibrated on line-art-like tiles: int8 weights with int8 activations (bytes in and out) or with int16
activations (floats in and out).

- realesrgan-x2: Real-ESRGAN's anime video model, from the same ncnn files the app's GPU path runs
  (realesr-animevideov3-x2: 18 convolutions with PReLU, pixel shuffle x4 plus the input upscaled x4 by
  nearest neighbour, then a bicubic halving). Checked on the CPU against ncnn running those files.
- anime4k-<kind>-ul: Anime4K's Upscale (and Upscale+Denoise) CNN x2 UL shader, with its weights read out of
  the GLSL (every pass is a 3x3 or 1x1 convolution of earlier passes, through max(x, 0) or max(-x, 0), then a
  depth-to-space and the input upscaled by bilinear filtering). Checked on the CPU against a NumPy reading of
  the same passes with the shader's own sampling (clamped edges).

Ops are kept to what MediaTek's NPU compiles (LiteRT's op table, then what NeuroPilot's compiler took on an
MT6991): CONV_2D, CONCATENATION, RELU, PRELU, ADD, SUB, MUL. It has no DEPTH_TO_SPACE or NEG, and rejected
TRANSPOSE_CONV and a DEPTHWISE_CONV_2D, so:
- Real-ESRGAN's end (its last convolution, the pixel shuffle x4 plus the input upscaled by nearest neighbour,
  and the bicubic halving) is all linear, so it's one 5x5 convolution straight to the 12 sub-pixel channels;
- Anime4K's end (each colour's 4 sub-pixels plus the input's bilinear 2x) is one 3x3 convolution;
- PReLU is relu(x) + a * (x - relu(x)) (the converter makes no PRELU op of any way of writing it tried), then
  each is rewritten into one PRELU op in the .tflite itself (fuse_prelu); max(-x, 0) is relu(x) - x.

Weights are stored as FP32 constants: FP16 weights come with DEQUANTIZE ops, and the compiler wants constant
weights and biases. A manifest (file, SHA-256, tile, scale, padding) is written for the app.

Usage: export_models.py --ncnn-model <dir>/realesr-animevideov3-x2 --anime4k <dir> --output <dir>
"""
import argparse
import hashlib
import json
import os
import re
import struct
from pathlib import Path

import numpy as np

TILE = 256
SCALE = 2

# What MediaTek's NPU takes, of the ops these models could use (LiteRT's op table)
NPU_OPS = {"ADD", "CONCATENATION", "CONV_2D", "MUL", "RELU", "SUB", "PRELU", "PAD", "QUANTIZE", "DEQUANTIZE"}


# ------------------------------------------------------------------------------------------- Real-ESRGAN

def read_ncnn(param_path: Path, bin_path: Path):
    """The ncnn model's layers in order: ("conv", weight [out, in, k, k], bias) and ("prelu", slopes)."""
    lines = param_path.read_text().splitlines()
    if lines[0].strip() != "7767517":
        raise RuntimeError("Not an ncnn param file")
    data = bin_path.read_bytes()
    offset = 0

    def weights(count):
        nonlocal offset
        tag = struct.unpack_from("<I", data, offset)[0]
        offset += 4
        if tag == 0x01306B47:
            values = np.frombuffer(data, "<f2", count, offset).astype(np.float32)
            offset += (count * 2 + 3) & ~3
        elif tag == 0:
            values = np.frombuffer(data, "<f4", count, offset).copy()
            offset += count * 4
        else:
            raise RuntimeError(f"Unknown ncnn weight tag {tag:#x}")
        return values

    def floats(count):
        nonlocal offset
        values = np.frombuffer(data, "<f4", count, offset).copy()
        offset += count * 4
        return values

    layers = []
    kinds = []
    for line in lines[2:]:
        fields = line.split()
        if not fields:
            continue
        kind, inputs, outputs = fields[0], int(fields[2]), int(fields[3])
        params = {}
        for field in fields[4 + inputs + outputs:]:
            key, _, value = field.partition("=")
            params[int(key)] = value
        kinds.append((kind, params))
        if kind == "Convolution":
            out_channels, kernel = int(params[0]), int(params.get(1, 1))
            count = int(params[6])
            in_channels = count // (out_channels * kernel * kernel)
            if int(params.get(4, 0)) != kernel // 2 or int(params.get(3, 1)) != 1:
                raise RuntimeError("Expected stride 1, same padding")
            weight = weights(count).reshape(out_channels, in_channels, kernel, kernel)
            bias = floats(out_channels) if int(params.get(5, 0)) else np.zeros(out_channels, np.float32)
            layers.append(("conv", weight, bias))
        elif kind == "PReLU":
            layers.append(("prelu", floats(int(params[0]))))
        elif kind == "PixelShuffle":
            if int(params[0]) != 4:
                raise RuntimeError("Expected a pixel shuffle by 4")
        elif kind == "Interp":
            pass
        elif kind not in ("Input", "Split", "BinaryOp"):
            raise RuntimeError(f"Unexpected ncnn layer {kind}")
    if offset != len(data):
        raise RuntimeError(f"Read {offset} of {len(data)} weight bytes")
    interps = [p for k, p in kinds if k == "Interp"]
    if [int(p[0]) for p in interps] != [1, 3]:
        raise RuntimeError("Expected a nearest x4 upscale of the input and a bicubic halving")
    return layers


def depth_to_space_numpy(x: np.ndarray, r: int) -> np.ndarray:
    height, width, depth = x.shape
    channels = depth // (r * r)
    x = x.reshape(height, width, r, r * channels).transpose(0, 2, 1, 3)
    return x.reshape(height * r, width * r, channels)


# ncnn's bicubic (A = -0.75) at a scale of 0.5 reads 4 pixels at distances 1.5, 0.5, 0.5, 1.5
HALVING_TAPS = np.array([-0.09375, 0.59375, 0.59375, -0.09375], np.float32)


def esrgan_tail(weight: np.ndarray, bias: np.ndarray):
    """Real-ESRGAN's end as one 5x5 convolution over [features (64), input (3)] to the 12 sub-pixel channels.

    [weight] [48, 64, 3, 3] and [bias] [48] are the last convolution's, in PyTorch's pixel shuffle order (c * 16 +
    i * 4 + j). That convolution, the shuffle x4 plus the input upscaled x4 by nearest neighbour (the input added
    to each of the 16 sub-pixels), and the bicubic halving (a 4x4 filter, stride 2, one pixel of zeros around) are
    all linear: output pixel 2y + p reads shuffled rows 4y + 2p - 1 to 4y + 2p + 2, which are low-resolution rows y
    - 1 to y + 1, so the halving is a 3x3 convolution H at low resolution, and the two 3x3 convolutions make one
    5x5. Returns kernel [5, 5, 67, 12] and bias [12] (TensorFlow's layout)."""
    order = [c * 16 + i * 4 + j for i in range(4) for j in range(4) for c in range(3)]
    w = weight[order].transpose(2, 3, 1, 0)  # [3, 3, 64, 48], channel (i * 4 + j) * 3 + c
    image = np.zeros((3, 3, 3, 48), np.float32)
    for place in range(16):
        for c in range(3):
            image[1, 1, c, place * 3 + c] = 1.0
    w = np.concatenate([w, image], axis=2)  # [3, 3, 67, 48]
    b = bias[order]

    halve = np.zeros((3, 3, 48, 12), np.float32)
    for dy in (-1, 0, 1):
        for dx in (-1, 0, 1):
            for i in range(4):
                for j in range(4):
                    for p in range(2):
                        for q in range(2):
                            a = 4 * dy + i - 2 * p + 1
                            e = 4 * dx + j - 2 * q + 1
                            if 0 <= a < 4 and 0 <= e < 4:
                                for c in range(3):
                                    halve[dy + 1, dx + 1, (i * 4 + j) * 3 + c, (p * 2 + q) * 3 + c] = (
                                        HALVING_TAPS[a] * HALVING_TAPS[e]
                                    )
    kernel = np.zeros((5, 5, 67, 12), np.float64)
    for sy in range(3):
        for sx in range(3):
            for ty in range(3):
                for tx in range(3):
                    kernel[sy + ty, sx + tx] += w[sy, sx].astype(np.float64) @ halve[ty, tx]
    return kernel.astype(np.float32), (b.astype(np.float64) @ halve.sum(axis=(0, 1))).astype(np.float32)


def esrgan_module(layers, tile: int, tail=None):
    """The network for [tile] px tiles. [tail] (features kernel, bias, input kernel) replaces the end made from the
    last convolution (the 8-bit model's, fine-tuned by qat.py)."""
    import tensorflow as tf

    def const(value):
        return tf.constant(np.asarray(value, np.float32))

    last = max(i for i, layer in enumerate(layers) if layer[0] == "conv")
    if tail is None:
        tail_kernel, tail_bias = esrgan_tail(layers[last][1], layers[last][2])
        feature_kernel, image_kernel = tail_kernel[:, :, :64], tail_kernel[:, :, 64:]
    else:
        feature_kernel, tail_bias, image_kernel = tail

    class Module(tf.Module):
        @tf.function(input_signature=[tf.TensorSpec([1, tile, tile, 3], tf.float32)])
        def upscale(self, image):
            x = image
            for index, layer in enumerate(layers):
                if index == last:
                    # The features and the input through the tail separately, then added: in 8 bits a concatenation
                    # would put the input on the features' much coarser scale
                    x = tf.nn.bias_add(tf.nn.conv2d(x, const(feature_kernel), 1, "SAME"), const(tail_bias))
                    x = x + tf.nn.conv2d(image, const(image_kernel), 1, "SAME")
                elif layer[0] == "conv":
                    w = const(layer[1].transpose(2, 3, 1, 0))
                    x = tf.nn.bias_add(tf.nn.conv2d(x, w, 1, "SAME"), const(layer[2]))
                else:
                    # PReLU without NEG (fuse_prelu can make it one op afterwards)
                    positive = tf.nn.relu(x)
                    x = positive + const(layer[1]) * (x - positive)
            return {"output": x}

    return Module()


def body_conv(x: np.ndarray, weight: np.ndarray, bias: np.ndarray) -> np.ndarray:
    """A 3x3 convolution with zeros around, PyTorch's weight layout [out, in, k, k], in NumPy."""
    k = weight.shape[2]
    r = k // 2
    height, width, _ = x.shape
    padded = np.pad(x, ((r, r), (r, r), (0, 0)))
    out = np.zeros((height, width, weight.shape[0]), np.float32) + bias
    for ky in range(k):
        for kx in range(k):
            out += padded[ky:ky + height, kx:kx + width] @ weight[:, :, ky, kx].T
    return out


def body_activations(layers, images):
    """Each body layer's output (every convolution but the last, and each PReLU) over [images], as samples."""
    last = max(i for i, layer in enumerate(layers) if layer[0] == "conv")
    samples = {}
    for image in images:
        x = image
        for index, layer in enumerate(layers[:last]):
            if layer[0] == "conv":
                x = body_conv(x, layer[1], layer[2])
            else:
                x = np.where(x > 0, x, x * layer[1])
            samples.setdefault(index, []).append(x)
    return samples


def equalize(layers, images, alpha: float = 0.5, cap: float = 64.0):
    """Evens out the channels' ranges for 8 bits, which keep one range per tensor: each body convolution's output
    channel is scaled up by s (its weights and bias), and the next convolution reads it divided by s. PReLU passes
    a scale through unchanged (PReLU(s x) = s PReLU(x) for s > 0), so the network computes exactly the same. s is
    (largest channel's range / this channel's) ** alpha: channels with small ranges get more of the 8 bits, and
    alpha < 1 keeps the next convolution's weights for them from becoming too small for their own 8 bits."""
    layers = [list(layer) for layer in layers]
    convs = [i for i, layer in enumerate(layers) if layer[0] == "conv"]
    samples = body_activations(layers, images)
    for current, following in zip(convs, convs[1:]):
        extent = np.max([np.abs(x).reshape(-1, x.shape[2]).max(0) for x in samples[current]], axis=0)
        extent = np.maximum(extent, 1e-6)
        scale = np.clip((extent.max() / extent) ** alpha, 1.0, cap).astype(np.float32)
        layers[current][1] = layers[current][1] * scale[:, None, None, None]
        layers[current][2] = layers[current][2] * scale
        layers[following][1] = layers[following][1] / scale[None, :, None, None]
    return [tuple(layer) for layer in layers]


def clipped_ranges(layers, images, percentile: float = 99.99):
    """Each body layer's output range for 8 bits, leaving out the rarest (100 - percentile)% at each end: the min to
    max TFLite's calibrator takes spends most of the 256 steps on a few extreme values."""
    ranges = []
    for index, outputs in sorted(body_activations(layers, images).items()):
        values = np.concatenate([x.ravel() for x in outputs])
        ranges.append((index, float(np.percentile(values, 100 - percentile)), float(np.percentile(values, percentile))))
    return ranges


# The 8-bit ranges of the network's end, of values where 1 is white: the features' part (the correction), the input's
# own part, and their sum. Left to TFLite's calibrator these spanned -1.33 to 1.28, -0.21 to 1.21 and -0.58 to 1.32,
# so a page's colours came in steps of 1.9 levels and the correction in steps of 2.6: bands and tints in dark, nearly
# flat shading. Here the sum has a step for each level, and what's cut off is past white or black, or rare (1 value in
# 1000, on hard edges). With 8 bits simulated: 43.5 dB against 42.4 over 13 tiles, 47.6 against 45.7 on a sky, the
# same on high-contrast ones; +-0.5 loses 4 dB on those.
TAIL_FEATURES = (-0.65, 0.65)
TAIL_IMAGE = (-0.06, 1.06)


def set_tail_ranges(path: Path) -> None:
    """Rewrites the 8-bit ranges after the last convolutions of the model at [path]: the ADD's two inputs
    (TAIL_FEATURES, TAIL_IMAGE; which is which goes by the channels its convolution reads, 64 or 3), and the ADD's
    output with the bytes made of it (0 to 1). None of them feeds a convolution, so no bias depends on them."""
    from tensorflow.lite.python import schema_py_generated as schema
    from tensorflow.lite.tools import flatbuffer_utils

    model = flatbuffer_utils.read_model(str(path))
    graph = model.subgraphs[0]
    codes = [max(code.builtinCode, code.deprecatedBuiltinCode) for code in model.operatorCodes]
    ops = schema.BuiltinOperator
    producer = {int(t): op for op in graph.operators for t in op.outputs}

    def write(index: int, low: float, high: float) -> None:
        tensor = graph.tensors[index]
        scale = (high - low) / 255
        lowest = {schema.TensorType.INT8: -128, schema.TensorType.UINT8: 0}[tensor.type]
        tensor.quantization.scale = [scale]
        tensor.quantization.zeroPoint = [int(round(lowest - low / scale))]
        tensor.quantization.min = None
        tensor.quantization.max = None

    last = producer[int(graph.outputs[0])]
    if codes[last.opcodeIndex] != ops.QUANTIZE:
        raise RuntimeError("The 8-bit model's output isn't made by a QUANTIZE")
    add = producer[int(last.inputs[0])]
    if codes[add.opcodeIndex] != ops.ADD:
        raise RuntimeError("The 8-bit model doesn't end in an ADD")
    write(int(graph.outputs[0]), 0.0, 1.0)
    write(int(add.outputs[0]), 0.0, 1.0)
    found = set()
    for t in add.inputs:
        conv = producer[int(t)]
        channels = int(graph.tensors[int(conv.inputs[0])].shape[3])
        write(int(t), *{64: TAIL_FEATURES, 3: TAIL_IMAGE}[channels])
        found.add(channels)
    if found != {3, 64}:
        raise RuntimeError(f"The 8-bit model's ADD reads {found}")
    flatbuffer_utils.write_model(model, str(path))


def set_ranges(path: Path, ranges) -> None:
    """Rewrites the 8-bit ranges of Real-ESRGAN's body (each CONV_2D read by a PRELU, and each PRELU) in the model at
    [path] to [ranges] (from clipped_ranges, in order), and the biases of the convolutions reading them (an int8
    convolution's bias is stored in steps of its input's scale times its weights')."""
    from tensorflow.lite.python import schema_py_generated as schema
    from tensorflow.lite.tools import flatbuffer_utils

    model = flatbuffer_utils.read_model(str(path))
    graph = model.subgraphs[0]
    codes = [max(code.builtinCode, code.deprecatedBuiltinCode) for code in model.operatorCodes]
    ops = schema.BuiltinOperator
    producer = {int(t): op for op in graph.operators for t in op.outputs}
    readers = {}
    for op in graph.operators:
        for t in op.inputs:
            readers.setdefault(int(t), []).append(op)

    def made_by(tensor, code):
        return tensor in producer and codes[producer[tensor].opcodeIndex] == code

    # The body, in order: from the PRELU after the first convolution (which reads the input, not a PRELU), along
    # PRELU -> CONV_2D -> PRELU
    body = [op for op in graph.operators
            if codes[op.opcodeIndex] == ops.PRELU and made_by(int(op.inputs[0]), ops.CONV_2D)]
    starts = [op for op in body if not made_by(int(producer[int(op.inputs[0])].inputs[0]), ops.PRELU)]
    if len(starts) != 1:
        raise RuntimeError(f"Found {len(starts)} starts of the body")
    first = starts[0]
    tensors = []
    prelu = first
    while prelu is not None:
        tensors += [int(prelu.inputs[0]), int(prelu.outputs[0])]
        following = [op for op in readers.get(int(prelu.outputs[0]), []) if codes[op.opcodeIndex] == ops.CONV_2D]
        prelu = None
        if len(following) == 1:
            nxt = [op for op in readers.get(int(following[0].outputs[0]), []) if codes[op.opcodeIndex] == ops.PRELU]
            prelu = nxt[0] if len(nxt) == 1 else None
    if len(tensors) != len(ranges):
        raise RuntimeError(f"Found {len(tensors)} body tensors for {len(ranges)} ranges")

    changed = {}
    for tensor_index, (_, low, high) in zip(tensors, ranges):
        low, high = min(low, 0.0), max(high, 0.0)
        scale = (high - low) / 255.0
        zero = int(np.clip(np.round(-128 - low / scale), -128, 127))
        quantization = graph.tensors[tensor_index].quantization
        changed[tensor_index] = (float(quantization.scale[0]), scale)
        quantization.scale = [scale]
        quantization.zeroPoint = [zero]
        quantization.min = None
        quantization.max = None

    for op in graph.operators:
        if codes[op.opcodeIndex] != ops.CONV_2D or int(op.inputs[0]) not in changed or len(op.inputs) < 3:
            continue
        old_input, new_input = changed[int(op.inputs[0])]
        bias = graph.tensors[int(op.inputs[2])]
        buffer = model.buffers[bias.buffer]
        values = np.frombuffer(np.asarray(buffer.data, np.uint8).tobytes(), np.int32).astype(np.float64)
        old_scales = np.asarray(bias.quantization.scale, np.float64)
        new_scales = old_scales / old_input * new_input
        requantized = np.clip(np.round(values * old_scales / new_scales), -2 ** 31, 2 ** 31 - 1).astype("<i4")
        buffer.data = np.frombuffer(requantized.tobytes(), np.uint8)
        bias.quantization.scale = list(new_scales)
    flatbuffer_utils.write_model(model, str(path))


def esrgan_numpy(layers, image: np.ndarray) -> np.ndarray:
    """The network in NumPy, written from ncnn's layer list (PyTorch's pixel shuffle order), as a third opinion."""
    def conv(x, weight, bias):
        k = weight.shape[2]
        r = k // 2
        height, width, _ = x.shape
        padded = np.pad(x, ((r, r), (r, r), (0, 0)))
        out = np.zeros((height, width, weight.shape[0]), np.float32) + bias
        for ky in range(k):
            for kx in range(k):
                out += padded[ky:ky + height, kx:kx + width] @ weight[:, :, ky, kx].T
        return out

    x = image
    for layer in layers:
        if layer[0] == "conv":
            x = conv(x, layer[1], layer[2])
        else:
            x = np.where(x > 0, x, x * layer[1])
    height, width, _ = x.shape
    shuffled = np.zeros((height * 4, width * 4, 3), np.float32)
    for c in range(3):
        for i in range(4):
            for j in range(4):
                shuffled[i::4, j::4, c] = x[:, :, c * 16 + i * 4 + j]
    shuffled += np.repeat(np.repeat(image, 4, axis=0), 4, axis=1)
    # ncnn's bicubic halving: each output pixel from 4 input pixels per axis, edges clamped
    taps = np.array([-0.09375, 0.59375, 0.59375, -0.09375], np.float32)
    big_h, big_w, _ = shuffled.shape
    row_index = np.clip(np.arange(big_h // 2)[:, None] * 2 + np.arange(-1, 3)[None, :], 0, big_h - 1)
    col_index = np.clip(np.arange(big_w // 2)[:, None] * 2 + np.arange(-1, 3)[None, :], 0, big_w - 1)
    rows = np.einsum("k,ykxc->yxc", taps, shuffled[row_index])
    return np.einsum("k,yxkc->yxc", taps, rows[:, col_index])


def esrgan_reference(param_path: Path, bin_path: Path, image: np.ndarray) -> np.ndarray:
    import ncnn

    net = ncnn.Net()
    net.opt.use_vulkan_compute = False
    net.opt.use_fp16_storage = False
    net.opt.use_fp16_arithmetic = False
    net.opt.use_fp16_packed = False
    if net.load_param(str(param_path)) != 0 or net.load_model(str(bin_path)) != 0:
        raise RuntimeError("ncnn couldn't load the model")
    extractor = net.create_extractor()
    # As the app's GPU path feeds it: RGB bytes scaled to 0..1
    pixels = np.ascontiguousarray(np.round(image * 255).astype(np.uint8))
    mat = ncnn.Mat.from_pixels(pixels, ncnn.Mat.PixelType.PIXEL_RGB, image.shape[1], image.shape[0])
    mat.substract_mean_normalize([], [1 / 255.0] * 3)
    extractor.input("data", mat)
    result, output = extractor.extract("output")
    if result != 0:
        raise RuntimeError("ncnn failed")
    out = np.array(output)
    print(f"  ncnn output {out.shape}, from {out.min():.3f} to {out.max():.3f}, mean {out.mean():.3f}")
    return out.transpose(1, 2, 0)


# ------------------------------------------------------------------------------------------------ Anime4K

NUMBER = r"[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?"


def parse_anime4k(text: str):
    """The shader's passes: {desc, binds, save, inputs: {go: (texture, transform)}, terms, bias, outputs}."""
    passes = []
    current = None
    in_header = False
    for line in text.splitlines():
        stripped = line.strip()
        if stripped.startswith("//!"):
            if not in_header:
                current = {"desc": "", "binds": [], "save": "MAIN", "body": []}
                passes.append(current)
                in_header = True
            key, _, value = stripped[3:].partition(" ")
            value = value.strip()
            if key == "DESC":
                current["desc"] = value
            elif key == "BIND":
                current["binds"].append(value)
            elif key == "SAVE":
                current["save"] = value
            continue
        in_header = False
        if current is not None:
            current["body"].append(line)

    for shader_pass in passes:
        body = "\n".join(shader_pass.pop("body"))
        if "Depth-to-Space" in shader_pass["desc"]:
            channels = re.findall(r"float\s+c(\d)\s*=\s*(\w+)_tex\(", body)
            shader_pass["depth_to_space"] = [name for _, name in sorted(channels)]
            if len(shader_pass["depth_to_space"]) != 3 or "MAIN_tex(MAIN_pos)" not in body.replace(" ", ""):
                raise RuntimeError(f"Unexpected depth-to-space pass: {shader_pass['desc']}")
            continue
        # Inputs: macros reading a texture at an offset (go_0(x_off, y_off)) or at this pixel (g_0), as it is or
        # through max(x, 0) / max(-x, 0)
        inputs = {}
        for name, _, expression in re.findall(r"#define\s+(\w+)(\(x_off,\s*y_off\))?\s+(.*)", body):
            texture = re.search(r"(\w+?)_tex(?:Off)?\(", expression)
            if texture is None:
                continue
            compact = expression.replace(" ", "")
            if compact.startswith("(max(-("):
                transform = "negative"
            elif compact.startswith("(max(("):
                transform = "positive"
            elif compact.startswith("(" + texture.group(1) + "_tex"):
                transform = "none"
            else:
                raise RuntimeError(f"Unexpected input {expression}")
            inputs[name] = (texture.group(1), transform)
        terms = []
        for matrix, name, dx, dy in re.findall(
            r"mat4\(([^)]*)\)\s*\*\s*(\w+)(?:\(\s*(" + NUMBER + r")\s*,\s*(" + NUMBER + r")\s*\))?", body,
        ):
            if name not in inputs:
                raise RuntimeError(f"Pass {shader_pass['desc']}: unknown input {name}")
            values = [float(v) for v in matrix.split(",")]
            if len(values) != 16:
                raise RuntimeError("A mat4 without 16 numbers")
            # GLSL matrices are column-major: column j is input channel j, row i output channel i
            weight = np.array(values, np.float32).reshape(4, 4).T
            terms.append((name, int(round(float(dx or 0))), int(round(float(dy or 0))), weight))
        if len(terms) != body.count("mat4(") or not terms:
            sample = "\n".join(body.splitlines()[:14])
            raise RuntimeError(
                f"Pass {shader_pass['desc']}: read {len(terms)} of {body.count('mat4(')} terms. It starts:\n{sample}",
            )
        inputs = {name: value for name, value in inputs.items() if any(t[0] == name for t in terms)}
        biases = re.findall(r"result\s*\+=\s*vec4\(([^)]*)\)", body)
        if len(biases) != 1:
            raise RuntimeError(f"Pass {shader_pass['desc']}: {len(biases)} biases")
        shader_pass["inputs"] = inputs
        shader_pass["terms"] = terms
        shader_pass["bias"] = np.array([float(v) for v in biases[0].split(",")], np.float32)
    if "depth_to_space" not in passes[-1]:
        raise RuntimeError("The last pass isn't the depth-to-space")
    return passes


def bilinear_up2_kernel():
    """A 3x3 convolution giving the 4 phases of a 2x bilinear upscale (pixel centres), for depth-to-space."""
    phase = {0: np.array([0.25, 0.75, 0.0], np.float32), 1: np.array([0.0, 0.75, 0.25], np.float32)}
    kernel = np.zeros((3, 3, 3, 12), np.float32)
    for i in range(2):
        for j in range(2):
            for c in range(3):
                kernel[:, :, c, (i * 2 + j) * 3 + c] = np.outer(phase[i], phase[j])
    return kernel


def anime4k_module(passes, tile: int):
    import tensorflow as tf

    def const(value):
        return tf.constant(np.asarray(value, np.float32))

    class Module(tf.Module):
        @tf.function(input_signature=[tf.TensorSpec([1, tile, tile, 3], tf.float32)])
        def upscale(self, image):
            textures = {"MAIN": image}
            for shader_pass in passes:
                if "depth_to_space" in shader_pass:
                    # One convolution gives the 12 sub-pixel channels: each colour's 4 from its texture plus the 4
                    # phases of the input's bilinear 2x
                    sources = [textures[name] for name in shader_pass["depth_to_space"]] + [image]
                    x = tf.nn.conv2d(tf.concat(sources, axis=3), const(final_kernel()), 1, "SAME")
                    return {"output": tf.nn.bias_add(x, const(np.zeros(12)))}
                kernel, bias, gos = conv_weights(shader_pass)
                features = []
                for go in gos:
                    texture, transform = shader_pass["inputs"][go]
                    t = textures[texture]
                    if transform == "positive":
                        t = tf.nn.relu(t)
                    elif transform == "negative":
                        # max(-t, 0) without NEG
                        t = tf.nn.relu(t) - t
                    features.append(t)
                x = features[0] if len(features) == 1 else tf.concat(features, axis=3)
                textures[shader_pass["save"]] = tf.nn.bias_add(tf.nn.conv2d(x, const(kernel), 1, "SAME"), const(bias))
            raise RuntimeError("No depth-to-space pass")

    return Module()


def final_kernel() -> np.ndarray:
    """Anime4K's last step before depth-to-space, as a 3x3 convolution over [texture 0, 1, 2, image] (15
    channels) giving 12 in TensorFlow's order: channel (i * 2 + j) * 3 + k is colour k's sub-pixel (i, j), channel
    i * 2 + j of texture k (the shader's [i0.y * 2 + i0.x]), plus that phase of the image's bilinear 2x."""
    kernel = np.zeros((3, 3, 15, 12), np.float32)
    for i in range(2):
        for j in range(2):
            for k in range(3):
                kernel[1, 1, 4 * k + i * 2 + j, (i * 2 + j) * 3 + k] = 1.0
    kernel[:, :, 12:, :] = bilinear_up2_kernel()
    return kernel


def conv_weights(shader_pass):
    """The pass as one convolution: kernel [k, k, inputs, 4], bias [4], and the inputs (go names) in order."""
    gos = sorted(shader_pass["inputs"], key=lambda g: (g.rstrip("0123456789"), int(re.sub(r"\D", "", g) or 0)))
    channels = {}
    start = 0
    for go in gos:
        texture, _ = shader_pass["inputs"][go]
        # The input image has no alpha channel here; it's always 1, so its weights go into the bias
        size = 3 if texture == "MAIN" else 4
        channels[go] = (start, size)
        start += size
    radius = max(max(abs(dx), abs(dy)) for _, dx, dy, _ in shader_pass["terms"])
    k = 2 * radius + 1
    kernel = np.zeros((k, k, start, 4), np.float32)
    bias = shader_pass["bias"].copy()
    for go, dx, dy, weight in shader_pass["terms"]:
        first, size = channels[go]
        # Offsets: +x is the next column, +y the next row (rows run down the image, as the app uploads them)
        kernel[dy + radius, dx + radius, first:first + size, :] += weight[:, :size].T
        if size == 3:
            bias += weight[:, 3]
    return kernel, bias, gos


def anime4k_reference(passes, image: np.ndarray) -> np.ndarray:
    """The shader's passes in NumPy, sampling as the GPU does (edges clamped), on an H x W x 3 image."""
    height, width, _ = image.shape
    textures = {"MAIN": np.concatenate([image, np.ones((height, width, 1), np.float32)], axis=2)}

    def shifted(t, dx, dy):
        rows = np.clip(np.arange(height) + dy, 0, height - 1)
        cols = np.clip(np.arange(width) + dx, 0, width - 1)
        return t[rows][:, cols]

    for shader_pass in passes:
        if "depth_to_space" in shader_pass:
            out = np.zeros((height * 2, width * 2, 3), np.float32)
            for c, name in enumerate(shader_pass["depth_to_space"]):
                t = textures[name]
                for i in range(2):
                    for j in range(2):
                        out[i::2, j::2, c] = t[:, :, i * 2 + j]
            # Bilinear 2x with clamped edges
            ys = (np.arange(height * 2) + 0.5) / 2 - 0.5
            xs = (np.arange(width * 2) + 0.5) / 2 - 0.5
            y0 = np.floor(ys).astype(int)
            x0 = np.floor(xs).astype(int)
            fy = (ys - y0)[:, None, None]
            fx = (xs - x0)[None, :, None]
            yc0, yc1 = np.clip(y0, 0, height - 1), np.clip(y0 + 1, 0, height - 1)
            xc0, xc1 = np.clip(x0, 0, width - 1), np.clip(x0 + 1, 0, width - 1)
            top = image[yc0][:, xc0] * (1 - fx) + image[yc0][:, xc1] * fx
            bottom = image[yc1][:, xc0] * (1 - fx) + image[yc1][:, xc1] * fx
            return out + top * (1 - fy) + bottom * fy
        result = np.zeros((height, width, 4), np.float32) + shader_pass["bias"]
        for go, dx, dy, weight in shader_pass["terms"]:
            texture, transform = shader_pass["inputs"][go]
            t = shifted(textures[texture], dx, dy)
            if transform == "positive":
                t = np.maximum(t, 0)
            elif transform == "negative":
                t = np.maximum(-t, 0)
            result += t @ weight.T
        textures[shader_pass["save"]] = result
    raise RuntimeError("No depth-to-space pass")


# ------------------------------------------------------------------------------------------------ Common

def convert(module, target: Path) -> None:
    import tensorflow as tf

    converter = tf.lite.TFLiteConverter.from_concrete_functions(
        [module.upscale.get_concrete_function()], module,
    )
    target.write_bytes(converter.convert())


def fuse_prelu(source: Path, target: Path) -> int:
    """Copies the model with each relu(x) + a * (x - relu(x)) (RELU, SUB, MUL by a constant, ADD, nothing else
    reading their results) replaced by one PRELU op; how many were replaced."""
    from tensorflow.lite.python import schema_py_generated as schema
    from tensorflow.lite.tools import flatbuffer_utils

    model = flatbuffer_utils.read_model(str(source))
    graph = model.subgraphs[0]
    codes = [max(code.builtinCode, code.deprecatedBuiltinCode) for code in model.operatorCodes]
    ops = schema.BuiltinOperator

    def kind(op):
        return codes[op.opcodeIndex]

    def plain(op):
        options = op.builtinOptions
        return options is None or getattr(options, "fusedActivationFunction", 0) == 0

    def constant(tensor):
        buffer = model.buffers[graph.tensors[tensor].buffer]
        return buffer.data is not None and len(buffer.data) > 0

    readers = {}
    for op in graph.operators:
        for tensor in op.inputs:
            readers.setdefault(int(tensor), []).append(op)
    outputs = {int(t) for t in graph.outputs}

    def only_reader(tensor):
        found = readers.get(tensor, [])
        return found[0] if len(found) == 1 and tensor not in outputs else None

    prelu_code = None
    replaced = {}
    removed = set()
    for relu in graph.operators:
        if kind(relu) != ops.RELU:
            continue
        x, positive = int(relu.inputs[0]), int(relu.outputs[0])
        users = readers.get(positive, [])
        sub = next((op for op in users if kind(op) == ops.SUB), None)
        add = next((op for op in users if kind(op) == ops.ADD), None)
        if len(users) != 2 or positive in outputs or sub is None or add is None:
            continue
        if [int(t) for t in sub.inputs] != [x, positive] or not plain(sub):
            continue
        mul = only_reader(int(sub.outputs[0]))
        if mul is None or kind(mul) != ops.MUL or not plain(mul):
            continue
        alpha = [int(t) for t in mul.inputs if int(t) != int(sub.outputs[0])]
        if len(alpha) != 1 or not constant(alpha[0]):
            continue
        if not plain(add) or sorted(int(t) for t in add.inputs) != sorted([positive, int(mul.outputs[0])]):
            continue
        if prelu_code is None:
            code = schema.OperatorCodeT()
            code.builtinCode = ops.PRELU
            code.deprecatedBuiltinCode = ops.PRELU
            code.version = 1
            model.operatorCodes.append(code)
            prelu_code = len(model.operatorCodes) - 1
        alpha_tensor = graph.tensors[alpha[0]]
        alpha_tensor.shape = [1, 1, int(np.prod(alpha_tensor.shape))]
        prelu = schema.OperatorT()
        prelu.opcodeIndex = prelu_code
        prelu.inputs = [x, alpha[0]]
        prelu.outputs = [int(add.outputs[0])]
        replaced[id(add)] = prelu
        removed.update({id(relu), id(sub), id(mul)})
    graph.operators = [replaced.get(id(op), op) for op in graph.operators if id(op) not in removed]

    # Drop what's no longer used: operator codes (TFLite's calibrator only knows the ops in use, and won't read a
    # model listing others) and tensors, renumbering everything that points at them
    used_codes = sorted({op.opcodeIndex for op in graph.operators})
    code_index = {old: new for new, old in enumerate(used_codes)}
    model.operatorCodes = [model.operatorCodes[i] for i in used_codes]
    for op in graph.operators:
        op.opcodeIndex = code_index[op.opcodeIndex]
    kept = {int(t) for op in graph.operators for t in list(op.inputs) + list(op.outputs) if int(t) >= 0}
    kept |= {int(t) for t in graph.inputs} | {int(t) for t in graph.outputs}
    tensor_index = {old: new for new, old in enumerate(sorted(kept))}
    graph.tensors = [graph.tensors[i] for i in sorted(kept)]

    def renumber(tensors):
        return [tensor_index[int(t)] if int(t) >= 0 else -1 for t in tensors]

    for op in graph.operators:
        op.inputs = renumber(op.inputs)
        op.outputs = renumber(op.outputs)
        if op.intermediates is not None and len(op.intermediates):
            op.intermediates = renumber(op.intermediates)
    graph.inputs = renumber(graph.inputs)
    graph.outputs = renumber(graph.outputs)
    for signature in model.signatureDefs or []:
        for mapping in list(signature.inputs or []) + list(signature.outputs or []):
            mapping.tensorIndex = tensor_index[int(mapping.tensorIndex)]
    flatbuffer_utils.write_model(model, str(target))
    return len(replaced)


def calibration_images(size: int, count: int = 16):  # noqa: C901 - one kind of tile per branch
    """Tiles like pages, for 8-bit calibration: line art, screentone, text-like strokes on white, soft shading."""
    rng = np.random.default_rng(1234)
    y, x = np.mgrid[0:size, 0:size].astype(np.float32) / size
    for index in range(count):
        kind = index % 4
        if kind == 0:
            image = test_image(100 + index, size)
        elif kind == 1:
            # Screentone dots under a few dark strokes
            period = rng.uniform(4, 9)
            tone = (np.sin(x * size * 2 * np.pi / period) * np.sin(y * size * 2 * np.pi / period) > rng.uniform(-.3, .5))
            image = np.where(tone[..., None], 0.15, 0.95) * np.ones(3, np.float32)
        elif kind == 2:
            # Black strokes on white, like lettering
            image = np.ones((size, size, 3), np.float32)
            for _ in range(60):
                x0, y0 = rng.integers(0, size, 2)
                length, angle, width = rng.integers(6, 30), rng.uniform(0, np.pi), rng.integers(1, 4)
                for t in range(length):
                    px = int(x0 + t * np.cos(angle))
                    py = int(y0 + t * np.sin(angle))
                    image[max(py, 0):py + width, max(px, 0):px + width] = 0.0
        else:
            # Soft coloured shading with outlines
            colour = rng.uniform(0.2, 0.9, 3)
            image = (colour * (0.6 + 0.4 * np.cos(3 * x + 2 * y + rng.uniform(0, 6)))[..., None]).astype(np.float32)
            for _ in range(6):
                cx, cy, r = rng.uniform(0, 1, 3)
                image[np.abs(np.hypot(x - cx, y - cy) - r * 0.4) < 0.008] = 0.02
        image = np.clip(image + rng.normal(0, 0.01, image.shape), 0, 1)
        yield (np.round(image * 255) / 255).astype(np.float32)


def quantize(source: Path, target: Path, tile: int, bits: int) -> None:
    """[source] (float) in integers, calibrated on line-art-like tiles: int8 weights, and int8 activations with
    bytes in and out ([bits] 8) or int16 activations with floats in and out ([bits] 16)."""
    from tensorflow.lite.python.optimize import calibrator
    from tensorflow.python.framework import dtypes

    def dataset():
        for image in calibration_images(tile):
            yield [image[None]]

    model = calibrator.Calibrator(source.read_bytes())
    if bits == 8:
        quantized = model.calibrate_and_quantize(dataset, dtypes.uint8, dtypes.uint8, False, dtypes.int8)
    else:
        quantized = model.calibrate_and_quantize(dataset, dtypes.float32, dtypes.float32, False, dtypes.int16,
                                                 dtypes.int64)
    target.write_bytes(quantized)


def model_ops(path: Path) -> set[str]:
    import tensorflow as tf

    interpreter = tf.lite.Interpreter(model_path=str(path))
    return {op["op_name"] for op in interpreter._get_ops_details()} - {"DELEGATE"}


def run_tflite(path: Path, image: np.ndarray) -> np.ndarray:
    """The model's 2x upscale of [image] (its sub-pixels spread out), after checking its shapes and ops."""
    import tensorflow as tf

    tile = image.shape[0]
    interpreter = tf.lite.Interpreter(model_path=str(path))
    interpreter.allocate_tensors()
    inp = interpreter.get_input_details()[0]
    out = interpreter.get_output_details()[0]
    if list(inp["shape"]) != [1, tile, tile, 3] or list(out["shape"]) != [1, tile, tile, SCALE * SCALE * 3]:
        raise RuntimeError(f"Unexpected shapes {inp['shape']} -> {out['shape']}")
    data = image[None].astype(np.float32)
    if inp["dtype"] != np.float32:
        scale, zero = inp["quantization"]
        info = np.iinfo(inp["dtype"])
        data = np.clip(np.round(data / scale + zero), info.min, info.max).astype(inp["dtype"])
        print(f"  input: {inp['dtype'].__name__}, scale {scale:.6f} (1/255 is {1 / 255:.6f}), zero point {zero}")
    interpreter.set_tensor(inp["index"], data)
    interpreter.invoke()
    ops = sorted(model_ops(path))
    print(f"  {path.name}: ops {', '.join(ops)}")
    unsupported = set(ops) - NPU_OPS
    if unsupported:
        raise RuntimeError(f"Ops MediaTek's NPU doesn't take: {', '.join(sorted(unsupported))}")
    result = interpreter.get_tensor(out["index"])[0]
    if out["dtype"] != np.float32:
        scale, zero = out["quantization"]
        print(f"  output: {out['dtype'].__name__}, scale {scale:.6f}, zero point {zero}")
        result = (result.astype(np.float32) - zero) * scale
    return depth_to_space_numpy(result, SCALE)


def test_image(seed: int, size: int = TILE) -> np.ndarray:
    """Something like line art: flat colours, hard dark lines, a gradient and some noise."""
    rng = np.random.default_rng(seed)
    # (quantised to bytes at the end, as pages are)
    y, x = np.mgrid[0:size, 0:size].astype(np.float32) / size
    image = np.stack([0.6 + 0.3 * x, 0.5 + 0.2 * y, 0.7 - 0.2 * x * y], axis=2)
    for _ in range(12):
        cx, cy, r = rng.uniform(0, 1, 3)
        ring = np.abs(np.hypot(x - cx, y - cy) - r * 0.4) < 0.006
        image[ring] = 0.05
    image += rng.normal(0, 0.01, image.shape)
    return (np.round(np.clip(image, 0, 1) * 255) / 255).astype(np.float32)


def bilinear_up2(image: np.ndarray) -> np.ndarray:
    """A plain 2x bilinear upscale, to see whether a result is at least near the picture."""
    height, width, _ = image.shape
    ys = np.clip((np.arange(height * 2) + 0.5) / 2 - 0.5, 0, height - 1)
    xs = np.clip((np.arange(width * 2) + 0.5) / 2 - 0.5, 0, width - 1)
    y0 = np.floor(ys).astype(int)
    x0 = np.floor(xs).astype(int)
    y1 = np.minimum(y0 + 1, height - 1)
    x1 = np.minimum(x0 + 1, width - 1)
    fy = (ys - y0)[:, None, None]
    fx = (xs - x0)[None, :, None]
    top = image[y0][:, x0] * (1 - fx) + image[y0][:, x1] * fx
    bottom = image[y1][:, x0] * (1 - fx) + image[y1][:, x1] * fx
    return top * (1 - fy) + bottom * fy


def compare(
    name: str, got: np.ndarray, want: np.ndarray, image: np.ndarray, border: int, limit: float, mean_limit: float = 1.0,
) -> None:
    inner = (slice(border * SCALE, -border * SCALE), slice(border * SCALE, -border * SCALE))
    plain = bilinear_up2(image)[inner]
    got, want = np.clip(got, 0, 1)[inner], np.clip(want, 0, 1)[inner]
    print(f"  result vs plain upscale: {np.abs(got - plain).mean():.5f}; reference vs plain upscale: "
          f"{np.abs(want - plain).mean():.5f}")
    diff = np.abs(got - want)
    psnr = 10 * np.log10(1 / max(float(np.mean(diff ** 2)), 1e-12))
    print(f"  {name}: mean difference {diff.mean():.5f}, largest {diff.max():.5f} (limit {limit}), PSNR {psnr:.1f} dB")
    if diff.max() > limit or diff.mean() > mean_limit:
        raise RuntimeError(f"{name} doesn't match its reference")


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--ncnn-model", type=Path, required=True)
    parser.add_argument("--anime4k", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    manifest = {}
    image = test_image(7)

    failures = []

    print("Real-ESRGAN (animevideov3 x2)")
    param = args.ncnn_model.with_suffix(".param")
    weights = args.ncnn_model.with_suffix(".bin")
    references = {}
    # (tile, key, bits: 0 for floats, or the activations' integer size)
    # (pages use the 8-bit one, and the 16-bit one for tiles of soft shading, where 8 bits show grain)
    for tile, key, bits in ((TILE, "realesrgan-x2", 0), (420, "realesrgan-x2-420", 0),
                            (420, "realesrgan-x2-420-int8", 8), (420, "realesrgan-x2-420-int16", 16)):
        try:
            layers = read_ncnn(param, weights)
            target = args.output / f"{key}.tflite"
            tail = None
            if bits == 8:
                # Channels evened out for 8 bits (computes the same), fine-tuned to give the full-precision result
                # with 8-bit rounding, and clipped ranges written in afterwards
                import qat
                import weights as int8_weights

                small = list(calibration_images(128, 12))
                ranges = None
                trained = Path(__file__).with_name("int8_weights.npz")
                if trained.exists():
                    # Trained further from the weights below: on anime film frames (tools/train/train_anime.py), then
                    # on faint shading, to give the drawing as it was before a site compressed it, not what full
                    # precision makes of the compressed page (tools/train/train_shading.py). Through the app's whole
                    # pipeline, on scenes never trained on, patterns left in flat parts: beside something bright 0.78
                    # levels where they were 0.96 (full precision 0.98), on comic pages 0.90 where they were 1.29.
                    # Ranges as below, unless the file holds its own
                    layers, tail, ranges = int8_weights.load(trained)
                else:
                    equalized = equalize(layers, small)
                    layers, tail = qat.train(equalized, steps=int(os.environ.get("QAT_STEPS", "400")))
                    # (then against the blotches 8 bits leave in dark, near-flat areas)
                    layers, tail = qat.refine(equalized, layers, tail,
                                              steps=int(os.environ.get("QAT_DARK_STEPS", "400")))
            convert(esrgan_module(layers, tile, tail), target)
            prelus = sum(1 for layer in layers if layer[0] == "prelu")
            fused = fuse_prelu(target, target)
            if fused != prelus:
                raise RuntimeError(f"Only {fused} of {prelus} PReLUs could be made one op")
            if bits:
                try:
                    quantize(target, target, tile, bits)
                except Exception as e:  # noqa: BLE001 - PRELU may have no kernel at this size; try it split
                    print(f"  ({bits}-bit with PRELU: {e}; trying PReLU as RELU, SUB, MUL, ADD)")
                    convert(esrgan_module(layers, tile, tail), target)
                    quantize(target, target, tile, bits)
                if bits == 8:
                    # (99.99%: clipping more, 99.9% say, gives finer steps and a cleaner look on soft gradients, but
                    # visible errors on saturated, high-contrast tiles: 38.0 dB against 41.7 on this test tile)
                    set_ranges(target, ranges or clipped_ranges(layers, small))
                    set_tail_ranges(target)
            test = image if tile == TILE else test_image(11, tile)
            result = run_tflite(target, test)
            if tile not in references:
                references[tile] = esrgan_numpy(layers, test)
                if tile == TILE:
                    try:
                        compare("NumPy vs ncnn", references[tile], esrgan_reference(param, weights, test), test, 20,
                                0.03)
                    except Exception as e:  # noqa: BLE001 - ncnn's Python package only as a second check
                        print(f"  (ncnn check: {e})")
            if bits:
                # Integers can't match exactly; they just mustn't be far off (the network adds about 0.02 on
                # average to a plain bilinear upscale of this tile). 8 bits only to see its speed and look on the
                # device, so it's only kept from being broken
                compare(f"LiteRT ({tile} px, {bits}-bit) vs NumPy", result, references[tile], test, 20, 1.0,
                        0.03 if bits == 8 else 0.01)
            else:
                compare(f"LiteRT ({tile} px) vs NumPy", result, references[tile], test, 20, 0.03)
            manifest[key] = {"file": target.name, "sha256": sha256(target), "tile": tile, "scale": SCALE,
                             "padding": 10}
        except Exception as e:  # noqa: BLE001 - each model on its own
            print(f"  FAILED: {e}")
            failures.append(key)

    for kind, shader in (("upscale", "Anime4K_Upscale_CNN_x2_UL.glsl"),
                         ("denoise", "Anime4K_Upscale_Denoise_CNN_x2_UL.glsl")):
        print(f"Anime4K {kind} UL")
        try:
            passes = parse_anime4k((args.anime4k / shader).read_text())
            print(f"  {len(passes)} passes")
            target = args.output / f"anime4k-{kind}-ul.tflite"
            convert(anime4k_module(passes, TILE), target)
            compare("LiteRT vs the shader", run_tflite(target, image), anime4k_reference(passes, image), image, 16,
                    0.03)
            manifest[f"anime4k-{kind}-ul"] = {"file": target.name, "sha256": sha256(target), "tile": TILE,
                                              "scale": SCALE, "padding": 12}
        except Exception as e:  # noqa: BLE001 - each model on its own
            print(f"  FAILED: {e}")
            failures.append(f"anime4k-{kind}-ul")

    if not manifest:
        raise RuntimeError("No model could be made")
    (args.output / "manifest.json").write_text(json.dumps(manifest, indent=2))
    print(json.dumps(manifest, indent=2))
    if failures:
        print(f"Left out: {', '.join(failures)}")


if __name__ == "__main__":
    main()
