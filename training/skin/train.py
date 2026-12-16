"""Fit a bounded local luminance smoother. No downloaded images or personal data."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from scipy.ndimage import gaussian_filter

SEED = dict(train=35017, dev=35139, test=35579)
# RGB anchors for the simulated materials. Each split uses different anchors.
TONES = dict(train=[[65,42,33],[98,65,50],[129,79,56],[170,126,100],[201,155,134],[223,197,170]],
             dev=[[73,49,38],[121,88,66],[189,151,109],[215,186,163]],
             test=[[59,39,31],[110,68,49],[157,116,91],[197,163,144],[228,195,180]])
# Parameters: optical texture width, texture amplitude, noise amplitude, spatial
# noise correlation width, transient speckle amplitude, lighting slope.
PROFILES = {
 'train': {'fine':(.48,5,0,0,0,8), 'pores':(.83,6,0,0,0,14),
           'light':(.80,4,2.2,0,6,10), 'grain':(.52,4,4.5,0,13,18),
           'soft':(1.05,3,2.7,.53,10,16),'dim':(.75,3,7,.28,12,20),
           'speckle':(.88,3.7,.8,0,17,10), 'mixed':(.9,3.5,3.5,.35,8,15),
           'diffuse':(1,4.5,2.8,.23,8,11)},
 'dev': {'clean':(.7,5.5,0,0,0,12),'soft':(.75,3.6,3,.42,7,20),
         'speckle':(1,4,1.1,.33,14,18),'grain':(.6,4.5,5.5,0,9,14)},
 'test': {'clean':(.63,5,0,0,0,19),'subtle':(.93,4.6,1.6,.20,7,15),
          'grain':(.69,3.4,4,0,11,11),'correlated':(.71,4.3,3.8,.59,8,17),
          'speckle':(.77,3.1,.95,0,16,12),'low_light':(.95,3.2,6.2,.35,14,22)}
}
# Masks are measured relative to a horizontal pair of eye landmarks.
# d = inter-eye distance in pixels, origin = midpoint of the eyes.
def grid(d):
    y,x = np.mgrid[-d:d+1, -d:d+1]
    return x.astype('f')/d, y.astype('f')/d


def make_pair(rng, tone, profile, d):
    x,y = grid(d)
    blur,texture,noise,corr,spot,slope = profile
    def field(sd):
        a = gaussian_filter(rng.standard_normal(x.shape), sd)
        return a / a.std()
    # Preserve simulated pores, permanent marks, wrinkles and facial features.
    a = rng.uniform(0,2*np.pi)
    surface = slope*(x*np.cos(a)+y*np.sin(a)) + 2.6*field(5)
    surface += texture*(field(blur)*.8 + field(1.7)*.28)
    marks = (rng.random(x.shape)<.003) * rng.uniform(4,18,x.shape)
    surface -= gaussian_filter(marks,.85)*4
    surface -= 11*np.exp(-((y-.45-.08*np.sin(7*x+a))/.025)**2)
    eye = ((abs(x)-.50)/.19)**2 + (y/.085)**2 < 1
    lip = (x/.34)**2 + ((y-.91)/.074)**2 < 1
    brow = (abs(abs(x)-.50)<.27) & (abs(y+.22+.02*np.cos(10*x))<.03)
    nose = (x/.16)**2 + ((y-.52)/.082)**2 < 1
    surface -= 41*(eye|lip|brow|nose)
    # A hard shadow crosses one cheek. A saturated edge tests chroma guards.
    surface -= 42*((x<-.65) & (y>.17))
    color = np.array(tone)+rng.uniform(-3,3,(1,1,3))
    clean = surface[:,:,None] + color
    clean[:,:,0] += field(3)*1.5
    clean[:,:,2] += field(4)*2
    clean[(x>.51)&(y>.60)] += [-47,22,38]
    # Nuisance components have symmetric signs. No colour or brightness target.
    transient = rng.choice([-1,1],x.shape) * (rng.random(x.shape)<.012)
    transient = gaussian_filter(transient.astype(float), .46) * 1.4 * spot
    signal = noise*field(corr) + transient
    raw = clean + signal[:,:,None] + rng.normal(size=clean.shape)*(.13*noise)
    return [np.clip(np.floor(q+.5),0,255).astype(np.int32) for q in [raw,clean]]


def luma(a):
    return (77*a[:,:,0] + 150*a[:,:,1] + 29*a[:,:,2]) >> 8


def texture_code(c, d):
    # Estimate the ratio of high-frequency to directional structure from
    # three small patches on the forehead and cheeks. No absolute luminance.
    lap = grad = 0
    for x,y in ((-.58,.49),(.58,.49),(0,-.63)):
        i,j = int((1+y)*d+.5),int((1+x)*d+.5)
        q=c[i-6:i+7,j-6:j+7]
        n,s,e,w=q[:-2,1:-1],q[2:,1:-1],q[1:-1,2:],q[1:-1,:-2]
        lap += np.minimum(48,abs(4*q[1:-1,1:-1]-n-s-e-w)).sum()
        grad += np.minimum(48,abs(n-s)+abs(e-w)).sum()
    return min(7,max(0,lap*8//max(1,grad)-4))


def evaluate_pixels(raw, target, d, radius):
    """Match FaceRetouch.smooth on this geometry, with nose at (0,.5), lips at .91."""
    # Match Kotlin Float coordinates and operation order at the lobe edges.
    iy,ix = np.mgrid[-d:d+1, -d:d+1]
    ux = np.float32(1/d)
    x,y = ix.astype('f')*ux, iy.astype('f')*ux
    lips = (np.float32(d + np.float32(.91)*d) - d)*ux
    nose = (np.float32(d + np.float32(.50)*d) - d)*ux
    forehead = y < -.42
    mask = forehead | ((y>=.23) & (y<=lips-.20) & ((abs(x)>=.28)|(y>=nose+.22)))
    tx = np.where(forehead,x/.61,(abs(x)-.58)/.34)
    ty = np.where(forehead,(y+.63)/.22,(y-.49)/.28)
    edge = 1 - tx*tx - ty*ty
    edge = np.where(forehead,edge,np.minimum(edge,(lips-.20-y)*6))
    mask &= edge>0
    mask[:radius,:] = mask[-radius:,:] = mask[:,:radius] = mask[:,-radius:] = False
    py,px = np.nonzero(mask)
    c = luma(raw)
    chroma = raw[:,:,[0,2]]-raw[:,:,1:2]
    def cheek(side):
        i,j=np.mgrid[-2:3,-2:3]
        cx = np.floor((d + d*(side*.58 + i.astype('f')*.04)).astype(float)+.5).astype(int)
        cy = np.floor((d + d*(.49 + j.astype('f')*.04)).astype(float)+.5).astype(int)
        return np.median(chroma[cy,cx],axis=(0,1)).astype(int)
    skin = np.where((x[mask]<0)[:,None], cheek(-1),cheek(1))
    mismatch = np.max(abs(chroma[mask]-skin),axis=1)
    safe = (mismatch<36) & np.all((raw[mask]>=6)&(raw[mask]<=249),axis=1)
    around=[]
    for r in (1,radius):
        for i,j in [(-r,0),(r,0),(0,r),(0,-r)]:
            around.append(c[py+i,px+j])
            safe &= np.all(abs(chroma[mask]-chroma[py+i,px+j])<32,axis=1)
    n,s,e,w,fn,fs,fe,fw = around
    center = c[mask]
    span = np.ptp(np.array(around+[center]),axis=0)
    r8 = sum(around) - 8*center
    gradient = abs(n+fn-s-fs)+abs(e+fe-w-fw)
    def bucket(q):
        return np.minimum(7,q)
    idx = ((texture_code(c,d)*8 + bucket(abs(r8)>>3))*8 +
           bucket(span>>2))*8 + bucket(gradient>>2)
    thickness = np.minimum(1,edge[mask]*np.float32(1.6))
    detail = np.clip(36-span,0,16).astype('f')/16
    color = np.minimum(1,(36-mismatch).astype('f')/20)
    gain = (thickness*detail)*color*safe
    correction = (luma(target)-c)[mask]
    return idx, r8.astype('f')*.125, gain, correction, mask


def delta(residual, gain, weight, strength):
    # Kotlin roundToInt uses nearest with half ties toward +infinity.
    product = (residual*weight) * (gain*strength)
    return np.clip(np.floor(product.astype(float)+.5),-5,5).astype(np.int32)


def examples(split, repeats):
    rng = np.random.default_rng(SEED[split])
    for name, profile in PROFILES[split].items():
        for colorno,tone in enumerate(TONES[split]):
            for k in range(repeats):
                # Train on patches with varied support radii. For evaluation the
                # radius always follows the app rule, including larger portraits.
                if split=='train':
                    d = 64
                    radius = rng.choice([2,2,2,2,2,2,2,3,4,5,6,7,8])
                else:
                    d = (64,80,96,112,128,144,160,240)[k%8]
                    radius = max(2,min(8,int(d/90+.5)))
                settings = np.array(profile)*rng.uniform(.86,1.14,6) if split=='train' else profile
                pair = make_pair(rng,tone,settings,d)
                yield name, colorno, evaluate_pixels(*pair,d,radius)


def train():
    xx = np.zeros(4096)
    xy = np.zeros(4096)
    count = 0
    n = 0
    for _,_,(idx,x,gain,target,mask) in examples('train',10):
        valid = gain > 0
        xx += np.bincount(idx,weights=x*x*valid,minlength=4096)
        xy += np.bincount(idx,weights=x*target*valid,minlength=4096)
        count += int(valid.sum())
        n += 1
    # Weighted least squares with local pooling. Rare cells shrink toward 3.4.
    def pool(a):
        return gaussian_filter(a.reshape((8,)*4),.58).ravel()
    # Favor fidelity over excessive flatness. Shrink sparse regions to
    # the original coefficient and keep at least half of the original effect.
    w = np.maximum(.225, (pool(xy) + 64*.45)/(pool(xx) + 64))
    return np.rint(256*np.clip(w,0,.50)).astype('u1'), count, n


def report(table, split):
    out=[]
    for name, tone, (idx,x,gain,target,mask) in examples(split,8):
        for strength in (1.,.5):
            frozen = delta(x,gain,.45,strength)
            prediction = delta(x,gain,table[idx].astype('f')/256,strength)
            assert abs(prediction).max()<=5 and not prediction[gain==0].any()
            rows = {}
            for key,change in [('unchanged',np.zeros_like(target)),('v3.4',frozen),('trained',prediction)]:
                rows[key] = dict(mse=float(np.mean((target-change)**2)),
                                 mae=float(np.mean(abs(target-change))),
                                 bias=float(np.mean(change)))
            out.append(dict(profile=name,tone=tone,strength=strength,pixels=len(idx),scores=rows))
    summaries={}
    for strength in (1.,.5):
        for name in ['all','noisy']+list(PROFILES[split])+[f'tone{i}' for i in range(len(TONES[split]))]:
            subset=[a for a in out if a['strength']==strength and
                    (a['profile']==name or name==f"tone{a['tone']}" or name=='all' or (name=='noisy' and a['profile']!='clean'))]
            def mean(key, metric):
                return np.mean([a['scores'][key][metric] for a in subset])
            summary = {'cases':len(subset)}
            for key in ['unchanged','v3.4','trained']:
                summary[key] = dict(rmse=round(float(np.sqrt(mean(key,'mse'))),5),
                                  mae=round(float(mean(key,'mae')),5),bias=round(float(mean(key,'bias')),5))
            summary['better_than_v34'] = sum(a['scores']['trained']['mse']<a['scores']['v3.4']['mse'] for a in subset)
            summary['worse_than_v34'] = sum(a['scores']['trained']['mse']>a['scores']['v3.4']['mse'] for a in subset)
            summary['max_rmse_regression_v34'] = round(max(0., max(
                a['scores']['trained']['mse']**.5 - a['scores']['v3.4']['mse']**.5 for a in subset)),5)
            summaries[f'{name}_{strength}']=summary
    return summaries


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--test', action='store_true')
    parser.add_argument('--model',type=Path)
    parser.add_argument('--report',type=Path)
    args = parser.parse_args()
    table,count,n=train()
    blob=b'LSK1'+table.tobytes()
    blob+=hashlib.sha256(blob).digest()
    split='test' if args.test else 'dev'
    metrics=dict(seed=SEED, train_cases=n, training_pixels=count,
                 sha256=hashlib.sha256(blob).hexdigest(),split=split, evaluation=report(table,split))
    # Compare complete pixel changes on a deterministic fixture with Android.
    y,x = np.mgrid[0:129,0:129]
    surface = (x*131 + y*107 + x*y*73 + (x ^ y)*3) % 19 - 9
    pattern = (surface[:,:,None]+np.array([160,120,90])).astype(np.int32)
    idx,res,gain,_,mask = evaluate_pixels(pattern,pattern,64,2)
    metrics["parity"]={}
    for name, weights in [('trained',table[idx].astype('f')/256),('v3.4',.45)]:
        output = np.zeros_like(surface, dtype=np.int8)
        output[mask] = delta(res,gain,weights,1.)
        metrics["parity"][name]=hashlib.sha256(output.tobytes()).hexdigest()
    print(json.dumps(metrics,indent=2))
    if args.report: args.report.write_text(json.dumps(metrics,indent=2)+'\n')
    if args.model: args.model.write_bytes(blob)
