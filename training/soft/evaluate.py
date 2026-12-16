"""Evaluate the shared stage before downstream photo styles, Cinema grade and encoding."""
import argparse
import hashlib
import json
import struct
from pathlib import Path

import numpy as np

from train import ASSET, HERE, SEED, data, delta, desired, dim_and_noise, load, pack, predict, tone

CASES = {
    'clean': (0,0,0),
    'moderate': (.35,6,.40),
    'dim': (.85,15,.65),
    'bright': (-.35,2,.75),
}


def track(raw, predictions):
    """Targets at 6 Hz. Each reaches its value after the 100 ms interpolation."""
    mean = (((raw[:,:,:3].astype(np.int32) @ [77,150,29]) >> 8).mean(axis=1))
    result = predictions.copy()
    alpha = (1-np.exp(-1/(6*np.array([.70,.44,.44])))).astype(np.float32)
    for i in range(1,len(result)):
        if abs(mean[i]-mean[i-1]) <= 48:
            result[i] = result[i-1]+alpha*(predictions[i]-result[i-1])
    return result


def score(source, latent, raw, params):
    lift,sigma,strength = params.T
    center = raw[:,0].astype(np.float32)
    goal = desired(source)
    clean = latent[:,0]
    filtered = center+strength[:,None,None]*delta(raw,sigma)
    finished = tone(filtered,lift)
    bright = tone(center,lift)
    clean_tone = tone(clean,lift)
    # Isolate spatial restoration by comparing against the same tone on clean pixels.
    def rmse(v):
        return np.sqrt(np.mean(v*v,axis=(1,2)))
    def avg(v):
        return v.mean(axis=(1,2))
    def luma(v):
        return v @ np.array([.299,.587,.114],np.float32)
    return dict(
        input_rmse=rmse(center-goal), output_rmse=rmse(finished-goal),
        grain_before_rmse=rmse(bright-clean_tone), grain_after_rmse=rmse(finished-clean_tone),
        luma_in=luma(center).mean(1),luma_out=luma(finished).mean(1),
        spatial_change=avg(np.abs(finished-bright)), strength=strength,
        sigma=sigma,lift=lift,clip_in=avg(center>=254.5),clip_out=avg(finished>=254.5))


def summary(rows):
    merged = {k:np.concatenate([row[k] for row in rows]) for k in rows[0]}
    average = {k:round(float(v.mean()),5) for k,v in merged.items()}
    return dict(**average, samples=len(merged['strength']),
                improved=int((merged['input_rmse']>merged['output_rmse']).sum()),
                unsmoothed=int((merged['strength']==0).sum()))


def evaluate(model,folder,split,fixtures=None):
    rng = np.random.default_rng(SEED+(1 if split=='dev' else 2))
    records = {}
    smooth = []
    for name,kind,seq in data(folder,split):
        for case,(stops,sigma,chroma) in CASES.items():
            latent,raw = dim_and_noise(seq,*(np.full(len(seq),v) for v in (stops,sigma,chroma)),rng)
            packed = pack(raw)
            estimates = predict(model,packed)
            if kind == 'video':
                applied = track(packed,estimates)
                smooth.append([np.abs(np.diff(x[:,0])).mean() for x in (estimates,applied)])
            else:
                applied = estimates
            if fixtures:
                fixtures.write(struct.pack('>ii',int(kind=='video'),len(seq)))
                fixtures.write(packed.tobytes())
                fixtures.write(estimates.astype('>f4').tobytes())
                fixtures.write(applied.astype('>f4').tobytes())
            row = score(seq,latent,raw,applied)
            records.setdefault(kind+'/'+case,[]).append(row)
            if case in ('moderate','dim'):
                records.setdefault(kind+'/noisy',[]).append(row)
    report = {k:summary(rows) for k,rows in records.items()}
    report['video_mean_absolute_lift_step'] = np.mean(smooth,axis=0).astype(float).round(7).tolist()
    return report


def main():
    p = argparse.ArgumentParser()
    p.add_argument('folder',type=Path)
    p.add_argument('--test',action='store_true')
    p.add_argument('--verify',action='store_true')
    p.add_argument('--parity',type=Path)
    a=p.parse_args()
    blob=(ASSET if a.test else a.folder/'soft.bin').read_bytes()
    net=load(blob)
    dest = (HERE if a.test else a.folder)/'metrics.json'
    report=json.loads((dest if a.verify else a.folder/'fit.json').read_text())
    assert hashlib.sha256(blob).hexdigest()==report['sha256']
    for split in (['dev','test'] if a.test else ['dev']):
        if split=='test' and a.parity:
            with a.parity.open('wb') as f:
                scores=evaluate(net,a.folder,split,f)
        else:
            scores=evaluate(net,a.folder,split)
        if a.verify:
            assert report[split]==scores
        report[split]=scores
        for key,row in scores.items():
            print(split,key,row)
    if not a.verify:
        dest.write_text(json.dumps(report,indent=2,sort_keys=True)+'\n')


if __name__ == '__main__':
    main()
