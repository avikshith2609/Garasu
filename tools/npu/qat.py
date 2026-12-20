"""Quantization-aware fine-tuning of Real-ESRGAN for 8 bits, in NumPy (no training framework needed).

The 8-bit model's grain comes from rounding spread through the whole network, which choosing ranges can't remove.
Here a copy of the (channel-equalized) network, the student, runs with 8-bit rounding simulated (straight-through
gradients) and learns to give what the full-precision network, the teacher, gives on line-art-like tiles, plain and
JPEG-compressed. Only the weights move a little; the result is then converted and calibrated like any 8-bit model.
A running average of the weights is kept, which is steadier than the last step's.
"""
import copy
import io

import numpy as np

import export_models as m


def conv_f(x, w, b, k):  # x [B,H,W,C], w [k,k,cin,cout]
    B, H, W, C = x.shape; p = k // 2
    xp = np.pad(x, ((0, 0), (p, p), (p, p), (0, 0)))
    out = np.zeros((B * H * W, w.shape[3]), np.float32)
    for a in range(k):
        for c in range(k):
            out += xp[:, a:a + H, c:c + W].reshape(-1, C) @ w[a, c]
    out = out.reshape(B, H, W, -1)
    return out + b if b is not None else out

def conv_b(x, w, dout, k):  # grads of conv: (dx, dw, db)
    B, H, W, C = x.shape; p = k // 2
    xp = np.pad(x, ((0, 0), (p, p), (p, p), (0, 0)))
    d = dout.reshape(-1, dout.shape[3])
    dw = np.zeros_like(w); dxp = np.zeros_like(xp)
    for a in range(k):
        for c in range(k):
            dw[a, c] = xp[:, a:a + H, c:c + W].reshape(-1, C).T @ d
            dxp[:, a:a + H, c:c + W] += (d @ w[a, c].T).reshape(B, H, W, C)
    return dxp[:, p:p + H, p:p + W], dw, d.sum(0)

def fq(x, lo, hi):
    lo, hi = min(lo, 0.0), max(hi, 0.0); s = (hi - lo) / 255.0; z = np.round(-128 - lo / s)
    q = np.clip(np.round(x / s) + z, -128, 127)
    return ((q - z) * s).astype(np.float32), ((x >= lo) & (x <= hi))

def wq(w):
    s = np.abs(w).reshape(-1, w.shape[3]).max(0) / 127.0; s[s == 0] = 1
    return (np.round(w / s) * s).astype(np.float32)

def params_from(layers):
    """TF-layout params of the network: body convs/PReLUs, the tail (features 5x5 conv) and the fixed image branch."""
    convs = [i for i, l in enumerate(layers) if l[0] == "conv"]; last = convs[-1]
    k, bias = m.esrgan_tail(layers[last][1].astype(np.float32), layers[last][2].astype(np.float32))
    body = []
    for l in layers[:last]:
        body.append(["conv", l[1].transpose(2, 3, 1, 0).astype(np.float32).copy(), l[2].astype(np.float32).copy()]
                    if l[0] == "conv" else ["prelu", l[1].astype(np.float32)])
    return {"body": body, "tw": k[:, :, :64].copy(), "tb": bias.copy(), "img": k[:, :, 64:].copy()}

def forward(P, x, ranges=None, quant=False, keep=False):
    """Output sub-pixels [B,H,W,12]. With [quant]: 8-bit weights and values (ranges); [keep] saves what backward needs."""
    cache = []; h = x
    for n, layer in enumerate(P["body"]):
        if layer[0] == "conv":
            w = wq(layer[1]) if quant else layer[1]
            y = conv_f(h, w, layer[2], 3); mask = None
            if quant: y, mask = fq(y, *ranges[n])
            if keep: cache.append((h, w, mask))
            h = y
        else:
            y = np.where(h >= 0, h, h * layer[1]); mask = None
            if quant: y, mask = fq(y, *ranges[n])
            if keep: cache.append((h, None, mask))
            h = y
    tw = wq(P["tw"]) if quant else P["tw"]
    feat = conv_f(h, tw, P["tb"], 5)
    out = feat + conv_f(x, P["img"], None, 5)
    if keep: cache.append((h, tw, None))
    return out, cache

def backward(P, cache, dout):
    grads = [None] * len(P["body"])
    h, tw, _ = cache[-1]
    dh, dtw, dtb = conv_b(h, tw, dout, 5)
    for n in range(len(P["body"]) - 1, -1, -1):
        hin, w, mask = cache[n]
        if mask is not None: dh = dh * mask
        layer = P["body"][n]
        if layer[0] == "conv":
            dh, dw, db = conv_b(hin, w, dh, 3); grads[n] = (dw, db)
        else:
            dh = np.where(hin >= 0, dh, dh * layer[1])
    return grads, dtw, dtb

