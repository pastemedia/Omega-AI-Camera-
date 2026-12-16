# Luma EV advice

The optional meter predicts a direction for the exposure compensation slider. It cannot change exposure. A return value of −1 suggests lowering exposure, +1 suggests lifting it and 0 withholds advice. No preview data is retained.

## Reproduce

Run from the Android project root with the dependencies pinned in `training/requirements.txt`. The first step downloads only missing sources and verifies SHA-256. If the workspace already contains prepared views, start with the second step.

```sh
python3 training/skills/prepare.py ../scratch/skills35 --download
OPENBLAS_NUM_THREADS=1 python3 training/skills/meter.py ../scratch/skills35/views
```

The trainer writes `meter_metrics.json` and `app/src/main/assets/luma_meter_v1.bin`. Add `--dev-only` to inspect training and development metrics without reading test images or writing results. The 184-byte asset contains the ASCII signature LME1, a float32 score threshold, three rows of 12 float32 parameters in lower/hold/lift order, and a SHA-256 digest of the preceding bytes. All numbers are big-endian. The Android loader rejects missing, corrupted or invalid weights.

## Method

The data come from 54 [Poly Haven CC0 panoramas](https://polyhaven.com/license), credited and hashed in `sources.json`. All 12 perspective views of a panorama stay together. The split contains 33 training scenes, six development scenes and 15 test scenes. No additional photographs enter training.

Each 72 × 96 view starts in linear RGB. The reference exposure places the weighted geometric mean luminance at 18% gray. It combines a full-frame log average at 65% with the central half-width, half-height region at 35%. For each view we simulate offsets of 0, ±0.4, ±1.25, ±2 and ±2.75 EV. The first three offsets from −0.4 through +0.4 count as neutral. Larger offsets receive a target in the opposite direction. The training set contains 10,692 rendered examples using hard clipping, a shoulder and a higher-contrast gamma curve.

A three-class logistic regression uses luma percentiles (2, 10, 25, 50, 75, 90 and 98), arithmetic and floor-stabilized geometric means, fractions at or below 16 and at or above 245, and a bias. Training uses L2 regularization with C = 12. A development-only search selects the lowest score threshold from a fixed grid starting at 0.90 that gives no wrong-direction suggestions, no exact-reference suggestions, and at most 0.5% neutral suggestions. The first threshold qualified. The score is a decision rule, not a calibrated probability of aesthetic improvement.

Runtime checks require at least 256 pixels and 20 levels of spread between the second and 98th percentiles. A lift requires a median no brighter than 90, at most 2% near-white pixels and under 60% near-black pixels. A reduction requires a median of at least 150, a 90th percentile of at least 210 and at most 4% near-black pixels.

## Results and limits

The final test used 180 views of 15 unseen panoramas. The stress check re-rendered those same views with a stronger shoulder and a gamma of 2.6, excluded from training and threshold selection.

| Synthetic test | Previews | Correct / suggested | Direction reversed | Neutral suggestions | Correction recall |
| --- | ---: | ---: | ---: | ---: | ---: |
| Three standard curves | 4,860 | 2,665 / 2,675 | 0 | 10 / 1,620 | 82.25% |
| Unseen compressed curve | 1,620 | 680 / 680 | 0 | 0 / 540 | 62.96% |

On the standard test, two of the 540 exact references received unnecessary advice. Precision counts all neutral suggestions as errors. Correction recall counts abstentions as misses when a correction was requested. The matrices in the JSON use target rows and prediction columns, both ordered lower, hold, lift.

These correlated synthetic variants test recovery of a specified metering rule. They cannot establish preferred exposure, real sensor accuracy, image quality, or equivalence to a particular camera. Silhouettes, snow, deliberate low-key lighting, local HDR, preview padding and device-specific tone mapping can change or confuse the result. Test the suggestions on real hardware before relying on them.
