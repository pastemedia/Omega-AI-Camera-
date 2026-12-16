"""Create motion sequences from licensed source clips and CC0 panoramic photographs."""
import argparse
import json
from pathlib import Path
import subprocess
import sys

import numpy as np
from scipy.ndimage import map_coordinates

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "skills"))
from prepare import SOURCES, radiance, verify

CLIPS = json.loads((HERE / 'clips.json').read_text())
PANORAMAS = [s for s in SOURCES if s['name'].endswith('.hdr')]
FPS = 24
SECONDS = 6
LENGTH = FPS * SECONDS


def pan(image, index):
    """Perspective view on a steady head, a slow zoom or a quick pan."""
    t = np.arange(LENGTH)[:, None, None] / LENGTH
    y, x = np.indices((18, 32), dtype=np.float64)
    z = 22 + (4*t if index % 3 == 2 else 0)
    x, y = (x-15.5)/z, (8.5-y)/z
    angle = index*45 + (t-.5)*[0, 12, -18, 55, -4, 24, -45, 6][index]
    pitch = np.deg2rad((-1)**index*8 + (3*t if index % 2 else 0))
    depth = np.cos(pitch) - y*np.sin(pitch)
    up = np.sin(pitch) + y*np.cos(pitch)
    col = ((np.arctan2(x,depth) + np.deg2rad(angle))/np.pi+1)*512 - .5
    row = (.5 - np.arctan2(up, np.hypot(x,depth))/np.pi)*512 - .5
    rgb = np.stack([map_coordinates(c, np.broadcast_arrays(row,col), mode='grid-wrap', order=1)
                    for c in image.transpose(2,0,1)], axis=-1)
    luminance = rgb @ [.2126,.7152,.0722]
    # The camera key is fixed at the opening frame so changes during pans are real.
    key = .235 / max(1e-7, np.exp(np.log(np.maximum(luminance[0], 1e-8)).mean()))
    mapped = np.clip(rgb*key/(1+key*luminance[...,None]), 0, 1)**(1/2.2)
    return np.rint(mapped*255).astype(np.uint8)


def extract(path):
    # Sample RGB texel centres, as in the GL_LINEAR readback on the phone. Area
    # resampling would smooth away motion and texture across very large blocks.
    w,h = map(int,subprocess.check_output([
        'ffprobe','-v','error','-select_streams','v:0','-show_entries','stream=width,height',
        '-of','csv=p=0',str(path)]).split(b','))
    y,x = np.indices((18,32))
    u,v = (x+.5)*w/32-.5, (y+.5)*h/18-.5
    x,y = u.astype(int),v.astype(int)
    dx,dy = (u-x)[...,None], (v-y)[...,None]
    frames = []
    with subprocess.Popen([
        'ffmpeg','-loglevel','error','-threads','2','-noautorotate','-i',str(path),'-t','36','-an',
        '-vf',f'fps={FPS}','-pix_fmt','rgb24','-f','rawvideo','-'],stdout=subprocess.PIPE) as proc:
        while raw := proc.stdout.read(h*w*3):
            frame = np.frombuffer(raw, np.uint8).reshape(h,w,3)
            a = frame[y,x]*(1-dx)+frame[y,x+1]*dx
            b = frame[y+1,x]*(1-dx)+frame[y+1,x+1]*dx
            frames.append(np.rint(a*(1-dy)+b*dy).astype(np.uint8))
        if proc.wait():
            raise ValueError(f'Failed to decode {path}')
    frames = np.stack(frames)
    if len(frames) < LENGTH:
        raise ValueError(f'{path} is too short')
    return np.stack([frames[t:t+LENGTH] for t in range(0, len(frames)-LENGTH+1, LENGTH)])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('folder', type=Path)
    parser.add_argument('--download', action='store_true')
    args = parser.parse_args()
    assignments = {}
    for source in PANORAMAS + CLIPS:
        for group in [source['group'], source['sha256']]:
            assert assignments.setdefault(group, source['split']) == source['split']
        is_pan = source in PANORAMAS
        if not is_pan:
            key = 'video:' + source['author']
            assert assignments.setdefault(key, source['split']) == source['split']
        path = args.folder / ('refs' if is_pan else 'footage') / source['name']
        path.parent.mkdir(exist_ok=True, parents=True)
        verified = verify(path, source, args.download)
        if is_pan:
            scene = radiance(verified)
            data = np.stack([pan(scene,i) for i in range(8)])
        else:
            data = extract(path)
        folder = args.folder / 'sequences' / source['split']
        folder.mkdir(exist_ok=True, parents=True)
        np.save(folder / (path.name+'.npy'), data)
        print(source['split'], path.name, data.shape, flush=True)


if __name__ == '__main__':
    main()
