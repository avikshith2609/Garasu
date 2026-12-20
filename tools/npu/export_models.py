#!/usr/bin/env python3
"""Build Garasu's NPU upscaling models (LiteRT, for MediaTek's NPU through LiteRT and NeuroPilot).

Each model takes a 256x256 tile, FP32 NHWC RGB from 0 to 1, and returns it at twice the size, 512x512.

- realesrgan-x2: Real-ESRGAN's anime video model, from the same ncnn files the app's GPU path runs
  (realesr-animevideov3-x2: 18 convolutions with PReLU, pixel shuffle x4 plus the input upscaled x4 by
  nearest neighbour, then a bicubic halving). Checked on the CPU against ncnn running those files.
- anime4k-<kind>-ul: Anime4K's Upscale (and Upscale+Denoise) CNN x2 UL shader, with its weights read out of
  the GLSL (every pass is a 3x3 or 1x1 convolution of earlier passes, through max(x, 0) or max(-x, 0), then a
  depth-to-space and the input upscaled by bilinear filtering). Checked on the CPU against a NumPy reading of
  the same passes with the shader's own sampling (clamped edges).

Ops are kept to what MediaTek's NPU compiles (LiteRT's op table, then what NeuroPilot's compiler took on an
MT6991): CONV_2D, CONCATENATION, RELU, ADD, SUB, MUL, RESHAPE, TRANSPOSE. It has no DEPTH_TO_SPACE or NEG, and
rejected TRANSPOSE_CONV and a DEPTHWISE_CONV_2D, so:
- pixel shuffles are a reshape, a transpose and a reshape, and the image upscaled by nearest neighbour or
  bilinear filtering (added to the shuffled pixels) is folded into the convolution just before the shuffle;
- PReLU is relu(x) + a * (x - relu(x)) and max(-x, 0) is relu(x) - x;
- the bicubic halving is an ordinary convolution with fixed weights.

Weights are stored as FP32 constants: FP16 weights come with DEQUANTIZE ops, and the compiler wants constant
weights and biases. A manifest (file, SHA-256, tile, scale, padding) is written for the app.

Usage: export_models.py --ncnn-model <dir>/realesr-animevideov3-x2 --anime4k <dir> --output <dir>
"""
import argparse
import hashlib
import json
import re
import struct
from pathlib import Path

import numpy as np

TILE = 256
SCALE = 2

# What MediaTek's NPU takes, of the ops these models could use (LiteRT's op table)
NPU_OPS = {"ADD", "CONCATENATION", "CONV_2D", "MUL", "RELU", "SUB", "RESHAPE", "TRANSPOSE", "PRELU", "PAD"}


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


def depth_to_space(x, r: int):
    """Depth-to-space (TensorFlow's channel order, (i * r + j) * channels + c) as reshape, transpose, reshape."""
    import tensorflow as tf

    _, height, width, depth = x.shape
    channels = depth // (r * r)
    x = tf.reshape(x, [height, width, r, r * channels])
    x = tf.transpose(x, [0, 2, 1, 3])
    return tf.reshape(x, [1, height * r, width * r, channels])


def depth_to_space_numpy(x: np.ndarray, r: int) -> np.ndarray:
    height, width, depth = x.shape
    channels = depth // (r * r)
    x = x.reshape(height, width, r, r * channels).transpose(0, 2, 1, 3)
    return x.reshape(height * r, width * r, channels)


def esrgan_module(layers):
    import tensorflow as tf

    def const(value):
        return tf.constant(value.astype(np.float32))

    # The last convolution's channels in PyTorch's pixel shuffle order (c, i, j) -> TensorFlow's (i, j, c)
    last = max(i for i, layer in enumerate(layers) if layer[0] == "conv")
    weight, bias = layers[last][1], layers[last][2]
    order = [c * 16 + i * 4 + j for i in range(4) for j in range(4) for c in range(3)]
    weight, bias = weight[order], bias[order]
    # The input upscaled x4 by nearest neighbour is the input added to each of the 16 sub-pixels, so the last
    # convolution also reads the input (3 more channels, centre tap only)
    image_weight = np.zeros((48, 3, 3, 3), np.float32)
    for place in range(16):
        for c in range(3):
            image_weight[place * 3 + c, c, 1, 1] = 1.0
    layers = list(layers)
    layers[last] = ("conv", np.concatenate([weight, image_weight], axis=1), bias)

    # ncnn's bicubic (A = -0.75) at a scale of 0.5 reads 4 pixels at distances 1.5, 0.5, 0.5, 1.5 (each colour
    # on its own, as an ordinary convolution)
    taps = np.array([-0.09375, 0.59375, 0.59375, -0.09375], np.float32)
    halve = np.zeros((4, 4, 3, 3), np.float32)
    for c in range(3):
        halve[:, :, c, c] = np.outer(taps, taps)

    class Module(tf.Module):
        @tf.function(input_signature=[tf.TensorSpec([1, TILE, TILE, 3], tf.float32)])
        def upscale(self, image):
            x = image
            for index, layer in enumerate(layers):
                if index == last:
                    x = tf.concat([x, image], axis=3)
                if layer[0] == "conv":
                    w = const(layer[1].transpose(2, 3, 1, 0))
                    x = tf.nn.bias_add(tf.nn.conv2d(x, w, 1, "SAME"), const(layer[2]))
                else:
                    # PReLU without NEG: relu(x) + a * (x - relu(x))
                    positive = tf.nn.relu(x)
                    x = positive + const(layer[1]) * (x - positive)
            x = depth_to_space(x, 4)
            # SAME pads 1 on each side here (zeros; the tile's border is thrown away)
            x = tf.nn.bias_add(tf.nn.conv2d(x, const(halve), 2, "SAME"), const(np.zeros(3)))
            return {"output": x}

    return Module()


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


