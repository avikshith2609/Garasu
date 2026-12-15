#!/usr/bin/env python3
"""Build the MediaTek NPU model for Garasu's AI sharpening.

Turns the Real-CUGAN 2x conservative model the app already ships (ncnn format, in
app/src/main/assets/realcugan-models) into a fixed-shape FP16 LiteRT model: 256x256 FP32 NHWC RGB
in, 512x512 out. The ncnn weights are loaded into Bilibili's Real-CUGAN network (upcunet_v3.py),
exported to ONNX, translated to TensorFlow and converted. The result is checked on the CPU against
the ONNX model, and a manifest with its SHA-256 is written for the app.

Adapted from Mihon Upscale's tools (github.com/HaoweiLi97/mihon_img_upscale, Apache-2.0):
tools/qnn/export_models.py and tools/mediatek/export_models.py. The NPU itself isn't tested here.

Usage: export_realcugan_tflite.py --realcugan-source upcunet_v3.py --ncnn-model <dir>/up2x-conservative
       --output <dir>
"""
import argparse
import hashlib
import importlib.util
import json
import math
import os
import struct
from pathlib import Path

import numpy as np

MODEL_NAME = "realcugan-se-x2-conservative"
TILE = 256
SCALE = 2
PADDING = 18


def load_ncnn_weights(model, model_prefix: Path) -> None:
    import torch

    weighted_layers = []
    lines = model_prefix.with_suffix(".param").read_text().splitlines()[2:]
    for line in lines:
        fields = line.split()
        layer_type = fields[0]
        if layer_type not in ("Convolution", "Deconvolution", "InnerProduct"):
            continue
        parameter_start = 4 + int(fields[2]) + int(fields[3])
        parameters = {
            int(key): value
            for field in fields[parameter_start:]
            if "=" in field
            for key, value in (field.split("=", 1),)
        }
        weight_key = 2 if layer_type == "InnerProduct" else 6
        bias_key = 1 if layer_type == "InnerProduct" else 5
        weighted_layers.append((layer_type, int(parameters[weight_key]), int(parameters.get(bias_key, "0"))))

    state_items = list(model.state_dict().items())
    if len(state_items) != len(weighted_layers) * 2:
        raise RuntimeError(f"ncnn has {len(weighted_layers)} layers, the network {len(state_items)} tensors")

    loaded = {}
    with model_prefix.with_suffix(".bin").open("rb") as stream:
        for index, (layer_type, weight_count, has_bias) in enumerate(weighted_layers):
            weight_name, weight_template = state_items[index * 2]
            bias_name, bias_template = state_items[index * 2 + 1]
            if not weight_name.endswith(".weight") or not bias_name.endswith(".bias") or not has_bias:
                raise RuntimeError(f"Unexpected layout at ncnn layer {index}: {weight_name}, {bias_name}")
            if weight_template.numel() != weight_count:
                raise RuntimeError(f"{weight_name}: ncnn has {weight_count} weights, the network {weight_template.numel()}")
            tag = stream.read(4)
            if len(tag) != 4 or struct.unpack("<I", tag)[0] != 0x01306B47:
                raise RuntimeError(f"Expected FP16 ncnn weights for {weight_name}")
            weights = np.frombuffer(stream.read(weight_count * 2), dtype="<f2").astype(np.float32)
            if weights.size != weight_count:
                raise RuntimeError(f"Truncated ncnn weights for {weight_name}")
            if layer_type == "Deconvolution":
                shape = tuple(weight_template.shape)
                weights = weights.reshape(shape[1], shape[0], *shape[2:]).transpose(1, 0, 2, 3)
            else:
                weights = weights.reshape(tuple(weight_template.shape))
            biases = np.frombuffer(stream.read(bias_template.numel() * 4), dtype="<f4").copy()
            if biases.size != bias_template.numel():
                raise RuntimeError(f"Truncated ncnn biases for {bias_name}")
            loaded[weight_name] = torch.from_numpy(weights.copy())
            loaded[bias_name] = torch.from_numpy(biases.reshape(tuple(bias_template.shape)))
        if stream.read(1):
            raise RuntimeError("Unexpected trailing data in the ncnn weights")
    model.load_state_dict(loaded, strict=True)


def build_network(source: Path, ncnn_model: Path):
    import torch
    from torch import nn
    from torch.nn import functional

    class FunctionalProxy:
        """Real-CUGAN crops with negative padding; ONNX gets slices instead."""

        def __getattr__(self, name):
            return getattr(functional, name)

        @staticmethod
        def pad(image, padding, *args, **kwargs):
            if len(padding) == 4 and all(value <= 0 for value in padding):
                left, right, top, bottom = padding
                row_end = bottom if bottom < 0 else None
                column_end = right if right < 0 else None
                return image[..., -top:row_end, -left:column_end]
            return functional.pad(image, padding, *args, **kwargs)

    spec = importlib.util.spec_from_file_location("realcugan_upcunet", source)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    module.F = FunctionalProxy()

    class RealCugan2x(nn.Module):
        def __init__(self):
            super().__init__()
            self.model = module.UpCunet2x()
            load_ncnn_weights(self.model, ncnn_model)

        def forward(self, image):
            padded = functional.pad(image, (PADDING, PADDING, PADDING, PADDING), mode="reflect")
            first_pass = self.model.unet1.forward(padded)
            second_pass = self.model.unet2.forward(first_pass, alpha=1)
            first_pass = first_pass[..., 20:-20, 20:-20]
            return torch.clamp(second_pass + first_pass, 0, 1)

    return RealCugan2x().eval()


