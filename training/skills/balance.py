"""Learn conservative inverse tone and white-balance adjustments on scene-disjoint references."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from PIL import Image
from sklearn.neural_network import MLPRegressor
from sklearn.preprocessing import StandardScaler

from prepare import HERE, SOURCES, verify

SEED = 35014
ASSET = HERE.parents[1] / 'app/src/main/assets/luma_balance_v1.bin'
PERCENTILES = [2, 10, 25, 50, 75, 90, 98]
SCALES = np.array([.65, .32, .21, .22])
# A bounded correction protects deliberately lit subjects.
LIMIT = np.array([.4, .2, .14, .16])
DEAD = np.array([.14, .07, .052, .043])
RAMP = np.log(np.arange(1,255) / np.arange(254,0,-1))


def references(folder, split):
    for ref in SOURCES:
        if ref['split'] != split:
            continue
        name = ref['name']
        if name.endswith('.hdr'):
            data = np.load(folder / 'views' / split / (Path(name).stem+'.npy'))
            for i, view in enumerate(data):
                # A photographic key with a soft shoulder. Keep colour ratios
                # before gamut clipping, without assuming a sensor white point.
                y = view @ [.2126,.7152,.0722]
                key = .235 / max(1e-7, np.exp(np.log(np.maximum(y, 1e-8)).mean()))
                mapped = view*key/(1+key*y[..., None])
                image = np.clip(mapped, 0, 1)**(1/2.2)
                yield name, i, np.rint(255*image).astype(np.uint8)
        else:
            path = folder/'refs'/name
            verify(path, ref)
            with Image.open(path) as f:
                image = f.convert('RGB')
            w,h = image.size
            size = min(w,h)
            for i in range(8):
                if i == 0:
                    crop = image
                else:
                    edge = int(size*(.82 if i < 4 else .56))
                    x = int((w-edge)*[.5,0,1,.5,0,1,0,1][i])
                    y = int((h-edge)*[.5,.5,.5,.5,0,0,1,1][i])
                    crop = image.crop((x,y,x+edge,y+edge))
                yield name, i, np.array(crop.resize((96,96), Image.Resampling.LANCZOS))


def features(rgb):
    data = rgb.reshape(-1,3).astype(np.int32)
    n = len(data)
    r,g,b = data.T
    y = (r*77 + g*150 + b*29) >> 8
    indexes = np.array(PERCENTILES) * n // 100
    output = []
    for c in (y,r,g,b):
        count = np.bincount(c, minlength=256)
        output.extend(np.searchsorted(count.cumsum(),indexes,side='right'))
    chroma = np.maximum.reduce([r,g,b])-np.minimum.reduce([r,g,b])
    output.extend([np.mean(y<=12)*255, np.mean(y>=243)*255, chroma.mean()])
    for mask in ((y >= 48) & (y < 213), (y >= 164) & (y < 241), (y >= 35) & (y < 235) & (chroma <= 58)):
        count = int(mask.sum())
        divisor = max(count, n//16, 1)
        output.extend((count*255/n, (r-b)[mask].sum()/divisor, (g*2-r-b)[mask].sum()/divisor))
    return np.array(output, np.float32)


def tables(params):
    light, warm, tint, contrast = params
    bias = np.array([light+warm-tint*.5, light+tint, light-warm-tint*.5])
    t = RAMP[:,None] * (1+contrast) + bias
    middle = np.floor(255/(1+np.exp(-t))+.5)
    return np.vstack([np.zeros(3), middle, np.full(3,255)]).astype(np.uint8)


def transform(img, params):
    return tables(params)[img,np.arange(3)]


def pairs(folder, split, n):
    rng = np.random.default_rng(SEED + ['train','dev','test'].index(split))
    for name,index,image in references(folder, split):
        for k in range(n):
            ref = image
            if split == 'train':
                # Vary the reference before corruption so a calibrated shot is not a fixed grey value.
                ref = transform(image, rng.normal(size=4)*[.19,.065,.04,.085])
            error = rng.uniform(-1,1,4)*[.9,.45,.28,.30]
            kind = ['clean','exposure','cast','contrast','combined','combined','combined','combined'][k%8]
            if kind == 'clean':
                error[:] = 0
            elif kind == 'exposure':
                error[1:] = 0
            elif kind == 'cast':
                error[[0,3]] = 0
            elif kind == 'contrast':
                error[:3] = 0
            trial = transform(ref, error)
            target = -error/(1+error[3])
            yield name,index,k,kind,ref,trial,target


def fit(folder):
    x,y = [],[]
    for _,_,_,_,_,trial,target in pairs(folder, 'train', 24):
        x.append(features(trial))
        y.append(target/SCALES)
    x = np.asarray(x)
    norm = StandardScaler().fit(x)
    net = MLPRegressor(hidden_layer_sizes=(32,16), activation='relu', alpha=.08, max_iter=190,
                       learning_rate_init=.003, batch_size=128, random_state=SEED, tol=.00004,
                       n_iter_no_change=16)
    net.fit(np.clip(norm.transform(x),-4,4), np.asarray(y,dtype=np.float32))
    # Export row-major weight matrices, interleaved with biases.
    arrays = [norm.mean_, norm.scale_]
    for w,b in zip(net.coefs_,net.intercepts_):
        arrays.extend([w,b])
    raw = b'LB01'+b''.join(a.astype('>f4').tobytes() for a in arrays)
    print('fit',len(x),'images,',net.n_iter_,'epochs, loss',net.loss_,flush=True)
    return raw+hashlib.sha256(raw).digest(),len(x),net.n_iter_


def read_model(blob):
    assert blob[:4] == b'LB01' and hashlib.sha256(blob[:-32]).digest()==blob[-32:]
    a = np.frombuffer(blob[4:-32], dtype='>f4').astype(np.float32)
    shapes = [(40,),(40,),(40,32),(32,),(32,16),(16,),(16,4),(4,)]
    assert sum(np.prod(s) for s in shapes) == len(a)
    return [part.reshape(s) for part,s in zip(np.split(a,np.cumsum([np.prod(s) for s in shapes])[:-1]),shapes)]


def predict(model, sample):
    avg,scale,w1,b1,w2,b2,w3,b3 = model
    x = features(sample)
    if x[6]-x[0] < 25:
        return np.zeros(4)
    h = np.clip((x-avg)/scale, -4, 4)
    h = np.maximum(0,h@w1+b1)
    h = np.maximum(0,h@w2+b2)
    out = (h@w3+b3)*SCALES
    out = np.sign(out)*np.clip(np.abs(out)-DEAD,0,LIMIT)
    # A narrow tonal range alone cannot separate a lighting error from an
    # intentionally dark or bright subject. Reduce midtone shifts in ambiguous cases.
    if x[6]-x[0] < 135 and 60 <= x[3] <= 190:
        out[0] = np.clip(out[0], -.18, .18)
    return out


def evaluate(folder, split, model, parity):
    report = []
    exported = set()
    for name,i,k,kind,ref,trial,target in pairs(folder,split,8):
        params = predict(model,trial)
        result = transform(trial,params)
        def mae(rgb):
            return float(np.abs(rgb.astype(np.int32)-ref).mean())
        if parity and kind not in exported and (np.any(params) or kind=='clean'):
            exported.add(kind)
            parity.mkdir(parents=True, exist_ok=True)
            (parity/(kind+'.rgb')).write_bytes(trial.tobytes())
            (parity/(kind+'.expected')).write_bytes(result.tobytes())
        report.append((name,i,k,kind,mae(trial),mae(result)))
    def summarize(rows):
        a,b = np.array([r[-2:] for r in rows]).T
        return dict(cases=len(a), before=float(a.mean()), after=float(b.mean()),
                    improved=int((b<a).sum()), tied=int((a==b).sum()), worse=int((b>a).sum()),
                    worst_delta=float((b-a).max()))
    degraded = [r for r in report if r[3]!='clean']
    scores = dict(degraded=summarize(degraded))
    for kind in ['clean','exposure','cast','contrast','combined']:
        scores[kind] = summarize([r for r in report if r[3]==kind])
    scores['by_source'] = {name:summarize([r for r in degraded if r[0]==name])
                           for name in sorted(set(r[0] for r in report))}
    return scores


def main():
    p = argparse.ArgumentParser()
    p.add_argument('folder',type=Path)
    p.add_argument('--test',action='store_true')
    p.add_argument('--export',type=Path)
    p.add_argument('--model',type=Path,default=ASSET)
    p.add_argument('--report',type=Path,default=HERE / 'balance_metrics.json')
    args=p.parse_args()
    blob,n,epochs=fit(args.folder)
    args.model.write_bytes(blob)
    result = dict(seed=SEED, train=n, epochs=epochs, sha256=hashlib.sha256(blob).hexdigest(),
                  bytes=len(blob), metric='mean absolute RGB error, 8-bit levels')
    for split in (['dev','test'] if args.test else ['dev']):
        scores=evaluate(args.folder,split,read_model(blob),args.export if split=='test' else None)
        result[split] = scores
        for k,v in scores.items():
            if k!='by_source':
                print(split,k,v)
    args.report.write_text(json.dumps(result,indent=2)+'\n')


if __name__ == '__main__':
    main()
