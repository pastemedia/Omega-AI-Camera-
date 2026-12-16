# Soft light for enhanced photos and CINE video

Luma 3.7 uses one small model for the two capture paths. It estimates how far to lift midtones, the noise level in 8-bit RGB values and how much to smooth. The camera applies a gentle contrast curve and an edge-aware filter with those settings. This is a learned adjustment to the rendered image. It cannot recover clipped detail or change the sensor exposure.

The [packaged model](../../app/src/main/assets/luma_soft_v1.bin) is 6,832 bytes. It runs locally. No images are uploaded and the app does no training on the phone. [Full metrics](metrics.json) include the seed, model hash and separate development and test scores.

## What the test shows

These results pool moderate and dim conditions on sources excluded from fitting. We simulated underexposure and added grain to real images and video frames. Every case uses 576 sampled pixel neighbourhoods. Mean brightness is luma in the range 0–255. Grain error is the mean per-case RGB root mean square error relative to the corresponding clean input. We apply the same predicted tone curve to the noisy input, the smoothed output and the clean comparison so brightness alone cannot account for the reduction.

| Input | Cases | Mean brightness before → after | Grain error without → with smoothing | Reduction |
| --- | ---: | ---: | ---: | ---: |
| Photos | 424 | 96.94 → 120.37 | 10.25 → 5.74 | 44.0% |
| Video frames | 432 | 106.64 → 125.15 | 10.07 → 5.35 | 46.9% |

- With no simulated damage, smoothing stayed off on 203 of 212 photo views and all 216 video frames. Mean brightness still rose by 9.09 and 8.33 levels respectively.
- On artificially brightened controls the model often added more lift than desired. Mean error relative to the creative target rose from 5.62 to 9.68 levels on photos and from 5.82 to 10.62 on video. Even a scene with a bright sky can have a dark average. Turn Soft light off if midtones look too bright.
- Across the test clips and all four conditions, the mean absolute step in the brightness control fell from 0.00737 to 0.00185 with temporal smoothing. This measures model targets sampled at 6 Hz after interpolation. It does not measure visible flicker or frame delivery.

The measurements isolate Soft light before photo styles, CINE colour processing, JPEG compression and video encoding. The simulation uses the centre pixel for RGB. In video, linear sampling for the colour controller can change those RGB values while the grain measurement uses native pixel centres. A phone may already apply sharpening, noise reduction, stabilisation and its own tone curve. The comparisons cannot establish gains over an earlier app, a stock camera or a particular phone.

The sources are disjoint across partitions. An early test run showed excessive lift on the snowy clip. We used that observation to refine the brightness limits and include more bright examples in training. Treat these scores as development evidence. A fresh test with unseen phone captures remains necessary. Fine textures, skin, indoor light, motion, intentional darkness and sustained recording on lower-power hardware need particular attention.

## Data and fitting

