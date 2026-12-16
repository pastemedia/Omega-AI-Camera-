"""Learn when to suggest an exposure correction from a rendered preview."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from sklearn.linear_model import LogisticRegression

HERE = Path(__file__).resolve().parent
MODEL = HERE.parents[1] / "app/src/main/assets/luma_meter_v1.bin"
EV = np.array([-2.75, -2, -1.25, -.4, 0., .4, 1.25, 2, 2.75])
CURVES = ["clip", "shoulder", "contrast"]
PERCENT = np.array([2, 10, 25, 50, 75, 90, 98])
LUT = np.log(np.maximum(4, np.arange(256)) / 255)


def meter(views):
    # Reflective metering approximation with extra emphasis on the centre.
    y = views @ np.array([.2126, .7152, .0722], dtype=np.float32)
    log_y = np.log(np.maximum(y, 1e-7))
    log_key = .65 * log_y.mean((1, 2)) + .35 * log_y[:, 24:72, 18:54].mean((1, 2))
    return .18 / np.exp(log_key)


def render(scaled, curve):
    if curve == "shoulder":
        scaled = scaled / (1 + .55 * scaled)
    if curve == "compressed":
        scaled = scaled / (1 + scaled)
    gamma = {"contrast": 2.05, "compressed": 2.6}.get(curve, 2.25)
    # Android preview RGB to neutral luma. Simulate sensor/ISP roll-off and
    # 8-bit quantization, not a particular phone or physical shutter.
    rgb = np.rint(255 * np.minimum(1, scaled) ** (1 / gamma)).astype(np.int32)
    return (rgb[..., 0] * 77 + rgb[..., 1] * 150 + rgb[..., 2] * 29) >> 8


def features(gray):
    n = gray.size
    h = np.bincount(gray.ravel(), minlength=256)
    q = np.searchsorted(h.cumsum(), (n-1)*PERCENT // 100, side="right")
    return [*(q / 255), gray.mean()/255, np.exp((LUT @ h) / n),
            h[:17].sum()/n, h[245:].sum()/n, 1.0]


def dataset(folder, files, curves=CURVES):
    samples, offsets = [], []
    for name in files:
        views = np.load(folder / name)
        assert views.shape == (12, 96, 72, 3)
        assert np.all(np.isfinite(views)) and np.min(views) >= 0
        base = views * meter(views)[:, None, None, None]
        for curve in curves:
            for ev in EV:
                images = render(base * np.float32(2**ev), curve)
                samples.extend(features(y) for y in images)
                offsets.extend([ev] * len(images))
    offsets = np.asarray(offsets)
    return np.asarray(samples), offsets


def targets(ev):
    return np.where(ev < -.5, 1, np.where(ev > .5, -1, 0))


def predict(x, weights, threshold):
    logits = x @ weights.T
    prob = np.exp(logits - logits.max(axis=1, keepdims=True))
    conf = prob.max(axis=1) / prob.sum(axis=1)
    out = prob.argmax(axis=1) - 1
    # Withhold advice on flat or near-black previews and when lifting would
    # endanger highlights or darkening would further crush substantial shadows.
    flat = (x[:, 6]-x[:, 0]) * 255 < 20 - 1e-8
    lift = (x[:, 3] <= 90/255) & (x[:, 10] <= .02) & (x[:, 9] < .60)
    lower = (x[:, 3] >= 150/255) & (x[:, 9] <= .04) & (x[:, 5] >= 210/255)
    gate = np.where(out > 0, lift, lower)
    return np.where((conf >= threshold) & ~flat & gate, out, 0)


def evaluate(ev, pred):
    y = targets(ev)
    sent = pred != 0
    correct = int(np.sum(sent & (pred == y)))
    return dict(cases=len(y), advised=int(sent.sum()), correct=correct,
                wrong_direction=int(np.sum(y*pred < 0)),
                precision=round(correct / max(int(sent.sum()), 1), 5),
                correction_recall=round(correct / max(int(np.sum(y != 0)), 1), 5),
                neutral_count=int(np.sum(y == 0)), neutral_advised=int(np.sum(sent & (y == 0))),
                clean_count=int(np.sum(ev == 0)), clean_advised=int(np.sum(sent & (ev == 0))),
                # Rows are true desired direction, columns are emitted direction.
                confusion_lower_none_lift=np.bincount((y+1)*3+pred+1, minlength=9).reshape(3,3).tolist())


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('views', type=Path, help="views directory created by prepare.py")
    parser.add_argument('--dev-only', action='store_true', help="report train/dev only, write nothing")
    args = parser.parse_args()
    records = json.loads((HERE/'sources.json').read_text())
    images = [r for r in records if r['name'].endswith('.hdr')]
    groups = {}
    for row in images:
        assert groups.setdefault(row['group'], row['split']) == row['split']
    assert len(set(i['sha256'] for i in images)) == len(images)
    files = {s: sorted(Path(i['name']).stem+'.npy' for i in images if i['split']==s)
             for s in ('train','dev','test')}
    x, ev = dataset(args.views/'train', files['train'])
    net = LogisticRegression(C=12., max_iter=400, tol=1e-7).fit(x[:, :-1], targets(ev))
    assert net.classes_.tolist() == [-1, 0, 1]
    weights = np.column_stack((net.coef_, net.intercept_)).astype('>f4')
    dx, dev = dataset(args.views/'dev', files['dev'])
    # Maximize coverage subject to conservative constraints, never tune on test.
    for threshold in np.array([.9, .925, .95, .97, .98, .99, .995, .999, 1.], dtype='>f4'):
        report = evaluate(dev, predict(dx, weights, threshold))
        if (report['wrong_direction'] == 0 and report['clean_advised'] == 0
                and report['neutral_advised'] <= .005 * report['neutral_count']):
            break
    payload = b'LME1' + np.array([threshold], dtype='>f4').tobytes() + weights.tobytes()
    model = payload + hashlib.sha256(payload).digest()
    summary = dict(model_sha256=hashlib.sha256(model).hexdigest(),
                   hdr_scenes={s: len(names) for s, names in files.items()},
                   views_per_scene=12, ev_offsets=EV.tolist(), curves=CURVES, threshold=float(threshold),
                   train=evaluate(ev, predict(x, weights, threshold)), dev=report)
    if not args.dev_only:
        tx, test = dataset(args.views/'test', files['test'])
        predictions = predict(tx, weights, threshold)
        summary['test'] = evaluate(test, predictions)
        summary['test_by_offset'] = {str(e): np.bincount(predictions[test == e]+1, minlength=3).tolist() for e in EV}
        # Same held-out scenes, on a new tone response never used for tuning.
        sx, stress = dataset(args.views/'test', files['test'], ['compressed'])
        summary['test_compressed'] = evaluate(stress, predict(sx, weights, threshold))
        MODEL.write_bytes(model)
        (HERE/'meter_metrics.json').write_text(json.dumps(summary, indent=2)+'\n')
    print(json.dumps(summary, indent=2))


if __name__ == '__main__':
    main()
