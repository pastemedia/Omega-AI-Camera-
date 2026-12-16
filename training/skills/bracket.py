"""Learn a pair of HDR exposure spacings from fixed-split linear panorama views."""
import argparse
import hashlib
import json
import os
from pathlib import Path

# Deterministic small matrix multiplies on the training machine.
os.environ["OPENBLAS_NUM_THREADS"] = "1"
os.environ["MKL_NUM_THREADS"] = "1"
import numpy as np
from sklearn.neural_network import MLPRegressor

HERE = Path(__file__).resolve().parent
ASSET = HERE.parents[1] / "app/src/main/assets/luma_bracket_v1.bin"
SOURCES = json.loads((HERE / "sources.json").read_text())
EV = np.array([.67, 1., 1.33, 1.67, 2.])
BASE = np.linspace(-1.6, 1.6, 9)
BINS = [0, 16, 24, 32, 40, 48, 64, 80, 96, 112, 128, 144, 160, 176, 192, 208, 224, 236, 248, 253, 256]
SEED = 35021
HIDDEN = 24


def features(y):
    counts = np.bincount(y, minlength=256)
    cdf = counts.cumsum()
    # Reject weak scene signals and near-total clipping. Fallback is the old bracket.
    rows = np.searchsorted(cdf, [len(y)//20 + 1, (len(y)*19)//20 + 1])
    valid = rows[1] - rows[0] >= 32 and (cdf[247] - cdf[15])*50 >= len(y)
    bins = np.add.reduceat(counts, BINS[:-1])
    return np.sqrt(bins.astype(np.float32) / np.float32(len(y))), valid


def simulation(file):
    # Use an independent, stable draw for each panorama, regardless of file order.
    seed = int.from_bytes(hashlib.sha256(file.stem.encode()).digest()[:4], "little")
    rng = np.random.default_rng(SEED + seed)
    rgb = np.load(file, allow_pickle=False)
    assert rgb.shape == (12, 96, 72, 3) and np.all(np.isfinite(rgb)) and rgb.min() >= 0
    rgb = rgb.reshape(12, -1, 3)
    lum = rgb @ np.array([.2126, .7152, .0722], np.float32)
    log_y = np.log2(np.maximum(lum, 1e-7))
    lo, hi = np.quantile(log_y, [.05, .95], axis=1, keepdims=True)
    meter = np.clip(log_y, lo, hi).mean(axis=1, keepdims=True)
    gain = (.18 * np.exp2(BASE - meter)).astype(np.float32).reshape(-1, 1)
    linear = np.repeat(rgb, len(BASE), axis=0) * gain[..., None]
    mean_y = np.repeat(lum, len(BASE), axis=0) * gain
    peak = np.max(linear, axis=2)
    # A noisy tone-encoded preview hides the true linear headroom from the net.
    gamma = rng.uniform(1.95, 2.4, (len(linear), 1, 1)).astype(np.float32)
    preview = np.power(np.minimum(linear, 1.), 1. / gamma) @ np.array([77, 150, 29], np.float32)
    y = np.clip(np.rint(preview * (255./256) + rng.normal(0, 1.25, preview.shape)), 0, 255).astype(np.uint8)
    x, valid = zip(*(features(row) for row in y))
    # Same static spatial contrast trigger as SceneAnalysis.kt, before motion
    # history, device and flash gates. This is the relevant Auto HDR subset.
    blocks = y.reshape(-1, 24, 4, 18, 4).mean(axis=(2, 4)).astype(np.uint8)
    shadow = (blocks <= 66).mean((1, 2))
    bright = (blocks >= 215).mean((1, 2))
    clipped = (blocks >= 246).mean((1, 2))
    auto = (shadow >= .08) & ((bright >= .07) | (clipped >= .03))

    # Use the original linear values for supervision. A usable pixel has
    # sufficient signal and all three channels below the saturation margin.
    def usable(multiplier):
        return (mean_y >= (1. / 64) / multiplier) & (peak <= .96 / multiplier)
    base = usable(1.)
    extra = np.empty((len(y), 2, len(EV)))
    lost = np.empty_like(extra)
    for side, sign in enumerate((-1., 1.)):
        for i, ev in enumerate(EV):
            other = usable(2. ** (sign * ev))
            extra[:, side, i] = (~base & other).mean(1)
            lost[:, side, i] = (base & ~other).mean(1)
    # Pixels missed by the base cannot be simultaneously rescued by a darker and
    # a brighter exposure. This makes the two heads' recovery gains additive.
    return np.stack(x), np.array(valid), auto, base.mean(1), extra, lost


def dataset(folder, split):
    paths = sorted(folder / 'views' / split / (Path(s['name']).stem + '.npy')
                   for s in SOURCES if s['split'] == split and s['name'].endswith('.hdr'))
    x, valid, auto, base, extra, lost = (np.concatenate(cols) for cols in zip(*(simulation(p) for p in paths)))
    # Penalize losing common luminance support more heavily once a pair
    # falls below 40% overlap; the registration step needs shared structure.
    overlap = base[:, None, None] - lost
    utility = extra - .08 * lost - .40 * np.maximum(.40 - overlap, 0.)
    utility[:, 1] -= .004 * (np.exp2(EV) - 1.)
    return dict(x=x, valid=valid, auto=auto, base=base, extra=extra, lost=lost, utility=utility)


def predict(net, data):
    # Match the sequence of Float multiplications and additions in Kotlin.
    def layer(x, weights, bias):
        z = np.broadcast_to(bias, (len(x), len(bias))).copy()
        for i in range(x.shape[1]):
            z += x[:, i, None] * weights[:, i]
        return z
    w, b, v, c = net
    h = np.maximum(0., layer(data['x'], w, b))
    raw = layer(h, v, c).reshape(-1, 2, 4)
    actions = np.argmax(np.concatenate([np.zeros_like(raw[:, :, :1]), raw], axis=-1), axis=-1)
    return np.where(data['valid'][:, None], actions, 2)


def train(data, alpha):
    # The first action (.67 EV) is the reference for each side.
    u = data['utility']
    targets = ((u[:, :, 1:] - u[:, :, :1]) * 20.).reshape(-1, 8)
    keep = data['valid']
    model = MLPRegressor(hidden_layer_sizes=(HIDDEN,), activation="relu", solver="adam",
                         learning_rate_init=.003, batch_size=128, max_iter=800, alpha=alpha,
                         tol=3e-5, n_iter_no_change=25, random_state=SEED)
    model.fit(data['x'][keep].astype(np.float64), targets[keep])
    return [np.ascontiguousarray(a, dtype=np.float32) for a in
            (model.coefs_[0].T, model.intercepts_[0], model.coefs_[1].T, model.intercepts_[1])]


def metrics(data, actions):
    def pick(key):
        return np.take_along_axis(data[key], actions[..., None], 2)[:, :, 0]
    base = data['base']
    ev = EV[actions]
    return dict(coverage_pct=100 * float((base + pick('extra').sum(1)).mean()),
                common_with_base_pct=100 * float((base - pick('lost').mean(1)).mean()),
                below_40pct_pair_overlap_pct=100 * float(((base[:, None] - pick('lost')) < .4).mean()),
                bright_frame_time_ratio=float(np.exp2(ev[:, 1]).mean()),
                utility_points=100 * float((base + pick('utility').sum(1)).mean()),
                mean_darker_ev=float(ev[:, 0].mean()), mean_brighter_ev=float(ev[:, 1].mean()))


def evaluate(net, data, constant, subset):
    view = {k: v[subset] for k, v in data.items()}
    actions = predict(net, view)
    return dict(exposures=len(actions), fallback=int((~view['valid']).sum()),
                darker_counts=np.bincount(actions[:, 0], minlength=5).tolist(),
                brighter_counts=np.bincount(actions[:, 1], minlength=5).tolist(),
                fixed_1_33=metrics(view, np.full_like(actions, 2)),
                train_best_constant=metrics(view, np.broadcast_to(constant, actions.shape)),
                learned=metrics(view, actions),
                oracle=metrics(view, view['utility'].argmax(2)))


def parity(net):
    # Fixed synthetic patterns also used by BracketModelTest.kt.
    ramp = np.arange(72*96) % 256
    patterns = [ramp, ramp//2, 128+ramp//2, ramp*ramp//255, 255-ramp*ramp//255,
                np.where(ramp < 64, 255, ramp//3), np.where(ramp < 64, 24, ramp)]
    x, valid = zip(*(features(y) for y in patterns))
    assert all(valid)
    return EV[predict(net, dict(x=np.stack(x), valid=np.array(valid)))].tolist()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('folder', type=Path)
    parser.add_argument('--test', action='store_true', help='include the held-out split in the frozen evaluation')
    args = parser.parse_args()
    training = dataset(args.folder, 'train')
    dev = dataset(args.folder, 'dev')
    constant = training['utility'].mean(0).argmax(1)
    candidates = [(alpha, train(training, alpha)) for alpha in [.001, .01, .05]]
    scores = [metrics(dev, predict(net, dev))['utility_points'] for _, net in candidates]
    alpha, net = candidates[np.argmax(scores)]
    payload = b'LBR1' + b''.join(a.astype('>f4').tobytes() for a in net)
    binary = payload + hashlib.sha256(payload).digest()
    report = dict(seed=SEED, parity_ev=parity(net), candidate_ev=EV.tolist(), selected_alpha=alpha,
                  train_best_constant_ev=EV[constant].tolist(), train_exposures=len(training['x']),
                  dev_model_selection=[dict(alpha=a, utility_points=score)
                                       for (a, _), score in zip(candidates, scores)],
                  model_sha256=hashlib.sha256(binary).hexdigest())
    for name in (['dev', 'test'] if args.test else ['dev']):
        data = dev if name == 'dev' else dataset(args.folder, name)
        report[name] = dict(all=evaluate(net, data, constant, slice(None)),
                            auto_contrast=evaluate(net, data, constant, data['auto']))
    result = json.dumps(report, indent=2) + '\n'
    print(result)
    if args.test:
        ASSET.write_bytes(binary)
        (HERE / 'bracket_metrics.json').write_text(result)


if __name__ == '__main__':
    main()