The [photo manifest](../skills/sources.json) and [video manifest](../video/clips.json) list authors, groups, splits, source URLs and SHA-256 hashes. See [photo provenance](../skills/README.md#data-provenance) and [video rights and credits](../video/README.md#sources-and-split) for the terms and limitations of the reference material. No user albums or private recordings were used. Source images and footage are excluded from the app.

| Sources and samples | Training | Development | Test |
| --- | ---: | ---: | ---: |
| Poly Haven CC0 HDR panoramas | 33 | 6 | 15 |
| NASA Kennedy Space Center photographs | 10 | 2 | 4 |
| Derived photo views | 476 | 88 | 212 |
| Public-domain or CC0 video clips | 5 | 1 | 3 |
| Sampled video frames | 346 | 57 | 216 |

[Preparation](prepare_soft.py) checks hashes and group assignments. Each panorama contributes 12 perspectives. Each JPEG contributes the full image and seven crops. Clips contribute up to 12 seconds at six samples per second. We extract a 32 × 18 grid of centre pixels and their four immediate neighbours at each view’s resolution. Crops from one photo and adjacent frames of a clip are correlated.

[Training](train.py) makes 24 variants of each of the 822 training views and frames, giving **19,728 examples**. It varies brightness in odds space, then adds signal-dependent Gaussian noise with both shared and independent channel components. The target is a hand-designed, gently lifted rendering of the clean reference. Least squares fits the lift against that rendering and the smoothing coefficient against the undamaged pixels at the simulated exposure. The known simulated noise level supplies the third training signal. No human retoucher ratings or graded film pairs were used.

The 32 features include luma percentiles, clipping and colour spread, local residuals and opposing gradients. A two-hidden-layer ReLU network with 32 and 16 units learns all three outputs. The exported LS01 file stores feature scaling, network weights and a SHA-256 checksum. The fit used seed 37002 and stopped after 86 epochs. Identical fits were reproduced in the build environment.

## Runtime checks

- [SoftModel](../../app/src/main/java/studio/luma/SoftModel.kt) bounds lift for near-black and high-key scenes, reduces it for clipped channels and suppresses smoothing for low estimated noise. Each neighbour contributes less as its largest RGB difference grows. This protects colour boundaries even when luma is similar.
- [Photo rendering](../../app/src/main/java/studio/luma/SoftPhoto.kt) uses fixed-point weights and a tone table. The saved copy uses the single exposure or completed merge. The original JPEG, Pro files and later review edits bypass Soft light. A missing model returns photo processing to the existing rules. Camera looks uses a separately prepared, scaled preview.
- [CINE](../../app/src/main/java/studio/luma/CinemaEffect.kt) keeps its linear RGB readback for colour estimation. The alpha byte carries detail and edge measurements from five native texel centres. Preview and encoder share one effect. The video controller smooths lift over a 700 ms time constant and noise parameters over 440 ms, interpolates over 100 ms and resets on detected cuts or long gaps. A user gesture holds the lift target for four samples. The filter never blends different frames.
- [Model tests](../../app/src/test/java/studio/luma/SoftModelTest.kt) can replay all 848 photo and 864 video inputs across four test conditions. The replay checks the Android model and video control values against Python at the same timestamps. [Photo tests](../../app/src/test/java/studio/luma/SoftPhotoTest.kt) cover edge protection, original preservation, previews, filters, failed masks, burst processing, noise control and unavailable weights.

## Reproduce from the repository root

Use Python 3.12, the pinned dependencies and FFmpeg with ffprobe. The reported build used FFmpeg 7.1.5 on Linux. Library versions, video decoders and CPU implementations can affect exact numbers. Keep reference data outside the repository.

```sh
python3 -m pip install -r training/requirements.txt
export OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1
data="$(mktemp -d)"
python3 training/soft/prepare_soft.py "$data" --download
python3 training/soft/train.py "$data"
python3 training/soft/evaluate.py "$data"
cmp "$data/soft.bin" app/src/main/assets/luma_soft_v1.bin
python3 training/soft/evaluate.py "$data" --test --verify --parity "$data/parity.bin"
LUMA_SOFT_PARITY="$data/parity.bin" ./gradlew :app:testDebugUnitTest --rerun-tasks
```

For an offline rerun, populate `$data/refs` and `$data/footage` with the verified originals and omit `--download`. The first fit and evaluation write to the working folder. The verification step checks the packaged model against [the recorded results](metrics.json). To intentionally replace the model and report, run the following commands after development evaluation.

```sh
python3 training/soft/train.py "$data" --export
python3 training/soft/evaluate.py "$data" --test --parity "$data/parity.bin"
```

[Evaluation](evaluate.py) uses four fixed conditions. The triples below give attenuation in stops, base noise in 8-bit levels and the independent channel coefficient. The `noisy` rows in the report pool moderate and dim samples.

| Condition | Attenuation | Noise | Independent coefficient |
| --- | ---: | ---: | ---: |
| Clean | 0 | 0 | 0 |
| Moderate | 0.35 | 6 | 0.40 |
| Dim | 0.85 | 15 | 0.65 |
| Bright | −0.35 | 2 | 0.75 |