def anime4k_module(passes):
    import tensorflow as tf

    def const(value):
        return tf.constant(np.asarray(value, np.float32))

    class Module(tf.Module):
        @tf.function(input_signature=[tf.TensorSpec([1, TILE, TILE, 3], tf.float32)])
        def upscale(self, image):
            textures = {"MAIN": image}
            for shader_pass in passes:
                if "depth_to_space" in shader_pass:
                    # One convolution gives the 12 sub-pixel channels: each colour's 4 from its texture plus the 4
                    # phases of the input's bilinear 2x; then depth-to-space
                    sources = [textures[name] for name in shader_pass["depth_to_space"]] + [image]
                    x = tf.nn.conv2d(tf.concat(sources, axis=3), const(final_kernel()), 1, "SAME")
                    x = tf.nn.bias_add(x, const(np.zeros(12)))
                    return {"output": depth_to_space(x, 2)}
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


def run_tflite(path: Path, image: np.ndarray) -> np.ndarray:
    import tensorflow as tf

    interpreter = tf.lite.Interpreter(model_path=str(path))
    interpreter.allocate_tensors()
    inp = interpreter.get_input_details()[0]
    out = interpreter.get_output_details()[0]
    if list(inp["shape"]) != [1, TILE, TILE, 3] or list(out["shape"]) != [1, TILE * SCALE, TILE * SCALE, 3]:
        raise RuntimeError(f"Unexpected shapes {inp['shape']} -> {out['shape']}")
    interpreter.set_tensor(inp["index"], image[None].astype(np.float32))
    interpreter.invoke()
    ops = sorted({op["op_name"] for op in interpreter._get_ops_details()} - {"DELEGATE"})
    print(f"  {path.name}: ops {', '.join(ops)}")
    unsupported = set(ops) - NPU_OPS
    if unsupported:
        raise RuntimeError(f"Ops MediaTek's NPU doesn't take: {', '.join(sorted(unsupported))}")
    return interpreter.get_tensor(out["index"])[0]


def test_image(seed: int) -> np.ndarray:
    """Something like line art: flat colours, hard dark lines, a gradient and some noise."""
    rng = np.random.default_rng(seed)
    # (quantised to bytes at the end, as pages are)
    y, x = np.mgrid[0:TILE, 0:TILE].astype(np.float32) / TILE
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


def compare(name: str, got: np.ndarray, want: np.ndarray, image: np.ndarray, border: int, limit: float) -> None:
    inner = (slice(border * SCALE, -border * SCALE), slice(border * SCALE, -border * SCALE))
    plain = bilinear_up2(image)[inner]
    got, want = np.clip(got, 0, 1)[inner], np.clip(want, 0, 1)[inner]
    print(f"  result vs plain upscale: {np.abs(got - plain).mean():.5f}; reference vs plain upscale: "
          f"{np.abs(want - plain).mean():.5f}")
    diff = np.abs(got - want)
    print(f"  {name}: mean difference {diff.mean():.5f}, largest {diff.max():.5f} (limit {limit})")
    if diff.max() > limit:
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
    try:
        param = args.ncnn_model.with_suffix(".param")
        weights = args.ncnn_model.with_suffix(".bin")
        target = args.output / "realesrgan-x2.tflite"
        layers = read_ncnn(param, weights)
        convert(esrgan_module(layers), target)
        result = run_tflite(target, image)
        numpy_result = esrgan_numpy(layers, image)
        try:
            compare("NumPy vs ncnn", numpy_result, esrgan_reference(param, weights, image), image, 20, 0.03)
        except Exception as e:  # noqa: BLE001 - ncnn's Python package only as a second check
            print(f"  (ncnn check: {e})")
        compare("LiteRT vs NumPy", result, numpy_result, image, 20, 0.03)
        manifest["realesrgan-x2"] = {"file": target.name, "sha256": sha256(target), "tile": TILE, "scale": SCALE,
                                     "padding": 10}
    except Exception as e:  # noqa: BLE001 - each model on its own
        print(f"  FAILED: {e}")
        failures.append("realesrgan-x2")

    for kind, shader in (("upscale", "Anime4K_Upscale_CNN_x2_UL.glsl"),
                         ("denoise", "Anime4K_Upscale_Denoise_CNN_x2_UL.glsl")):
        print(f"Anime4K {kind} UL")
        try:
            passes = parse_anime4k((args.anime4k / shader).read_text())
            print(f"  {len(passes)} passes")
            target = args.output / f"anime4k-{kind}-ul.tflite"
            convert(anime4k_module(passes), target)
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
