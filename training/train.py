"""Train Luma's scene-level noise network and per-pixel restoration coefficients."""
import argparse
import hashlib
import io
import json
from pathlib import Path
from zipfile import ZipFile

import numpy as np
from PIL import Image
from scipy.ndimage import gaussian_filter
from sklearn.neural_network import MLPRegressor
from sklearn import datasets

ROOT = Path(__file__).resolve().parents[1]
MODEL = ROOT / 'app/src/main/assets/luma_noise_v1.bin'
TRAIN = ('camera.png', 'coffee.png', 'brick.png', 'chelsea.png', 'clock_motion.png',
         'hubble_deep_field.jpg', 'text.png', 'gravel.png')
DEV = ('rocket.jpg',)
VALIDATION = ('astronaut.png', 'grass.png', 'flower.jpg', 'china.jpg')
TEST = ('coins.png', 'grace_hopper.jpg')
assert len(set(TRAIN + DEV + VALIDATION + TEST)) == len(TRAIN + DEV + VALIDATION + TEST)
SEED = 3207
# Network input is 3 quantiles of four statistics. One output selects a filter bank.
HIDDEN = 20


def source(name, archive):
    if name in ('china.jpg', 'flower.jpg'):
        data = (Path(datasets.__file__).parent / 'images' / name).read_bytes()
    elif name == 'grace_hopper.jpg':
        from importlib.resources import files
        data = (files('matplotlib') / 'mpl-data/sample_data' / name).read_bytes()
    else:
        data = archive.read('skimage/data/' + name)
    with Image.open(io.BytesIO(data)) as image:
        return np.asarray(image.convert('RGB')), hashlib.sha256(data).hexdigest()


def jpeg(rgb, quality, subsample):
    temp = io.BytesIO()
    Image.fromarray(rgb).save(temp, format='JPEG', quality=quality, subsampling=subsample)
    temp.seek(0)
    return np.array(Image.open(temp)).astype(np.int32)


def corrupt(clean, rng, strength, kind):
    """Three simulated noise processes in rendered sRGB with a camera JPEG step."""
    shape = clean.shape
    mono = rng.normal(size=shape[:2] + (1,))
    rgb = rng.normal(size=shape)
    if kind == 0:  # Independent read noise in each colour channel
        noise = rgb
    elif kind == 1:  # Signal-dependent noise plus a shared luminance component
        noise = (.85 * mono + .53 * rgb) * np.sqrt(.25 + clean / 155)
    else:  # Correlated grain, including a mild row component
        fine = .88 * mono + .47 * rgb
        noise = (fine + .35 * np.roll(fine, 1, 0) + .35 * np.roll(fine, 1, 1) +
                 .08 * rng.normal(size=(shape[0], 1, 1))) / 1.119
    raw = np.clip(np.rint(clean + strength * noise), 0, 255).astype(np.uint8)
    return jpeg(raw, int(rng.integers(91, 100)), int(rng.choice([0, 0, 2])))


def luma(x):
    return (77*x[..., 0] + 150*x[..., 1] + 29*x[..., 2]) >> 8


def residual(y):
    return 4*y[1:-1, 1:-1] - y[1:-1, :-2] - y[1:-1, 2:] - y[:-2, 1:-1] - y[2:, 1:-1]


def features(rgb):
    """Match NoiseModel.kt. Sample 49 native-resolution tiles, never resize."""
    h, w, _ = rgb.shape
    start = lambda extent: (2*np.arange(7)+1)*(extent-24)//14
    yy = (start(h)[:, None] + np.arange(24)).reshape(-1)
    xx = (start(w)[:, None] + np.arange(24)).reshape(-1)
    tiles = rgb[yy[:, None], xx].reshape(7, 24, 7, 24, 3).transpose(1, 3, 0, 2, 4)
    y = luma(tiles)
    c, u, left = y[1:-1, 1:-1], y[:-2, 1:-1], y[1:-1, :-2]
    lap = residual(y)
    grad = abs(u-y[2:, 1:-1]) + abs(left-y[1:-1, 2:])
    diag = c + y[:-2, :-2] - left - u
    chroma = residual(tiles[..., 0]-tiles[..., 2])
    stats = (abs(lap)/4., grad/2., abs(diag)/2., abs(chroma)/4.)
    return np.array([np.sort(a.mean(axis=(0, 1)).ravel())[[9, 24, 39]] for a in stats],
                    dtype=np.float32).reshape(-1)


def neighbors(rgb):
    p = np.pad(rgb, ((1, 1), (1, 1), (0, 0)), mode='edge')
    return p[:-2, 1:-1], p[2:, 1:-1], p[1:-1, :-2], p[1:-1, 2:]