def export_onnx(network, target: Path) -> None:
    import onnx
    import torch

    sample = torch.zeros((1, 3, TILE, TILE), dtype=torch.float32)
    with torch.inference_mode():
        shape = tuple(network(sample).shape)
    if shape != (1, 3, TILE * SCALE, TILE * SCALE):
        raise RuntimeError(f"Unexpected output shape {shape}")
    torch.onnx.export(
        network,
        sample,
        str(target),
        input_names=["input"],
        output_names=["output"],
        opset_version=17,
        do_constant_folding=True,
        dynamo=False,
    )
    onnx.checker.check_model(onnx.load(str(target)))


def sample_page(seed: int = 7) -> np.ndarray:
    """A manga-like test tile: paper, ink strokes, a screentone patch and a gradient (NCHW, 0..1)."""
    rng = np.random.default_rng(seed)
    y, x = np.mgrid[0:TILE, 0:TILE].astype(np.float32)
    page = np.full((TILE, TILE), 0.96, np.float32)
    tone = (np.sin(x * 1.2) * np.sin(y * 1.2) > 0.2).astype(np.float32)
    page[40:120, 140:230] -= 0.55 * tone[40:120, 140:230]
    page[150:240, 20:120] = 0.25 + 0.6 * (x[150:240, 20:120] - 20) / 100
    for _ in range(24):
        x0, y0, x1, y1 = rng.uniform(0, TILE, 4)
        width = rng.uniform(0.6, 3.0)
        length = max(math.hypot(x1 - x0, y1 - y0), 1.0)
        distance = np.abs((y1 - y0) * x - (x1 - x0) * y + x1 * y0 - y1 * x0) / length
        along = ((x - x0) * (x1 - x0) + (y - y0) * (y1 - y0)) / length**2
        stroke = np.clip(width - distance, 0, 1) * ((along >= 0) & (along <= 1))
        page = np.minimum(page, 1 - stroke * rng.uniform(0.7, 1.0))
    color = np.stack([page, page * 0.97, page * 0.93])
    return np.clip(color, 0, 1)[None].astype(np.float32)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--realcugan-source", type=Path, required=True)
    parser.add_argument("--ncnn-model", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)

    os.environ.setdefault("TF_CPP_MIN_LOG_LEVEL", "3")
    os.environ.setdefault("CUDA_VISIBLE_DEVICES", "-1")

    onnx_path = args.output / f"{MODEL_NAME}.onnx"
    export_onnx(build_network(args.realcugan_source, args.ncnn_model), onnx_path)

    import onnxruntime as ort
    from ai_edge_litert.interpreter import Interpreter
    from onnx_tf_bridge import convert_file

    target = args.output / f"{MODEL_NAME}.tflite"
    convert_file(onnx_path, target)

    x = sample_page()
    interpreter = Interpreter(model_path=str(target), num_threads=4)
    interpreter.allocate_tensors()
    inp = interpreter.get_input_details()
    out = interpreter.get_output_details()
    assert len(inp) == len(out) == 1
    assert inp[0]["shape"].tolist() == [1, TILE, TILE, 3] and inp[0]["dtype"] == np.float32
    assert out[0]["shape"].tolist() == [1, TILE * SCALE, TILE * SCALE, 3] and out[0]["dtype"] == np.float32
    interpreter.set_tensor(inp[0]["index"], x.transpose(0, 2, 3, 1).copy())
    interpreter.invoke()
    actual = interpreter.get_tensor(out[0]["index"])
    session = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])
    expected = session.run(None, {"input": x})[0].transpose(0, 2, 3, 1)
    difference = actual.astype(np.float64) - expected
    mae = float(np.abs(difference).mean())
    psnr = -10 * math.log10(max(float(np.square(difference).mean()), 1e-16))
    assert np.isfinite(actual).all() and actual.std() > 0.001
    assert mae <= 0.02 and psnr >= 30, (mae, psnr)

    digest = hashlib.sha256(target.read_bytes()).hexdigest()
    (args.output / "manifest.json").write_text(json.dumps({MODEL_NAME: digest}, indent=2) + "\n")
    onnx_path.unlink()
    print(f"PASS {MODEL_NAME}: {target.stat().st_size} bytes, CPU PSNR {psnr:.2f} dB, MAE {mae:.6f}")


if __name__ == "__main__":
    main()
