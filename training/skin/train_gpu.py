"""GPU-accelerated training and optimization for Luma Face Retouch (LSK1).

Improvements over training/skin/train.py:
1. Removes the artificial 0.225 hard floor (SkinModel.kt supports bytes 0..128 -> [0, 0.5]),
   allowing clean and subtle-noise skin patches to avoid unnecessary blurring.
2. Uses 4x more synthetic training pairs across varied face scales and radii (same split,
   zero leakage to dev/test).
3. Optimizes the 8x8x8x8 lookup table on CUDA with PyTorch using exact cell-wise
   sufficient statistics + differentiable Adam fine-tuning directly on the LSK1 delta
   objective across both full (1.0) and half (0.5) strengths, with clean-control
   preservation regularization and 4D smoothness.
4. Evaluates head-to-head against the shipped app/src/main/assets/luma_skin_v1.bin.
"""
import argparse
import hashlib
import json
import sys
import time
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F
from scipy.ndimage import gaussian_filter

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import train as base  # Reuse exact geometry, profiles, tones, seeds, and evaluator


ROOT = HERE.parents[1]
SHIPPED = ROOT / "app/src/main/assets/luma_skin_v1.bin"


def load_shipped_table(path: Path) -> np.ndarray:
    raw = path.read_bytes()
    assert raw[:4] == b"LSK1" and len(raw) == 4 + 4096 + 32
    return np.frombuffer(raw[4:4 + 4096], dtype=np.uint8).copy()


def collect_training_data(repeats: int = 40):
    """Collect pixel tuples from the training split only (same seed/profiles/tones)."""
    rng = np.random.default_rng(base.SEED["train"])
    idxs, xs, gains, targets, is_clean = [], [], [], [], []
    n_cases = 0
    total_valid = 0
    for name, profile in base.PROFILES["train"].items():
        clean_flag = (profile[2] == 0 and profile[4] == 0)
        for tone in base.TONES["train"]:
            for k in range(repeats):
                d = int(rng.choice([64, 64, 80, 96]))
                radius = int(rng.choice([2, 2, 2, 2, 3, 4, 5, 6, 7, 8])) if k % 3 == 0 else max(2, min(8, int(d / 90 + 0.5)))
                settings = np.array(profile) * rng.uniform(0.86, 1.14, 6)
                pair = base.make_pair(rng, tone, settings, d)
                idx, x, gain, target, _ = base.evaluate_pixels(*pair, d, radius)
                valid = gain > 0
                if valid.any():
                    idxs.append(idx[valid].astype(np.int64))
                    xs.append(x[valid].astype(np.float32))
                    gains.append(gain[valid].astype(np.float32))
                    targets.append(target[valid].astype(np.float32))
                    is_clean.append(np.full(int(valid.sum()), clean_flag, dtype=np.bool_))
                    total_valid += int(valid.sum())
                n_cases += 1
    return (
        np.concatenate(idxs),
        np.concatenate(xs),
        np.concatenate(gains),
        np.concatenate(targets),
        np.concatenate(is_clean),
        total_valid,
        n_cases,
    )


