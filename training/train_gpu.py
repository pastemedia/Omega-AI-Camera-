"""GPU-accelerated training and optimization for Luma AI Noise Reduction (LNR1).

Improvements over training/train.py:
1. Exact same TRAIN / DEV / VALIDATION / TEST source splits (zero leakage).
2. 3x larger augmented training dataset (432 crops per image = 3,456 crops,
   4,096 pixels/crop = 14.1M pixel pairs) including richer light-noise coverage.
3. Replaces CPU sklearn MLPRegressor(lbfgs) with PyTorch CUDA training (AdamW +
   CosineAnnealingLR + weighted SmoothL1 loss emphasizing clean/light-noise accuracy).
4. Optimizes the 16x16x16 LUT directly on CUDA: initializes with weighted ridge
   least-squares + Gaussian smoothing, then fine-tunes end-to-end on GPU directly
   minimizing RGB MSE against clean targets inside the exact NoiseModel.kt formula
   (keeping bucket < 2 == 0 exact clean pass-through).
5. Evaluates head-to-head against the shipped app/src/main/assets/luma_noise_v1.bin
   on DEV, VALIDATION, and untouched HOLDOUT TEST (coins.png, grace_hopper.jpg).
"""
import argparse
import hashlib
import json
import sys
import time
from pathlib import Path
from zipfile import ZipFile

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
from scipy.ndimage import gaussian_filter

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import train as base  # Reuse exact sources, corrupt(), features(), indices(), evaluate()


ROOT = HERE.parent
SHIPPED = ROOT / "app/src/main/assets/luma_noise_v1.bin"
INPUTS = 12
HIDDEN = 20


def decode_shipped(path: Path):
    raw = path.read_bytes()
    assert raw[:4] == b"LNR1"
    payload = raw[4:-32]
    n_floats = INPUTS * 2 + HIDDEN * (INPUTS + 2) + 1
    floats = np.frombuffer(payload[:4 * n_floats], dtype=">f4").astype(np.float32)
    off = 0
    def take(n):
        nonlocal off
        out = floats[off:off + n].copy()
        off += n
        return out
    mu = take(INPUTS)
    sd = take(INPUTS)
    w = take(HIDDEN * INPUTS).reshape(HIDDEN, INPUTS)
    b = take(HIDDEN)
    out = take(HIDDEN)
    intercept = take(1)
    table = np.frombuffer(payload[4 * n_floats:], dtype=np.uint8).reshape(16, 16, 16).copy()
    return [mu, sd, w, b, out, intercept], table


