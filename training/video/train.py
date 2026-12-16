"""Fit temporal correction weights and evaluate their serialized, bounded, causal replay."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from sklearn.neural_network import MLPRegressor
from sklearn.preprocessing import StandardScaler

from sequences import CLIPS, PANORAMAS, HERE, LENGTH, FPS

ASSET = HERE.parents[1] / 'app/src/main/assets/luma_cinema_v1.bin'
SEED = 36001
SCALES = np.array([.22,.105,.075,.16], np.float32)
LIMITS = np.array([.24,.11,.075,.14], np.float32)
DEAD = np.array([.016,.009,.007,.021], np.float32)
STRIDE = 4  # 6 Hz sampling at 24 fps
WEIGHTS = np.array([[1,1,1],[1,0,-1],[-.5,1,-.5]], np.float32)


def sequences(folder, split):
    for source in CLIPS + PANORAMAS:
        if source['split'] == split:
            name = source['name']
            for sequence in np.load(folder/'sequences'/split/(name+'.npy')):
                yield name, sequence


def perturbation(rng, kind):
    # Synthetic exposure pumping, white balance oscillation and varying local contrast.
    # All signals ramp up from a correctly exposed opening rather than a discontinuity.
    t = np.arange(LENGTH)[:, None]/FPS
    phase = rng.uniform(-np.pi, np.pi, (1,4))
    cycle = rng.uniform(1.9, 4.8, (1,4))
    wave = np.sin(phase + 2*np.pi*t/cycle)
    strength = rng.uniform(.45, 1., (1,4)) * [.38,.20,.14,.29]
    if kind == 'clean':
        strength[:] = 0
    elif kind == 'exposure':
        strength[:,1:] = 0
    elif kind == 'balance':
        strength[:,[0,3]] = 0
    elif kind == 'fast':
        wave = np.sin(phase + 2*np.pi*t/(cycle*.25))
    return (wave*strength*np.minimum(t*2,1)).astype(np.float32)


def distort(rgb, error):
    rgb = rgb.astype(np.float32)/255
    shift = (error[:,:3] @ WEIGHTS)[:,None,None,:]
    gain = np.exp(shift + error[:,None,None,3:]*(2*rgb-1))
    return np.rint(255*gain*rgb/(1-rgb+gain*rgb)).astype(np.uint8)


def features(rgb):
    rgb = rgb.astype(np.int32).reshape(-1,576,3)
    y = (rgb @ [77,150,29]) >> 8
    data = np.concatenate([y[:,:,None],rgb], axis=2).astype(np.float32)
    means = data.mean(axis=1)
    weight = (data*(255-data)).mean(axis=1)/255
    idx = np.array([10,30,50,70,90])*576//100
    values = np.partition(data,idx,axis=1)[:,idx,:]
    stats = np.concatenate([means[:,None],weight[:,None],values],axis=1)
    delta = np.zeros_like(stats)
    motion = np.zeros_like(means)
    motion[1:] = np.abs(np.diff(data,axis=0)).mean(axis=1)
    reset = motion[:,1:].sum(axis=1)>174
    reset[0] = True
    alpha = np.float32(1-np.exp(-STRIDE/(FPS*1.3)))
    for i, row in enumerate(stats):
        if reset[i]:
            history = row.copy()
        else:
            delta[i] = row-history
            history += alpha*delta[i]
    flat = lambda a: a.transpose(0,2,1).reshape(len(rgb),-1)
    # Short slopes and curvature help anticipate exposure swings during the
    # 100 ms shader interpolation. The model sees only past and current inputs.
    trends = np.column_stack([means[:,1:],stats[:,6,0]-stats[:,2,0]])
    speed = np.diff(trends,axis=0,prepend=trends[:1])
    speed[reset] = 0
    lag = np.roll(speed,1,axis=0)
    lag[reset] = 0
    return np.hstack([flat(delta), flat(stats[:,:2]), motion, speed, lag]), reset


def fit(folder):
    rng = np.random.default_rng(SEED)
    x,y = [],[]
    windows = {'panorama':0,'video':0}
    for name, seq in sequences(folder,'train'):
        video = not name.endswith('.hdr')
        windows['video' if video else 'panorama'] += 1
        for _ in range(4 if video else 1):
            for kind in ('clean','exposure','balance','mixed','mixed','fast'):
                error = perturbation(rng,kind)
                frames = distort(seq[::STRIDE],error[::STRIDE])
                noise = rng.normal(0,rng.uniform(.2,2.0),frames.shape)
                frames = np.rint(np.clip(frames+noise,0,255)).astype(np.uint8)
                row, reset = features(frames)
                x.append(row[~reset])
                # Fit the correction for the interval when it will be displayed.
                sample = np.arange(0,LENGTH,STRIDE)[:,None]
                desired = error[(sample + np.arange(1,6)).clip(max=LENGTH-1)].mean(axis=1)
                y.append(-desired[~reset]/SCALES)
    len_arrays = len(x)
    x,y = np.concatenate(x),np.concatenate(y)
    norm = StandardScaler().fit(x)
    net = MLPRegressor(hidden_layer_sizes=(32,16), alpha=.08, max_iter=110, batch_size=256,
                       learning_rate_init=.003, random_state=SEED, tol=.00008, n_iter_no_change=10)
    net.fit(np.clip(norm.transform(x),-4,4),y)
    arrays = [norm.mean_,norm.scale_]
    for w,b in zip(net.coefs_,net.intercepts_):
        arrays.extend([w,b])
    raw = b'LV01'+b''.join(a.astype('>f4').tobytes() for a in arrays)
    return raw + hashlib.sha256(raw).digest(), dict(seed=SEED, examples=len(x), epochs=net.n_iter_,
                                                    augmented_sequences=len_arrays, windows=windows)


def load(blob):
    assert blob[:4] == b'LV01' and hashlib.sha256(blob[:-32]).digest()==blob[-32:]
    floats = np.frombuffer(blob[4:-32], dtype='>f4').astype(np.float32)
    shapes = [(48,),(48,),(48,32),(32,),(32,16),(16,),(16,4),(4,)]
    counts = [np.prod(s) for s in shapes]
    assert sum(counts) == len(floats)
    return [v.reshape(s) for v,s in zip(np.split(floats,np.cumsum(counts)[:-1]),shapes)]


def predict(model, seq):
    mean, scale, w1,b1,w2,b2,w3,b3 = model
    x, reset = features(seq[::STRIDE])
    def run(row):
        h = np.clip((row-mean)/scale,-4,4)
        h = np.maximum(0,h@w1+b1)
        h = np.maximum(0,h@w2+b2)
        return h@w3+b3
    # The odd component is exactly zero on unchanged frames. Motion magnitudes
    # and scene brightness condition the response but cannot shift a still scene.
    reverse = x.copy()
    reverse[:,:28] *= -1
    reverse[:,40:] *= -1
    out = (run(x)-run(reverse))*(.5*SCALES)
    targets = np.sign(out)*np.clip(np.abs(out)-DEAD,0,LIMITS)
    targets[reset] = 0
    start = np.roll(targets,1,axis=0)
    start[reset] = 0
    t = np.minimum(1,np.arange(STRIDE,dtype=np.float32)/(FPS*.1))
    return (start[:,None,:]+t[None,:,None]*(targets-start)[:,None,:]).reshape(-1,4)[:len(seq)]


def render(rgb, params):
    """Floating point reference for CinemaGrade.GLSL, in SDR code values."""
    def smooth(a,b,value):
        t = np.clip((value-a)/(b-a),0,1)
        return t*t*(3-2*t)
    rgb = rgb.astype(np.float32)/255
    shift = (params[:,:3] @ WEIGHTS)[:,None,None,:]
    c = rgb + rgb*(1-rgb)*(shift + params[:,None,None,3:]*(2*rgb-1))
    r,g,b = np.moveaxis(c,-1,0)
    y = .2126*r+.7152*g+.0722*b
    tone = .018+.958*y+.50*y*(1-y)*(2*y-1)
    warm = smooth(0,.09,r-b)*smooth(-.03,.04,g-b)
    sat = .96+.04*warm-.20*smooth(.68,1,y)
    blend = smooth(.20,.80,y)[...,None]
    split = (1-blend)*np.array([-.020,.007,.018],np.float32)+blend*np.array([.017,.003,-.017],np.float32)
    mapped = tone[...,None]+(c-y[...,None])*sat[...,None]+split*((1-.8*warm)*4*y*(1-y))[...,None]
    return np.clip(mapped,0,1)*255


def score(candidate, target):
    # Mean RGB error and deviation of global colour changes over 1/2s and one frame.
    residual = candidate - target
    track = residual.mean(axis=(1,2))
    return [np.abs(residual).mean(), np.abs(track[12:]-track[:-12]).mean(), np.abs(np.diff(track,axis=0)).mean()]


def evaluate(folder, split, model, parity=None):
    rng = np.random.default_rng(SEED + (1 if split=='dev' else 2))
    groups = {}
    zeros = np.zeros((LENGTH,4),np.float32)
    for name, seq in sequences(folder, split):
        ref = render(seq,zeros)
        for kind in ['clean','exposure','balance','mixed','fast']:
            raw = distort(seq,perturbation(rng,kind))
            params = predict(model,raw)
            corrected = render(raw,params)
            baseline = render(raw,zeros)
            pair = [score(baseline,ref),score(corrected,ref)]
            source = 'panorama' if name.endswith('.hdr') else 'video'
            if parity and source == 'video':
                rgba = np.pad(raw[::STRIDE], ((0,0),(0,0),(0,0),(0,1)),constant_values=255)
                parity.write(rgba.tobytes())
                parity.write(params.astype('>f4').tobytes())
            keys = [source+'/'+kind]
            if kind in ['exposure','balance','mixed']:
                keys.extend([source+'/altered',name+'/altered'])
            for key in keys:
                groups.setdefault(key,[]).append(pair)
    report = {}
    for key, pairs in groups.items():
        values = np.asarray(pairs,dtype=np.float64)
        a,b = values.mean(axis=0)
        report[key] = dict(windows=len(pairs), improved=int((values[:,1,0]<values[:,0,0]).sum()),
                           static=a.round(5).tolist(), temporal=b.round(5).tolist())
    return report


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('folder',type=Path)
    parser.add_argument('--test',action='store_true')
    parser.add_argument('--verify',action='store_true')
    parser.add_argument('--parity', type=Path, help='Optional Android replay file outside the repository')
    args = parser.parse_args()
    if args.verify:
        blob = ASSET.read_bytes()
        report = json.loads((HERE/'metrics.json').read_text())
        assert hashlib.sha256(blob).hexdigest()==report['sha256']
    else:
        blob,report = fit(args.folder)
        report.update(sha256=hashlib.sha256(blob).hexdigest(), bytes=len(blob))
        print(report, flush=True)
    model = load(blob)
    for split in ['dev','test'] if args.test else ['dev']:
        if args.parity and split=='test':
            with args.parity.open('wb') as parity:
                data = evaluate(args.folder,split,model,parity)
        else:
            data = evaluate(args.folder,split,model)
        for key,v in data.items():
            if key.split('/')[0] in ('panorama','video'):
                print(split,key,v,flush=True)
        if args.verify:
            assert data==report[split]
        else:
            report[split] = data
    if not args.verify:
        dest = HERE if args.test else args.folder
        (ASSET if args.test else dest/'cinema.bin').write_bytes(blob)
        (dest/'metrics.json').write_text(json.dumps(report,indent=2,sort_keys=True)+'\n')


if __name__=='__main__':
    main()