def ranges_of(P, images, pct=99.99):
    """Percentile ranges of each body tensor (as export_models.clipped_ranges)."""
    vals = [[] for _ in P["body"]]
    for im in images:
        h = im[None]
        for n, layer in enumerate(P["body"]):
            h = conv_f(h, layer[1], layer[2], 3) if layer[0] == "conv" else np.where(h >= 0, h, h * layer[1])
            vals[n].append(h.ravel()[::5])
    return [(float(np.percentile(np.concatenate(v), 100 - pct)), float(np.percentile(np.concatenate(v), pct))) for v in vals]


def train(layers, steps: int = 200, lr: float = 1e-5, batch: int = 8, patch: int = 48, seed: int = 0):
    """Fine-tunes [layers] (PyTorch layout, as read_ncnn gives) for 8 bits. Returns the body as layers again (the
    last convolution left as it was) and the tail: (features kernel [5, 5, 64, 12], bias [12], input kernel
    [5, 5, 3, 12])."""
    from PIL import Image

    rng = np.random.default_rng(seed)

    def jpeg(image, quality):
        buffer = io.BytesIO()
        Image.fromarray((np.clip(image, 0, 1) * 255).round().astype(np.uint8)).save(buffer, "JPEG", quality=quality)
        return np.asarray(Image.open(io.BytesIO(buffer.getvalue())).convert("RGB")).astype(np.float32) / 255

    calibration = list(m.calibration_images(128, 12))
    raw = list(m.calibration_images(160, 48)) + [m.test_image(500 + i, 160) for i in range(16)]
    pool = raw + [jpeg(image, int(rng.integers(60, 95))) for image in raw]

    teacher = params_from(layers)
    student = params_from(layers)
    average = copy.deepcopy(student)
    ranges = ranges_of(student, calibration)
    state = {}
    beta1, beta2, eps, decay = 0.9, 0.999, 1e-8, 0.95

    def adam(key, value, grad, step):
        first, second = state.get(key, (np.zeros_like(value), np.zeros_like(value)))
        first = beta1 * first + (1 - beta1) * grad
        second = beta2 * second + (1 - beta2) * grad * grad
        state[key] = (first, second)
        step_size = (first / (1 - beta1 ** step)) / (np.sqrt(second / (1 - beta2 ** step)) + eps)
        return (value - lr * step_size).astype(np.float32)

    for step in range(1, steps + 1):
        tiles = []
        for _ in range(batch):
            image = pool[rng.integers(len(pool))]
            y, x = rng.integers(0, image.shape[0] - patch, 2)
            tiles.append(image[y:y + patch, x:x + patch])
        inputs = np.stack(tiles)
        target = forward(teacher, inputs)[0]
        output, cache = forward(student, inputs, ranges, quant=True, keep=True)
        difference = output - target
        grads, tail_weight, tail_bias = backward(student, cache, (np.sign(difference) / difference.size).astype(np.float32))
        for n, grad in enumerate(grads):
            if grad is not None:
                layer = student["body"][n]
                layer[1] = adam(("w", n), layer[1], grad[0], step)
                layer[2] = adam(("b", n), layer[2], grad[1], step)
                average["body"][n][1] = decay * average["body"][n][1] + (1 - decay) * layer[1]
                average["body"][n][2] = decay * average["body"][n][2] + (1 - decay) * layer[2]
        student["tw"] = adam("tw", student["tw"], tail_weight, step)
        student["tb"] = adam("tb", student["tb"], tail_bias, step)
        average["tw"] = decay * average["tw"] + (1 - decay) * student["tw"]
        average["tb"] = decay * average["tb"] + (1 - decay) * student["tb"]
        if step % 25 == 0:
            ranges = ranges_of(student, calibration)
            print(f"  fine-tuning for 8 bits: step {step} of {steps}, off by {np.abs(difference).mean():.5f}")

    trained = [list(layer) for layer in layers]
    body = iter(average["body"])
    last = max(i for i, layer in enumerate(layers) if layer[0] == "conv")
    for index in range(last):
        layer = next(body)
        if layer[0] == "conv":
            trained[index][1] = layer[1].transpose(3, 2, 0, 1).copy()
            trained[index][2] = layer[2].copy()
    return [tuple(layer) for layer in trained], (average["tw"], average["tb"], average["img"])