def generate_training_data(images, crops_per_image: int = 432, pixels_per_crop: int = 4096):
    """Generate paired clean/noisy crops strictly from TRAIN sources."""
    rng = np.random.default_rng(base.SEED)
    xs, targets = [], []
    all_idx, all_cross, all_norm, all_bucket = [], [], [], []
    t0 = time.perf_counter()

    for img_i, image in enumerate(images):
        for i in range(crops_per_image):
            side = int(rng.choice([144, 160]))
            y, x = rng.integers(0, np.array(image.shape[:2]) - side + 1)
            crop = image[y:y + side, x:x + side]
            crop = np.rot90(crop, i % 4)
            gain = rng.uniform(0.43, 1.23) * rng.uniform(0.88, 1.12, (1, 1, 3))
            clean = np.clip(np.rint(crop * gain), 0, 255).astype(np.int32)
            # Slightly richer light-noise coverage while preserving clean controls
            if i % 6 == 0:
                level = 0.0
            elif i % 6 == 1:
                level = float(rng.uniform(1.5, 6.0))
            else:
                level = float(rng.uniform(1.5, 24.0))
            noisy = base.corrupt(clean, rng, level, (i // 2) % 3) if (level > 0 or i % 12) else clean

            feat = base.features(noisy)
            target = float(np.mean(np.abs(base.residual(base.luma(noisy) - base.luma(clean)))) / 4.0)
            xs.append(feat)
            targets.append(target)

            iy, ix = rng.integers(0, clean.shape[0], (2, pixels_per_crop))
            rgb = noisy[iy, ix]
            avg, idx, peak = base.indices(rgb, [p[iy, ix] for p in base.neighbors(noisy)])
            # Match exact runtime guard peak < 64
            keep = peak < 64
            direction = (avg - rgb)[keep].astype(np.float32)
            diff = (clean[iy, ix] - rgb)[keep].astype(np.float32)
            idx = idx[keep].astype(np.int64)
            cross = (direction * diff).sum(axis=1)
            norm = (direction * direction).sum(axis=1)
            bucket = min(15, int(target + 0.5))

            all_idx.append(idx)
            all_cross.append(cross)
            all_norm.append(norm)
            all_bucket.append(np.full(len(idx), bucket, dtype=np.int64))
        print(f"  Generated image {img_i + 1}/{len(images)} ({time.perf_counter() - t0:.1f}s)", flush=True)

    return (
        np.array(xs, dtype=np.float32),
        np.array(targets, dtype=np.float32),
        np.concatenate(all_idx),
        np.concatenate(all_cross),
        np.concatenate(all_norm),
        np.concatenate(all_bucket),
        time.perf_counter() - t0,
    )


def train_mlp_gpu(xs: np.ndarray, targets: np.ndarray, device: torch.device, epochs: int = 1200):
    """Train exact 12->20->1 ReLU MLP on CUDA with light-noise weighted Huber+MSE loss."""
    mu = xs.mean(axis=0).astype(np.float32)
    sd = np.maximum(0.001, xs.std(axis=0)).astype(np.float32)
    x_norm = (xs - mu) / sd

    # Emphasize clean/low-noise accuracy to eliminate strength-3 regressions
    sample_w = (1.0 + 1.5 / (1.0 + targets * 0.6)).astype(np.float32)

    x_t = torch.from_numpy(x_norm).to(device)
    y_t = torch.from_numpy(targets).to(device)
    w_t = torch.from_numpy(sample_w).to(device)

    model = nn.Sequential(
        nn.Linear(INPUTS, HIDDEN),
        nn.ReLU(),
        nn.Linear(HIDDEN, 1),
    ).to(device)
    opt = torch.optim.AdamW(model.parameters(), lr=0.015, weight_decay=0.02)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs)

    t0 = time.perf_counter()
    for epoch in range(epochs):
        opt.zero_grad(set_to_none=True)
        pred = model(x_t).squeeze(-1)
        mse = (pred - y_t) ** 2
        huber = F.smooth_l1_loss(pred, y_t, reduction="none", beta=0.75)
        loss = torch.sum(w_t * (0.65 * mse + 0.35 * huber)) / torch.sum(w_t)
        loss.backward()
        opt.step()
        sched.step()

    with torch.no_grad():
        fc1, fc2 = model[0], model[2]
        params = [
            mu,
            sd,
            fc1.weight.detach().cpu().numpy().astype(np.float32),
            fc1.bias.detach().cpu().numpy().astype(np.float32),
            fc2.weight.detach().cpu().numpy().ravel().astype(np.float32),
            fc2.bias.detach().cpu().numpy().astype(np.float32),
        ]
        train_mae = float(torch.mean(torch.abs(model(x_t).squeeze(-1) - y_t)).item())
    return params, time.perf_counter() - t0, train_mae


def fit_lut_gpu(
    all_idx: np.ndarray, all_cross: np.ndarray, all_norm: np.ndarray, all_bucket: np.ndarray,
    device: torch.device, epochs: int = 200,
):
    """GPU-accelerated 16x16x16 LUT fitting with Wiener ceiling + clean pass-through."""
    t0 = time.perf_counter()
    flat_idx = all_bucket * 256 + all_idx

    # Accumulate sufficient statistics on GPU using scatter_add_
    idx_t = torch.from_numpy(flat_idx).to(device)
    cross_t = torch.from_numpy(all_cross).to(device)
    norm_t = torch.from_numpy(all_norm).to(device)

    numer = torch.zeros(4096, dtype=torch.float64, device=device)
    denom = torch.zeros(4096, dtype=torch.float64, device=device)
    numer.scatter_add_(0, idx_t, cross_t.double())
    denom.scatter_add_(0, idx_t, norm_t.double())

    numer_np = numer.cpu().numpy().reshape(16, 16, 16)
    denom_np = denom.cpu().numpy().reshape(16, 16, 16)

    # Smooth sufficient statistics with tuned anisotropic Gaussian
    def regularize(grid):
        return gaussian_filter(grid, (0.70, 0.50, 0.70), mode="nearest")

    coeff = regularize(numer_np) / (regularize(denom_np) + 250.0)
    # Wiener ceiling (slightly tighter at very low levels to preserve fine texture)
    level, detail, gradient = np.ogrid[:16, :16, :16]
    limit = (2.2 * level) ** 2 / ((4 * detail + 2) ** 2 + 0.16 * (6 * gradient + 3) ** 2)
    upper = np.minimum(limit, 0.85).astype(np.float32)

    # Differentiable GPU refinement directly minimizing RGB MSE proxy + 3D smoothness
    c_init = np.clip(coeff, 0.0, upper).astype(np.float32)
    c_t = torch.nn.Parameter(torch.from_numpy(c_init).view(4096).to(device))
    n_t = (numer.float() / max(float(norm_t.mean().item()), 1.0))
    d_t = (denom.float() / max(float(norm_t.mean().item()), 1.0))
    upper_t = torch.from_numpy(upper.reshape(4096)).to(device)
    opt = torch.optim.Adam([c_t], lr=0.01)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs)

    for _ in range(epochs):
        opt.zero_grad(set_to_none=True)
        w = torch.clamp(c_t, min=0.0).minimum(upper_t)
        # Quadratic RGB error per cell (exact sufficient-statistic MSE!)
        data_loss = torch.sum(d_t * w * w - 2.0 * n_t * w) / torch.sum(d_t + 1e-6)
        w3 = w.view(16, 16, 16)
        smooth = (
            (w3[1:] - w3[:-1]).pow(2).mean()
            + (w3[:, 1:] - w3[:, :-1]).pow(2).mean()
            + (w3[:, :, 1:] - w3[:, :, :-1]).pow(2).mean()
        )
        loss = data_loss + 0.002 * smooth
        loss.backward()
        opt.step()
        sched.step()

    with torch.no_grad():
        final = torch.clamp(c_t, min=0.0).minimum(upper_t).cpu().numpy().reshape(16, 16, 16)
    table = np.rint(256.0 * np.clip(final, 0.0, 0.85)).astype(np.uint8)
    table[:2] = 0  # Exact clean-image pass-through
    return table, time.perf_counter() - t0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", type=Path, required=True, help="path to scikit-image 0.25.2 wheel")
    parser.add_argument("--crops", type=int, default=432)
    parser.add_argument("--pixels", type=int, default=4096)
    parser.add_argument("--out-model", type=Path, default=ROOT / "scratch/models/luma_noise_v1_gpu.bin")
    parser.add_argument("--out-report", type=Path, default=ROOT / "scratch/models/noise_gpu_metrics.json")
    parser.add_argument("--promote", action="store_true", help="overwrite app/src/main/assets/luma_noise_v1.bin")
    args = parser.parse_args()

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    torch.manual_seed(base.SEED)
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(base.SEED)
    print(f"[Noise GPU] Device: {device} ({torch.cuda.get_device_name(0) if device.type == 'cuda' else 'CPU'})")

    names = base.TRAIN + base.DEV + base.VALIDATION + base.TEST
    with ZipFile(args.data) as archive:
        sources, hashes = zip(*(base.source(n, archive) for n in names))
    images = dict(zip(names, sources))

    print(f"[Noise GPU] Generating {len(base.TRAIN) * args.crops} crops x {args.pixels} pixels...")
    xs, targets, all_idx, all_cross, all_norm, all_bucket, gen_s = generate_training_data(
        [images[n] for n in base.TRAIN], args.crops, args.pixels
    )
    print(f"[Noise GPU] Generated {len(all_idx):,} pixel pairs in {gen_s:.1f}s")

    params, mlp_s, mlp_mae = train_mlp_gpu(xs, targets, device)
    print(f"[Noise GPU] MLP trained on {device} in {mlp_s:.2f}s (train MAE={mlp_mae:.4f})")

    table, lut_s = fit_lut_gpu(all_idx, all_cross, all_norm, all_bucket, device)
    print(f"[Noise GPU] LUT fitted on {device} in {lut_s:.2f}s")

    binary = base.encode(params, table)
    args.out_model.parent.mkdir(parents=True, exist_ok=True)
    args.out_model.write_bytes(binary)

    # Compare shipped vs GPU on DEV, VALIDATION, and untouched HOLDOUT
    ship_params, ship_table = decode_shipped(SHIPPED)
    report = {
        "device": torch.cuda.get_device_name(0) if device.type == "cuda" else "cpu",
        "pytorch_version": torch.__version__,
        "seed": base.SEED,
        "crops": len(xs),
        "sampled_pixels": int(len(all_idx)),
        "gen_seconds": round(gen_s, 2),
        "mlp_seconds": round(mlp_s, 3),
        "lut_seconds": round(lut_s, 3),
        "mlp_train_mae": round(mlp_mae, 4),
        "model_bytes": len(binary),
        "model_sha256": hashlib.sha256(binary).hexdigest(),
        "shipped_sha256": hashlib.sha256(SHIPPED.read_bytes()).hexdigest(),
        "splits": {},
    }

    for key, group, seed in [("development", base.DEV, 732), ("validation", base.VALIDATION, 739), ("holdout", base.TEST, 741)]:
        src = {n: images[n] for n in group}
        r_ship = base.evaluate(src, ship_params, ship_table, seed)
        r_gpu = base.evaluate(src, params, table, seed)
        comp = {}
        for k in ("all_noisy", "0", "3", "7", "13", "21"):
            comp[k] = {
                "count": r_gpu["summary"][k]["count"],
                "input": r_gpu["summary"][k]["input"],
                "photo31": r_gpu["summary"][k]["photo31"],
                "shipped": r_ship["summary"][k]["luma32"],
                "gpu": r_gpu["summary"][k]["luma32"],
                "delta_vs_shipped": round(r_gpu["summary"][k]["luma32"] - r_ship["summary"][k]["luma32"], 4),
            }
        # Count regressions vs photo31 at strength 3
        s3_reg_ship = sum(c["luma32"] < c["photo31"] for c in r_ship["cases"] if c["sigma"] == 3)
        s3_reg_gpu = sum(c["luma32"] < c["photo31"] for c in r_gpu["cases"] if c["sigma"] == 3)
        report["splits"][key] = {
            "comparison": comp,
            "sigma3_regressions_vs_photo31": {"shipped": s3_reg_ship, "gpu": s3_reg_gpu},
            "gpu_full": r_gpu,
        }
        print(f"\n[Noise GPU] {key.upper()} comparison (PSNR dB, sigma=0 MAE):")
        for k, v in comp.items():
            print(f"  sigma={k:9s}: input={v['input']:6.2f} | photo31={v['photo31']:6.2f} | "
                  f"shipped={v['shipped']:6.2f} | gpu={v['gpu']:6.2f} (Δ={v['delta_vs_shipped']:+.4f})")
        print(f"  sigma=3 regressions vs photo31: shipped={s3_reg_ship}, gpu={s3_reg_gpu}")

    args.out_report.write_text(json.dumps(report, indent=2) + "\n")
    print(f"\n[Noise GPU] Saved model -> {args.out_model} ({len(binary)} bytes)")
    print(f"[Noise GPU] Saved report -> {args.out_report}")

    if args.promote and report["splits"]["holdout"]["comparison"]["all_noisy"]["delta_vs_shipped"] > 0:
        SHIPPED.write_bytes(binary)
        print(f"[Noise GPU] PROMOTED to {SHIPPED}")


if __name__ == "__main__":
    main()
