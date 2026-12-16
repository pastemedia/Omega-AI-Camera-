"""Build sparse five-pixel neighbourhoods at capture resolution without resizing first."""
import argparse
import json
from pathlib import Path
import subprocess
import sys

import numpy as np
from PIL import Image
from scipy.ndimage import map_coordinates

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / 'skills'))
from prepare import SOURCES, radiance, verify

CLIPS = json.loads((HERE.parent/'video/clips.json').read_text())
ALL = SOURCES + CLIPS
POINTS = 32*18


def cross(image):
    h,w = image.shape[:2]
    v,u = np.indices((18,32))
    x = ((u.ravel()*2+1)*w//64)[None,:] + np.array([0,0,0,-1,1])[:,None]
    y = ((v.ravel()*2+1)*h//36)[None,:] + np.array([0,-1,1,0,0])[:,None]
    return image[y.clip(0,h-1),x.clip(0,w-1)]


def perspectives(image):
    # A fixed field of view with alternating elevation, sampled directly in RGBE space.
    y,x = np.indices((180,320))
    x,y = (x-159.5)/175, (89.5-y)/175
    for angle in range(0,360,30):
        pitch = np.deg2rad(10 if angle % 60 else -10)
        z = np.cos(pitch)-y*np.sin(pitch)
        up = np.sin(pitch)+y*np.cos(pitch)
        col = ((np.arctan2(x,z)+np.deg2rad(angle))/np.pi+1)*512-.5
        row = (.5-np.arctan2(up,np.hypot(x,z))/np.pi)*512-.5
        rgb = np.stack([map_coordinates(c, (row,col), mode='grid-wrap',order=1)
                        for c in image.transpose(2,0,1)], axis=-1)
        lum = rgb @ [.2126,.7152,.0722]
        key = .235/max(1e-7,np.exp(np.log(np.maximum(lum,1e-8)).mean()))
        yield np.rint(255*np.clip(rgb*key/(1+key*lum[...,None]),0,1)**(1/2.2)).astype(np.uint8)


def frames(path):
    w,h = map(int,subprocess.check_output([
        'ffprobe','-v','error','-select_streams','v:0','-show_entries','stream=width,height',
        '-of','csv=p=0',str(path)]).split(b','))
    with subprocess.Popen([
        'ffmpeg','-loglevel','error','-threads','2','-noautorotate','-i',str(path),'-t','12',
        '-an','-vf','fps=6','-pix_fmt','rgb24','-f','rawvideo','-'],stdout=subprocess.PIPE) as proc:
        while raw := proc.stdout.read(w*h*3):
            yield np.frombuffer(raw,np.uint8).reshape(h,w,3)
        if proc.wait():
            raise ValueError('Video decode failed: '+path.name)


def crops(path):
    with Image.open(path) as f:
        image = np.array(f.convert('RGB'))
    yield image
    h,w = image.shape[:2]
    for cx,cy in [(0,0),(0,1),(1,0),(1,1),(.5,.5),(.5,0),(.5,1)]:
        x,y = int(w*.48*cx),int(h*.48*cy)
        yield image[y:y+h//2,x:x+w//2]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('folder',type=Path)
    parser.add_argument('--download',action='store_true')
    args = parser.parse_args()
    assignments = {}
    for s in ALL:
        video = s in CLIPS
        for key in [s['sha256'],s['group']] + (['video:'+s['author']] if video else []):
            assert assignments.setdefault(key,s['split']) == s['split']
        path = args.folder/('footage' if video else 'refs')/s['name']
        path.parent.mkdir(exist_ok=True,parents=True)
        raw = verify(path,s,args.download)
        if video:
            stream = frames(path)
        elif path.suffix == '.hdr':
            stream = perspectives(radiance(raw))
        else:
            stream = crops(path)
        data = np.stack([cross(rgb) for rgb in stream])
        out = args.folder/'crosses'/s['split']
        out.mkdir(exist_ok=True,parents=True)
        np.save(out/(path.name+'.npy'),data)
        print(s['split'],path.name,len(data),flush=True)


if __name__ == '__main__':
    main()