def indices(rgb, adjacent):
    n, s, w, e = adjacent
    avg = (n+s+w+e+2) >> 2
    # Contrast across opposite neighbours separates thin detail from flat regions.
    gradient = abs(luma(n)-luma(s)) + abs(luma(w)-luma(e))
    peak = abs(rgb-avg).max(axis=-1)
    detail = np.maximum(abs(luma(rgb)-luma(avg)), peak >> 1)
    index = np.minimum(15, detail >> 2) * 16 + np.minimum(15, gradient // 6)
    return avg, index, peak


def training_pairs(images):
    rng = np.random.default_rng(SEED)
    for image in images:
        for i in range(144):
            side = int(rng.choice([144, 160]))
            y, x = rng.integers(0, np.array(image.shape[:2]) - side + 1)
            crop = image[y:y+side, x:x+side]
            crop = np.rot90(crop, i % 4)
            gain = rng.uniform(.43, 1.23) * rng.uniform(.88, 1.12, (1, 1, 3))
            clean = np.clip(np.rint(crop * gain), 0, 255).astype(np.int32)
            level = rng.uniform(1.5, 24) if i % 6 else 0.
            noisy = corrupt(clean, rng, level, (i//2) % 3) if level or i%12 else clean
            yield clean, noisy


def train(images):
    xs, targets, pairs = [], [], []
    rng = np.random.default_rng(SEED + 1)
    for clean, noisy in training_pairs(images):
        xs.append(features(noisy))
        # Target is measured error after clipping and compression, not the injected sigma.
        targets.append(np.mean(abs(residual(luma(noisy)-luma(clean)))) / 4.)
        iy, ix = rng.integers(0, clean.shape[0], (2, 2048))
        rgb = noisy[iy, ix]
        avg, index, _ = indices(rgb, [p[iy, ix] for p in neighbors(noisy)])
        direction = avg - rgb
        pairs.append((index, (direction*(clean[iy, ix]-rgb)).sum(1), (direction**2).sum(1)))

    xs = np.array(xs, np.float64)
    mu, sd = xs.mean(0), np.maximum(.001, xs.std(0))
    net = MLPRegressor(hidden_layer_sizes=(HIDDEN,), random_state=SEED, solver='lbfgs',
                       alpha=1., max_iter=7000, tol=1e-4).fit((xs-mu)/sd, np.array(targets))
    params = [mu, sd, net.coefs_[0].T, net.intercepts_[0], net.coefs_[1].ravel(), net.intercepts_[1]]
    params = [v.astype(np.float32) for v in params]
    # Weighted least squares for each cell of the filter. Learn how far to move
    # toward the neighbourhood mean from the clean target, shared across RGB.
    numer = np.zeros((16, 256))
    denom = np.zeros_like(numer)
    # Train the filter bank against measured residuals, so a mistaken scene
    # classification cannot contaminate the weights for clean images.
    for target, (idx, cross, norm) in zip(targets, pairs):
        bucket = min(15, int(target + .5))
        numer[bucket] += np.bincount(idx, weights=cross, minlength=256)
        denom[bucket] += np.bincount(idx, weights=norm, minlength=256)

    def regularize(grid):
        return gaussian_filter(grid.reshape(16, 16, 16), (.85, .60, .85), mode='nearest')
    coeff = regularize(numer) / (regularize(denom) + 500.)
    # Wiener-like ceiling. In poorly populated bins, local variation far
    # above the estimated noise energy should never trigger strong smoothing.
    level, detail, gradient = np.ogrid[:16, :16, :16]
    limit = (2.2*level)**2 / ((4*detail+2)**2 + .16*(6*gradient+3)**2)
    table = np.rint(256 * np.minimum(limit, np.clip(coeff, 0, .80))).astype(np.uint8)
    table[:2] = 0  # Always allow a clean scene to pass unchanged.
    return params, table, dict(crops=len(xs), sampled_pixels=len(xs)*2048, seed=SEED,
                               iterations=net.n_iter_, network_parameters=sum(a.size for a in params[2:]))


def predict(params, x):
    mu, sd, weights, bias, out, intercept = params
    hidden = np.maximum(0., weights @ ((x-mu)/sd) + bias)
    # Conservative guard for out-of-distribution scenes. Respect the activity
    # of the quieter tiles. The two lowest noise levels bypass all smoothing.
    # When long-range gradient energy exceeds the Laplacian even in quiet
    # tiles, favour preserving coherent fine texture over reducing noise.
    texture_limit = 1.4 * (2.25*float(x[0]) - float(x[3]))
    estimate = min(float(out @ hidden + intercept[0]), float(x[0])*1.6 + .5, texture_limit)
    bucket = int(np.clip(np.floor(estimate+.5), 0, 15))
    return 0 if bucket < 2 else bucket


def encode(params, table):
    weights = b''.join(array.astype('>f4').tobytes() for array in params)
    payload = b'LNR1' + weights + table.tobytes()
    return payload + hashlib.sha256(payload).digest()


def restore(rgb, params, table):
    bucket = predict(params, features(rgb))
    avg, idx, peak = indices(rgb, neighbors(rgb))
    step = table[bucket].reshape(-1)[idx].astype(np.int32)
    step[peak >= 64] = 0
    return rgb + (((avg-rgb) * step[..., None] + 128) >> 8), bucket


def baseline(rgb, night):
    # Luma 3.1 Imaging.kt at neutral tone (mean 118), excluding style grading.
    a, b, c, d = neighbors(rgb)
    avg = (((a+b) >> 1) + ((c+d) >> 1)) >> 1
    diff = abs(luma(rgb) - luma(avg))
    amount = np.where(diff < 9, -.58 if night else -.26,
                      np.where(diff < 52, .13, 0.)).astype(np.float32)
    detail = rgb-avg
    result = rgb + np.where(abs(detail)<60, detail.astype(np.float32)*amount[..., None], 0.)
    return np.floor(np.clip(result, 0, 255)+.5).astype(np.int32)


def psnr(x, clean):
    return float(10*np.log10(255**2 / max(1.e-9, np.mean((x-clean)**2))))


def evaluate(sources, params, table, seed, export=None):
    rng = np.random.default_rng(seed)
    cases = []
    for name, image in sources.items():
        for brightness in (.5, 1.):
            ref = np.rint(image.astype(np.float32) * brightness).astype(np.int32)
            for strength in (0, 3, 7, 13, 21):
                for kind in range(3 if strength else 1):
                    noisy = corrupt(ref, rng, strength, kind) if strength else ref
                    new, bucket = restore(noisy, params, table)
                    photo, night = baseline(noisy, False), baseline(noisy, True)
                    stats = dict(source=name, gain=brightness, sigma=strength,
                                 process=kind, bucket=bucket)
                    for label, out in [('input', noisy), ('photo31', photo), ('night31', night), ('luma32', new)]:
                        if strength:
                            stats[label] = round(psnr(out, ref), 5)
                        else:
                            stats[label] = round(float(np.mean(abs(out-ref))), 5)
                    cases.append(stats)
                    if export is not None and brightness == 1 and strength == 13 and kind == 1:
                        (export / f'{name}.shape').write_text(f'{image.shape[1]} {image.shape[0]} {bucket}')
                        for tag, x in [('input', noisy), ('expected', new), ('clean', ref), ('photo31', photo)]:
                            (export / f'{name}.{tag}.rgb').write_bytes(x.astype('uint8').tobytes())
    results = {}
    for sigma in ('all_noisy', 0, 3, 7, 13, 21):
        rows = [r for r in cases if (r['sigma'] > 0 if sigma == 'all_noisy' else r['sigma'] == sigma)]
        results[str(sigma)] = dict(count=len(rows), **{
            tag: round(float(np.mean([r[tag] for r in rows])), 4)
            for tag in ('input', 'photo31', 'night31', 'luma32')})
    return {'noisy_metric': 'mean RGB PSNR (dB)', 'clean_metric': 'mean absolute RGB error (8-bit levels)',
            'summary': results, 'cases': cases}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--data', type=Path, required=True, help='scikit-image 0.25.2 wheel')
    parser.add_argument('--model', type=Path, default=MODEL)
    parser.add_argument('--report', type=Path, default=Path(__file__).with_name('metrics.json'))
    parser.add_argument('--test', action='store_true', help='also evaluate the fitted model on the final two holdout sources')
    parser.add_argument('--export', type=Path, help='optional parity test fixture directory outside the app')
    args = parser.parse_args()
    names = TRAIN + DEV + VALIDATION + (TEST if args.test else ())
    with ZipFile(args.data) as archive:
        sources, hashes = zip(*(source(n, archive) for n in names))
    images = dict(zip(names, sources))
    params, table, setup = train([images[n] for n in TRAIN])
    binary = encode(params, table)
    args.model.write_bytes(binary)
    print('Training', setup, 'model bytes', len(binary), flush=True)
    report = {'data_sha256': dict(zip(names, hashes)), 'training': dict(setup, sources=TRAIN),
              'model_sha256': hashlib.sha256(binary).hexdigest()}
    if args.export:
        args.export.mkdir(parents=True, exist_ok=True)
    for key, group, seed in [('development', DEV, 732), ('validation', VALIDATION, 739), ('holdout', TEST, 741)]:
        if key == 'holdout' and not args.test:
            continue
        report[key] = evaluate({n: images[n] for n in group}, params, table, seed, args.export)
        print(key, report[key]['summary'], flush=True)
    args.report.write_text(json.dumps(report, indent=2)+'\n')


if __name__ == '__main__':
    main()
