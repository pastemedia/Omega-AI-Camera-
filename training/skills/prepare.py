"""Validate source identities and sample perspective views of CC0 HDR panoramas."""
import argparse
import hashlib
import io
import json
import time
import urllib.request
from pathlib import Path

import numpy as np
from scipy.ndimage import map_coordinates

HERE = Path(__file__).parent
SOURCES = json.loads((HERE / 'sources.json').read_text())


def verify(path, row, download=False):
    if not path.exists() and download:
        request = urllib.request.Request(row['url'], headers={'User-Agent': 'LumaCamera/3.5 (offline training)'})
        with urllib.request.urlopen(request, timeout=40) as response:
            raw = response.read()
        if hashlib.sha256(raw).hexdigest() != row['sha256']:
            raise ValueError('Source changed: ' + row['name'])
        path.write_bytes(raw)
        time.sleep(.5)
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != row['sha256']:
        raise ValueError('Source changed: ' + row['name'])
    return data


def radiance(data):
    """Standard RGBE scanlines. Reject unexpected image layouts."""
    stream = io.BytesIO(data)
    while (line := stream.readline()) and line.strip():
        pass
    if stream.readline().strip() != b'-Y 512 +X 1024':
        raise ValueError('Expected the 1k RGBE version')
    out = bytearray()
    for y in range(512):
        if stream.read(4) != bytes((2, 2, 4, 0)):
            raise ValueError('Invalid scanline')
        end = len(out) + 4096
        while len(out) < end:
            n = stream.read(1)[0]
            if n == 0:
                raise ValueError('Invalid run')
            out.extend(stream.read(1)*(n-128) if n > 128 else stream.read(n))
        if len(out) != end:
            raise ValueError('Invalid scanline length')
    rgbe = np.frombuffer(out, np.uint8).reshape(512, 4, 1024).transpose(0, 2, 1)
    return np.ldexp(rgbe[:, :, :3].astype(np.float32), rgbe[:, :, 3:].astype(np.int32) - 136)


def views(rgb):
    # Alternating camera elevation at 30-degree yaw intervals. Vertical FoV 72 degrees.
    y, x = np.indices((96, 72), dtype=np.float64)
    scale = np.tan(np.deg2rad(36)) / 48
    y, x = (47.5-y)*scale, (x-35.5)*scale
    for angle in range(0, 360, 30):
        pitch = np.deg2rad(9 if angle % 60 == 0 else -9)
        z = np.cos(pitch) - y*np.sin(pitch)
        up = np.sin(pitch) + y*np.cos(pitch)
        col = ((np.arctan2(x,z) + np.deg2rad(angle))/np.pi+1)*512 - .5
        row = (.5 - np.arctan2(up, np.hypot(x,z))/np.pi)*512 - .5
        yield np.stack([map_coordinates(c, (row,col), mode='grid-wrap', order=1)
                        for c in rgb.transpose(2, 0, 1)], axis=-1)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('folder', type=Path)
    parser.add_argument('--download', action='store_true')
    args = parser.parse_args()
    assert len(set(s['sha256'] for s in SOURCES)) == len(SOURCES)
    groups = {}
    refs = args.folder / 'refs'
    refs.mkdir(exist_ok=True, parents=True)
    for ref in SOURCES:
        path = refs / ref['name']
        assert groups.setdefault(ref['group'], ref['split']) == ref['split']
        raw = verify(path, ref, args.download)
        if path.suffix == '.hdr':
            folder = args.folder / 'views' / ref['split']
            folder.mkdir(parents=True, exist_ok=True)
            samples = np.stack(list(views(radiance(raw))))
            assert samples.shape == (12, 96, 72, 3) and np.all(np.isfinite(samples))
            np.save(folder / (path.stem + '.npy'), samples)
            print(path.stem, flush=True)


if __name__ == '__main__':
    main()
