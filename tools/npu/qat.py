"""Quantization-aware fine-tuning of Real-ESRGAN for 8 bits, in NumPy (no training framework needed).

The 8-bit model's grain comes from rounding spread through the whole network, which choosing ranges can't remove.
Here a copy of the (channel-equalized) network, the student, runs with 8-bit rounding simulated (straight-through
gradients) and learns to give what the full-precision network, the teacher, gives on line-art-like tiles and on soft
gradients and shading (skies, glows, skin, hair), plain and JPEG-compressed, with the difference counted more where
the result is flat, which is where the grain shows. Only the weights move a little; the result is then converted and
calibrated like any 8-bit model. A running average of the weights is kept, which is steadier than the last step's.

Measured with 8-bit rounding simulated against the full-precision result, on soft-gradient crops of manhwa pages and
on line art, after the app's smoothing: 44.5 dB with line-art tiles alone (200 steps), 44.7 dB with these (400 steps),
as good or a little better on saturated high-contrast tiles. 16-bit values give 47.0 dB.

A second pass ([refine]) is against the blotches left in dark, near-flat areas (a dark coat, boots, a night sky).
On dark scenes, the crops and line art above (another test set), against the full-precision result: the blotches
(the difference averaged over 15 x 15 pixels where it's flat) 0.61 levels after the first pass, 0.45 after both
(16-bit values: 0.29); 45.1 dB, 46.2 dB (16-bit: 49.2); line art 38.5 dB, 40.1 dB. Counting the averaged
difference 10 times instead of 4 gave the same; without it (the dark scenes alone), 0.55 after 200 steps, where
it was 0.46.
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


def smoothness(sub):
    """[B,H,W,12] sub-pixels: 1 where the 3x3 neighbourhood is flat (spread under ~2 levels), towards 0 on detail."""
    g = sub.mean(-1)
    pad = np.pad(g, ((0, 0), (1, 1), (1, 1)), mode="edge")
    H, W = g.shape[1:]
    stack = np.stack([pad[:, a:a + H, c:c + W] for a in range(3) for c in range(3)])
    spread = stack.max(0) - stack.min(0)
    return np.clip(1.0 - spread / (4 / 255), 0, 1)[..., None].astype(np.float32)


def organic(rng, size):
    """Soft gradients, shading and blurred shapes with a few anti-aliased strokes (skies, glows, skin, hair)."""
    import cv2

    yy, xx = np.mgrid[0:size, 0:size].astype(np.float32) / size
    angle = rng.uniform(0, 2 * np.pi)
    ramp = np.cos(angle) * xx + np.sin(angle) * yy
    lo, hi = rng.uniform(0, 1, 3), rng.uniform(0, 1, 3)
    base = lo + (hi - lo) * ramp[..., None]
    for _ in range(int(rng.integers(2, 7))):
        cy, cx = rng.uniform(0, 1, 2); r = rng.uniform(0.05, 0.4)
        blob = np.exp(-((yy - cy) ** 2 + (xx - cx) ** 2) / (2 * r * r))[..., None]
        base = base * (1 - rng.uniform(0.2, 0.8) * blob) + blob * rng.uniform(0, 1, 3) * rng.uniform(0.2, 0.8)
    img = (np.clip(base, 0, 1) * 255).astype(np.uint8).copy()
    for _ in range(int(rng.integers(0, 10))):
        pts = np.cumsum(rng.normal(0, size / 25, (12, 2)), 0) + rng.uniform(0.15, 0.85, 2) * size
        colour = tuple(int(c) for c in rng.integers(0, 255, 3))
        cv2.polylines(img, [pts.astype(np.int32).reshape(-1, 1, 2)], False, colour, int(rng.integers(1, 3)),
                      cv2.LINE_AA)
    return img.astype(np.float32) / 255


def train(layers, steps: int = 400, lr: float = 1e-5, batch: int = 8, patch: int = 48, seed: int = 0,
          organic_images: int = 32, smooth_weight: float = 3.0):
    """Fine-tunes [layers] (PyTorch layout, as read_ncnn gives) for 8 bits. Returns the body as layers again (the
    last convolution left as it was) and the tail: (features kernel [5, 5, 64, 12], bias [12], input kernel
    [5, 5, 3, 12])."""
    rng = np.random.default_rng(seed)

    calibration = list(m.calibration_images(128, 12))
    raw = list(m.calibration_images(160, 48)) + [m.test_image(500 + i, 160) for i in range(16)]
    raw += [organic(rng, 160) for _ in range(organic_images)]
    pool = raw + [_jpeg(image, int(rng.integers(60, 95))) for image in raw]

    average = _fine_tune(params_from(layers), params_from(layers), pool, calibration, rng, steps, lr, batch, patch,
                         smooth_weight)
    return _as_layers(layers, average)


def _jpeg(image, quality):
    from PIL import Image

    buffer = io.BytesIO()
    Image.fromarray((np.clip(image, 0, 1) * 255).round().astype(np.uint8)).save(buffer, "JPEG", quality=quality)
    return np.asarray(Image.open(io.BytesIO(buffer.getvalue())).convert("RGB")).astype(np.float32) / 255


def _box(x, size):
    """[B,H,W,C] averaged over size x size pixels (reflected at the edges)."""
    import cv2

    return np.stack([cv2.blur(image, (size, size), borderType=cv2.BORDER_REFLECT).reshape(image.shape)
                     for image in x])


def _fine_tune(teacher, student, pool, calibration, rng, steps, lr, batch, patch, smooth_weight, lowpass_weight=0.0,
               box=7, label="fine-tuning for 8 bits"):
    """The student with 8-bit rounding learns the teacher's results on [pool]'s tiles; returns the weights' running
    average. [lowpass_weight]: also the difference averaged over [box] x [box] pixels where the result is flat, which
    is where blotches show (the app's smoothing takes the finer grain)."""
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
        # (counted more where the result is flat: the grain shows there)
        flat = smoothness(target)
        gradient = (1.0 + smooth_weight * flat) * np.sign(difference) / difference.size
        if lowpass_weight:
            # Each colour's difference over its 4 sub-pixels (in depth_to_space's order: row, column, colour),
            # averaged over box x box pixels; the box is its own transpose, so it also spreads the gradient back
            b, h, w, _ = difference.shape
            colours = difference.reshape(b, h, w, 4, 3).mean(3)
            low = _box(np.sign(_box(colours, box)) * flat, box) / colours.size
            gradient = gradient + lowpass_weight * np.repeat(low[..., None, :], 4, 3).reshape(b, h, w, 12) / 4
        grads, tail_weight, tail_bias = backward(student, cache, gradient.astype(np.float32))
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
            print(f"  {label}: step {step} of {steps}, off by {np.abs(difference).mean():.5f}")
    return average


def _as_layers(layers, average):
    """[average]'s body as [layers] again (PyTorch layout; the last convolution left as it was), and its tail."""
    trained = [list(layer) for layer in layers]
    body = iter(average["body"])
    last = max(i for i, layer in enumerate(layers) if layer[0] == "conv")
    for index in range(last):
        layer = next(body)
        if layer[0] == "conv":
            trained[index][1] = layer[1].transpose(3, 2, 0, 1).copy()
            trained[index][2] = layer[2].copy()
    return [tuple(layer) for layer in trained], (average["tw"], average["tb"], average["img"])


def dark_scene(rng, size, base, span):
    """A dark, near-flat area (a dark coat, a night sky): a ramp of [span] levels from [base] (RGB, 0 to 255), a soft
    shadow and a soft light, and a few dark lines."""
    import cv2

    yy, xx = np.mgrid[0:size, 0:size].astype(np.float32) / size
    angle = rng.uniform(0, 2 * np.pi)
    ramp = np.cos(angle) * xx + np.sin(angle) * yy
    image = np.array(base, np.float32) + span * ramp[..., None] * rng.uniform(0.5, 1.2, 3)
    for sign in (-1, 1):
        cy, cx = rng.uniform(0.2, 0.8, 2)
        r = rng.uniform(0.1, 0.3)
        blob = np.exp(-((yy - cy) ** 2 + (xx - cx) ** 2) / (2 * r * r))[..., None]
        image += sign * rng.uniform(3, 8) * blob
    image = np.clip(image, 0, 255).round().astype(np.uint8).copy()
    for _ in range(3):
        pts = np.cumsum(rng.normal(0, size / 25, (10, 2)), 0) + rng.uniform(0.2, 0.8, 2) * size
        cv2.polylines(image, [pts.astype(np.int32).reshape(-1, 1, 2)], False, (20, 18, 28), 2, cv2.LINE_AA)
    return image.astype(np.float32) / 255


def refine(layers, trained, tail, steps: int = 400, lr: float = 1e-5, batch: int = 8, patch: int = 48, seed: int = 1,
           dark_images: int = 48, smooth_weight: float = 3.0, lowpass_weight: float = 4.0):
    """A second pass over [train]'s result ([trained], [tail]) against the blotches 8 bits leave in dark, near-flat
    areas: dark scenes and darkened soft shading join the tiles, and the difference averaged over 7 x 7 pixels counts
    too where the result is flat. [layers]: the network as [train] took it (the teacher). Returns as [train] does."""
    rng = np.random.default_rng(seed)
    calibration = list(m.calibration_images(128, 12))
    raw = list(m.calibration_images(160, 48)) + [m.test_image(500 + i, 160) for i in range(16)]
    raw += [organic(rng, 160) for _ in range(32)]
    for _ in range(dark_images // 2):
        shading = organic(rng, 160)
        raw.append(np.clip(shading * rng.uniform(0.12, 0.45) + rng.uniform(0, 0.08), 0, 1).astype(np.float32))
    bases = rng.uniform(15, 110, (dark_images - dark_images // 2, 3))
    raw += [dark_scene(rng, 160, tuple(base), rng.uniform(3, 10)) for base in bases]
    pool = raw + [_jpeg(image, int(rng.integers(60, 95))) for image in raw]
    student = params_from(trained)
    student["tw"], student["tb"], student["img"] = tail[0], tail[1], tail[2]
    average = _fine_tune(params_from(layers), student, pool, calibration, rng, steps, lr, batch, patch, smooth_weight,
                         lowpass_weight, label="against blotches in dark areas")
    return _as_layers(layers, average)
