"""Learn adaptive midtone lift and spatial grain reduction from paired clean/noisy crosses."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from sklearn.neural_network import MLPRegressor
from sklearn.preprocessing import StandardScaler

from prepare_soft import ALL, CLIPS, HERE, POINTS

ASSET = HERE.parents[1]/'app/src/main/assets/luma_soft_v1.bin'
SEED = 37002
SCALES = np.array([.40,16,.75],np.float32)
RANKS = [5,15,30,50,70,85,95]
D_BINS = [0,1,2,4,7,11,16,23]
STRENGTH_CAP = .82
LIFT_CAP = .49


def data(folder, split):
    for source in ALL:
        if source['split'] == split:
            path = folder/'crosses'/split/(source['name']+'.npy')
            yield source['name'], 'video' if source in CLIPS else 'photo', np.load(path)


def pack(cross):
    """Equivalent to the sparse photo sampler and raw readback shader."""
    lum = (cross.astype(np.int32) @ [77,150,29]) >> 8
    c,n,s,w,e = np.moveaxis(lum,1,0)
    d = np.minimum(31,(np.abs(4*c-n-s-w-e)+2)//4)
    g = np.minimum(7,(np.abs(n-s)+np.abs(w-e))//8)
    return np.concatenate([cross[:,0], (d+32*g).astype(np.uint8)[...,None]],axis=2)


def features(packed):
    rgb = packed[:,:,:3].astype(np.int32)
    y = (rgb @ [77,150,29]) >> 8
    detail = packed[:,:,3] % 32
    grad = packed[:,:,3] // 32
    peaks = rgb.max(axis=2)
    ranks = np.array(RANKS)*POINTS//100
    values = list(np.partition(y,ranks,axis=1)[:,ranks].T)
    values.extend([y.mean(1), (y<48).mean(1), (y>220).mean(1), (peaks>=250).mean(1),
                   (peaks-rgb.min(axis=2)).mean(1)])
    values.extend((detail<=b).mean(1) for b in D_BINS)
    values.extend((grad<=b).mean(1) for b in range(7))
    values.extend([detail.mean(1),grad.mean(1),((detail>2)&(grad<=1)).mean(1),
                   ((detail>5)&(grad<=3)).mean(1),((detail>8)&(grad>=6)).mean(1)])
    return np.stack(values,axis=1).astype(np.float32)


def dim_and_noise(source, stops, sigma, chroma, rng):
    x = source.astype(np.float32)/255
    gain = np.exp2(-stops[:,None,None,None])
    latent = 255*gain*x/(1-x+gain*x)
    # Independent read noise and correlated luminance noise, signal dependent.
    std = sigma[:,None,None,None]*np.sqrt(.52+.96*latent/255)
    amount = chroma[:,None,None,None]
    mono = rng.standard_normal(x.shape[:-1]+(1,),dtype=np.float32)
    channels = rng.standard_normal(x.shape,dtype=np.float32)
    noise = std*(mono*np.sqrt(1-amount**2)+channels*amount)
    return latent, np.rint(np.clip(latent+noise,0,255)).astype(np.uint8)


def tone(rgb,lift):
    x = rgb/255
    return rgb+rgb*(1-x)*(lift[:,None,None]*(1.3-.65*x)+.12*(1-2*x))


def delta(rgb,sigma):
    # Per-neighbour maximum channel distance protects isoluminant colour edges too.
    diff = rgb[:,1:].astype(np.float32)-rgb[:,:1]
    d = np.abs(diff).max(axis=3)/(8+2.6*sigma[:,None,None])
    return (diff/(1+d[...,None]**4)).mean(axis=1)


def desired(source):
    # Art direction for the clean reference, independent of the simulated camera errors.
    # Bias highlights much less than midtones. Preserve deliberately very dark scenes.
    center = source[:,0].astype(np.float32)
    y = center @ np.array([.299,.587,.114],np.float32)
    highlight = np.clip(((y>220).mean(1)-.06)/.47,0,1)
    shadows = np.clip((120-y.mean(1))/90,0,1)
    return tone(center,(.15+.07*shadows)*(1-.8*highlight))


def labels(source, latent, raw, sigma):
    # Solve the least squares lift and detail-preserving mixing coefficients
    # against clean targets separately, so noise is never rewarded as brightness.
    def coefficient(direction, residual):
        return (direction*residual).sum((1,2))/np.maximum(1e-5,(direction**2).sum((1,2)))
    clean = latent[:,0]
    x = clean/255
    base = tone(clean,np.zeros(len(clean)))
    lift = coefficient(clean*(1-x)*(1.30-.65*x),desired(source)-base)
    step = delta(raw,sigma)
    amount = coefficient(step,clean-raw[:,0])
    return np.column_stack([np.clip(lift,0,LIFT_CAP), sigma,
                            np.where(sigma==0,0,np.clip(amount,0,STRENGTH_CAP))])


def fit(folder):
    rng = np.random.default_rng(SEED)
    x,y = [],[]
    counts = {'video':0,'photo':0}
    for _,kind,seq in data(folder,'train'):
        counts[kind] += len(seq)
        for i in range(24):
            size = len(seq)
            # Include high-key and brightened reference controls across noise levels.
            if i < 6:
                stops = rng.uniform(-.75,-.10,size)
            elif i < 12:
                stops = np.zeros(size)
            else:
                stops = rng.uniform(.08,1.05,size)
            sigma = rng.uniform(.8,22,size) if i%6>1 else np.zeros(size)
            if i%6==1:
                sigma = rng.uniform(.3,3.8,size)
            chroma = rng.uniform(.12,1,size)
            latent,raw = dim_and_noise(seq,stops,sigma,chroma,rng)
            x.append(features(pack(raw)))
            y.append(labels(seq,latent,raw,sigma)/SCALES)
    x = np.concatenate(x)
    y = np.concatenate(y).astype(np.float32)
    scaler = StandardScaler().fit(x)
    net = MLPRegressor(hidden_layer_sizes=(32,16),alpha=.035,learning_rate_init=.003,
                       batch_size=128,random_state=SEED,max_iter=175,tol=.000015,n_iter_no_change=16)
    net.fit(np.clip(scaler.transform(x),-4,4),y)
    arrays = [scaler.mean_,scaler.scale_]
    for weight,bias in zip(net.coefs_,net.intercepts_):
        arrays.extend([weight,bias])
    raw = b'LS01'+b''.join(a.astype('>f4').tobytes() for a in arrays)
    return raw+hashlib.sha256(raw).digest(), dict(seed=SEED,epochs=net.n_iter_,examples=len(x),references=counts)


def load(blob):
    assert blob[:4]==b'LS01' and hashlib.sha256(blob[:-32]).digest()==blob[-32:]
    values = np.frombuffer(blob[4:-32],dtype='>f4').astype(np.float32)
    shapes = [(32,),(32,),(32,32),(32,),(32,16),(16,),(16,3),(3,)]
    counts = [np.prod(shape) for shape in shapes]
    assert len(values)==sum(counts)
    return [v.reshape(shape) for v,shape in zip(np.split(values,np.cumsum(counts)[:-1]),shapes)]


def predict(model,packed):
    mean,scale,w1,b1,w2,b2,w3,b3 = model
    x = features(packed)
    h = np.clip((x-mean)/scale,-4,4)
    h = np.maximum(0,h@w1+b1)
    h = np.maximum(0,h@w2+b2)
    lift,sigma,amount = ((h@w3+b3)*SCALES).T
    # Respect very dark scenes, bright skies and near-zero measured noise.
    room = np.clip((191-x[:,7])/78,0,1)
    dark = np.clip((x[:,7]-3)/35,0,1)
    ceiling = LIFT_CAP*room*dark*(1-.60*np.clip(x[:,10]*2,0,1))
    sigma = np.clip(sigma,0,22)
    # A minimum lift protects underexposed, noisy frames when the estimator is uncertain.
    floor = (.09+.24*np.clip((sigma-2)/8,0,1))*room*dark
    lift = np.minimum(np.maximum(lift,floor),ceiling)
    ramp = np.clip((sigma-1.35)/2.4,0,1)*np.clip((.98-x[:,12])/.30,0,1)
    amount = np.clip(amount,0,STRENGTH_CAP)*ramp
    return np.column_stack([lift,sigma,amount])


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('folder',type=Path)
    parser.add_argument('--export',action='store_true')
    args = parser.parse_args()
    blob,report = fit(args.folder)
    report.update(sha256=hashlib.sha256(blob).hexdigest(),bytes=len(blob))
    (ASSET if args.export else args.folder/'soft.bin').write_bytes(blob)
    (args.folder/'fit.json').write_text(json.dumps(report,indent=2)+'\n')
    print(report)