def fit_table_gpu(
    idx_np, x_np, gain_np, target_np, clean_np,
    device: torch.device,
    epochs: int = 250,
    lr: float = 0.02,
    clean_weight: float = 2.0,
    smooth_weight: float = 15.0,
    prior_strength: float = 24.0,
    prior_val: float = 0.35,
    gauss_sigma: float = 0.55,
    min_w: float = 0.0,
    max_w: float = 0.50,
):
    """Initialize with Gaussian-smoothed WLS, then fine-tune end-to-end on CUDA."""
    # Move compact sufficient stats / full dataset to GPU
    t0 = time.perf_counter()
    w_sample = np.where(clean_np, clean_weight, 1.0).astype(np.float32)

    # Exact weighted least-squares initialization (matches base method but with tuned floor/prior)
    g2 = (gain_np * gain_np) * w_sample
    xx = np.bincount(idx_np, weights=x_np * x_np * g2, minlength=4096)
    xy = np.bincount(idx_np, weights=x_np * gain_np * target_np * w_sample, minlength=4096)

    xx_s = gaussian_filter(xx.reshape((8,) * 4), gauss_sigma).ravel()
    xy_s = gaussian_filter(xy.reshape((8,) * 4), gauss_sigma).ravel()
    w_init = np.clip((xy_s + prior_strength * prior_val) / (xx_s + prior_strength), min_w, max_w).astype(np.float32)

    # End-to-end differentiable fine-tuning on GPU directly through clamped delta & both strengths
    idx_t = torch.from_numpy(idx_np).to(device)
    x_t = torch.from_numpy(x_np).to(device)
    g_t = torch.from_numpy(gain_np).to(device)
    y_t = torch.from_numpy(target_np).to(device)
    sw_t = torch.from_numpy(w_sample).to(device)

    # Parameterize w in [min_w, max_w] via sigmoid logits
    eps = 1e-4
    norm_init = np.clip((w_init - min_w) / max(max_w - min_w, 1e-6), eps, 1 - eps)
    logit_init = np.log(norm_init / (1.0 - norm_init)).astype(np.float32)
    logits = torch.nn.Parameter(torch.from_numpy(logit_init).to(device))
    opt = torch.optim.Adam([logits], lr=lr)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=epochs)

    # Pre-aggregate per-cell data loss via exact weighted MSE? Better: full-batch GPU pass on RTX 3060!
    n_pix = len(idx_t)
    batch_size = min(n_pix, 524_288)
    loss_history = []
    # Fixed subsample indices if massive
    for epoch in range(epochs):
        opt.zero_grad(set_to_none=True)
        w = min_w + (max_w - min_w) * torch.sigmoid(logits)
        w_pix = w[idx_t]
        xg = x_t * g_t

        # Optimize both full (1.0) and half (0.5) strengths jointly with exact clamp [-5, 5]
        if n_pix > batch_size:
            sel = torch.randint(0, n_pix, (batch_size,), device=device)
            xg_b, w_b, y_b, sw_b = xg[sel], w_pix[sel], y_t[sel], sw_t[sel]
        else:
            xg_b, w_b, y_b, sw_b = xg, w_pix, y_t, sw_t

        pred1 = torch.clamp(xg_b * w_b, -5.0, 5.0)
        pred05 = torch.clamp(xg_b * (w_b * 0.5), -5.0, 5.0)
        loss_data = (
            0.75 * torch.sum(sw_b * (pred1 - y_b) ** 2)
            + 0.25 * torch.sum(sw_b * (pred05 - y_b) ** 2)
        ) / torch.sum(sw_b)

        # 4D Total Variation / smoothness penalty across adjacent bins
        w4 = w.view(8, 8, 8, 8)
        smooth = (
            (w4[1:] - w4[:-1]).pow(2).mean()
            + (w4[:, 1:] - w4[:, :-1]).pow(2).mean()
            + (w4[:, :, 1:] - w4[:, :, :-1]).pow(2).mean()
            + (w4[:, :, :, 1:] - w4[:, :, :, :-1]).pow(2).mean()
        )
        loss = loss_data + smooth_weight * smooth
        loss.backward()
        opt.step()
        sched.step()
        if epoch in (0, epochs // 2, epochs - 1):
            loss_history.append({"epoch": epoch, "loss": round(float(loss.item()), 6),
                                 "data_mse": round(float(loss_data.item()), 6)})

    with torch.no_grad():
        w_final = (min_w + (max_w - min_w) * torch.sigmoid(logits)).cpu().numpy()
    table = np.rint(256.0 * np.clip(w_final, 0.0, 0.50)).astype(np.uint8)
    elapsed = time.perf_counter() - t0
    return table, elapsed, loss_history


def compare_tables(baseline_table: np.ndarray, gpu_table: np.ndarray, split: str):
    """Evaluate baseline shipped model vs GPU-trained model on the exact same split."""
    base_rep = base.report(baseline_table, split)
    gpu_rep = base.report(gpu_table, split)
    comp = {}
    for key in ["all_1.0", "noisy_1.0", "clean_1.0", "subtle_1.0", "grain_1.0",
                "correlated_1.0", "speckle_1.0", "low_light_1.0", "all_0.5", "noisy_0.5", "clean_0.5", "subtle_0.5"]:
        if key in base_rep and key in gpu_rep:
            comp[key] = {
                "v34_rmse": base_rep[key]["v3.4"]["rmse"],
                "shipped_rmse": base_rep[key]["trained"]["rmse"],
                "gpu_rmse": gpu_rep[key]["trained"]["rmse"],
                "shipped_mae": base_rep[key]["trained"]["mae"],
                "gpu_mae": gpu_rep[key]["trained"]["mae"],
                "delta_rmse": round(gpu_rep[key]["trained"]["rmse"] - base_rep[key]["trained"]["rmse"], 5),
                "delta_mae": round(gpu_rep[key]["trained"]["mae"] - base_rep[key]["trained"]["mae"], 5),
            }
    return comp, base_rep, gpu_rep


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--repeats", type=int, default=40)
    parser.add_argument("--epochs", type=int, default=250)
    parser.add_argument("--out-model", type=Path, default=ROOT / "scratch/models/luma_skin_v1_gpu.bin")
    parser.add_argument("--out-report", type=Path, default=ROOT / "scratch/models/skin_gpu_metrics.json")
    parser.add_argument("--promote", action="store_true", help="overwrite app/src/main/assets/luma_skin_v1.bin")
    args = parser.parse_args()

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    torch.manual_seed(base.SEED["train"])
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(base.SEED["train"])
    print(f"[Skin GPU] Device: {device} ({torch.cuda.get_device_name(0) if device.type == 'cuda' else 'CPU'})")

    t_data = time.perf_counter()
    idx, x, gain, target, is_clean, total_valid, n_cases = collect_training_data(args.repeats)
    print(f"[Skin GPU] Collected {total_valid:,} valid pixels from {n_cases} synthetic pairs in {time.perf_counter() - t_data:.2f}s")

    shipped = load_shipped_table(SHIPPED)

    # Grid search tiny hyperparameter choices strictly on DEV split
    configs = [
        dict(clean_weight=1.0, smooth_weight=12.0, prior_strength=32.0, prior_val=0.35, gauss_sigma=0.55, min_w=0.0),
        dict(clean_weight=2.0, smooth_weight=15.0, prior_strength=24.0, prior_val=0.35, gauss_sigma=0.55, min_w=0.0),
        dict(clean_weight=3.0, smooth_weight=20.0, prior_strength=20.0, prior_val=0.32, gauss_sigma=0.60, min_w=0.0),
        dict(clean_weight=1.5, smooth_weight=10.0, prior_strength=16.0, prior_val=0.30, gauss_sigma=0.50, min_w=0.0),
    ]
    best = None
    print("[Skin GPU] Sweeping configs on DEV split...")
    for i, cfg in enumerate(configs):
        table, elapsed, history = fit_table_gpu(idx, x, gain, target, is_clean, device, epochs=args.epochs, **cfg)
        comp_dev, _, _ = compare_tables(shipped, table, "dev")
        score = comp_dev["all_1.0"]["gpu_rmse"]
        clean_score = comp_dev["clean_1.0"]["gpu_rmse"]
        print(f"  cfg {i}: all_1.0={score:.5f} (shipped {comp_dev['all_1.0']['shipped_rmse']:.5f}), "
              f"clean_1.0={clean_score:.5f} (shipped {comp_dev['clean_1.0']['shipped_rmse']:.5f}), time={elapsed:.2f}s")
        if best is None or score < best[0]:
            best = (score, cfg, table, elapsed, history, comp_dev)

    best_dev_rmse, best_cfg, best_table, train_time, loss_hist, comp_dev = best
    print(f"[Skin GPU] Best DEV config: {best_cfg} -> RMSE {best_dev_rmse:.5f}")

    # Final untouched TEST evaluation
    comp_test, base_test, gpu_test = compare_tables(shipped, best_table, "test")
    print("[Skin GPU] TEST comparison (shipped vs GPU):")
    for k, v in comp_test.items():
        print(f"  {k:16s}: v3.4={v['v34_rmse']:.4f} | shipped={v['shipped_rmse']:.4f} | gpu={v['gpu_rmse']:.4f} (Δ={v['delta_rmse']:+.5f})")

    # Check weight range & encoding
    assert best_table.max() <= 128 and best_table.min() >= 0
    blob = b"LSK1" + best_table.tobytes()
    blob += hashlib.sha256(blob).digest()

    args.out_model.parent.mkdir(parents=True, exist_ok=True)
    args.out_model.write_bytes(blob)

    report = {
        "device": torch.cuda.get_device_name(0) if device.type == "cuda" else "cpu",
        "pytorch_version": torch.__version__,
        "seed": base.SEED["train"],
        "train_cases": n_cases,
        "training_pixels": total_valid,
        "best_config": best_cfg,
        "train_seconds": round(train_time, 3),
        "loss_history": loss_hist,
        "model_bytes": len(blob),
        "model_sha256": hashlib.sha256(blob).hexdigest(),
        "shipped_sha256": hashlib.sha256(SHIPPED.read_bytes()).hexdigest(),
        "weight_stats": {
            "min": round(float(best_table.min()) / 256.0, 4),
            "mean": round(float(best_table.mean()) / 256.0, 4),
            "max": round(float(best_table.max()) / 256.0, 4),
        },
        "dev_comparison": comp_dev,
        "test_comparison": comp_test,
        "test_full": gpu_test,
    }
    args.out_report.write_text(json.dumps(report, indent=2) + "\n")
    print(f"[Skin GPU] Saved model -> {args.out_model} ({len(blob)} bytes)")
    print(f"[Skin GPU] Saved report -> {args.out_report}")

    if args.promote and comp_test["all_1.0"]["delta_rmse"] < 0:
        SHIPPED.write_bytes(blob)
        print(f"[Skin GPU] PROMOTED to {SHIPPED}")


if __name__ == "__main__":
    main()
