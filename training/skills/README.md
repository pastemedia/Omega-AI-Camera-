# Luma 3.5 training report

Luma 3.5 adds four offline models. The four files total 15,156 bytes. Camera decisions use preview luminance. Retouching runs on copies and requires user selection. The user’s phone performs inference only.

| Skill | What was learned | Held-out result |
| --- | --- | --- |
| [Exposure advice](METER.md) | Decide whether a preview justifies raising or lowering exposure | 2,665 of 2,675 suggestions matched the simulated target on 4,860 previews. The model withheld the remaining 2,185 suggestions. Recall for scenes needing correction was 82.25%, falling to 62.96% under a different camera tone curve. |
| [Auto HDR](BRACKET.md) | Choose separate darker and brighter offsets | On 236 high-contrast previews, the mean fraction of usable pixels across three simulated exposures increased from 91.73% with fixed ±1.33 EV to 93.37%. The best constant learned on training data reached 92.57%. |
| [Auto balance](balance_metrics.json) | Correct shifts in midtones, temperature, tint and contrast | On 1,484 altered examples, full-strength mean absolute RGB error fell from 20.07 to 15.23 levels, a 24.1% reduction. Contrast-only inputs regressed on average. |
| [Face retouch](../skin/README.md) | Estimate smoothing strength from local texture | On 240 synthetic controls and defect cases, full-strength luminance RMSE fell from 3.042 in v3.4 to 2.998. Of those cases, 197 improved and 43 regressed. No real portraits were used for this model. |

These are controlled simulations using either real reference photographs or generated skin patches. The tests do not establish photographic preference, image quality on a phone or parity with a professional retoucher. No model in this release was trained from before-and-after edits by human retouchers. Real sensor trials and a blinded comparison by photographers remain necessary. The existing denoiser, style model, face detector and depth model are unchanged.

## Data provenance

[Source manifest](sources.json) lists every reference URL, photographer credit, group, SHA-256 and split. The app ships model weights only. No user photos, private albums or camera uploads were used.

| Source | Training | Development | Test |
| --- | ---: | ---: | ---: |
| Professionally photographed [Poly Haven HDR panoramas](https://polyhaven.com/license), CC0 | 33 | 6 | 15 |
| Kennedy Space Center nature and landscape photographs, credited to NASA photographers | 10 | 2 | 4 |

[Preparation](prepare.py) checks source hashes, decodes Radiance RGBE and projects 12 upright 72 × 96 perspective views per panorama. Each view has a 72-degree vertical field of view. Source assignments stay fixed across experiments. All views, crops and exposure variants of one source belong to the same split. Example counts are correlated and exceed the number of independent scenes.

Only Auto balance uses the additional 16 NASA photographs. These are credited nature images selected for the absence of identifiable people and insignia. See [NASA media guidelines](https://www.nasa.gov/nasa-brand-center/images-and-media/). Credits acknowledge source material and imply no endorsement. Please recheck rights for any new sources. [MIT–Adobe FiveK](https://data.csail.mit.edu/graphics/fivek/legal/LicenseAdobeMIT.txt) and [PPR10K](https://github.com/csjliang/PPR10K#agreement) restrict commercial use. Neither was included.

## Auto balance

The [training script](balance.py) uses 396 HDR views and 80 NASA image crops in training. Each yields 24 variants, for 11,424 training examples. A fixed photographic key and soft highlight roll-off convert the linear HDR views to RGB references. NASA references use the existing colour rendering. Training randomly perturbs reference brightness and colour slightly before generating matched pairs. Development uses 88 different views or crops, and testing uses another 212. Each evaluation reference yields one clean control and seven distorted copies.

Synthetic errors change the log odds of each RGB channel. A common shift adjusts midtones, opposing red and blue shifts alter temperature, a green–magenta shift changes tint, and a slope changes contrast. The network learns the four coefficients of the inverse transformation. Training used seed 35014 and Adam for 104 epochs.

The model receives 40 features including brightness and channel percentiles, clipping rates, average colour spread and colour differences in midtone, bright and low-chroma regions. Two fully connected ReLU layers have 32 and 16 units. Four output values are bounded and small corrections suppressed. Narrow tonal ranges limit midtone changes to avoid flattening deliberately bright or dark subjects. These limits were selected on the development set. The worst colour change on clean development controls fell from 28.93 to 9.50 levels during this step.

The 7,988-byte LB01 file contains standardization statistics, big-endian float32 weights and biases and a SHA-256 digest. [Android inference](../../app/src/main/java/studio/luma/BalanceModel.kt) evaluates these weights and builds three monotonic channel curves. Their endpoints stay fixed. The strength slider blends each curve with the identity curve. The renderer applies them after any software shadow lift and before styles and creative filters. Detection of faces is unnecessary for balance. Missing or damaged weights disable that correction without blocking other edits.

### Full-strength held-out error

Mean absolute RGB difference from the clean reference, averaged per case in 8-bit levels. Lower is better. These comparisons isolate Auto balance without capture, denoising, styles or final JPEG compression.

| Input | Cases | Uncorrected | Auto balance | Improved | Unchanged | Worse |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Exposure only | 212 | 23.24 | 16.70 | 161 | 8 | 43 |
| Colour cast only | 212 | 10.76 | 8.58 | 156 | 6 | 50 |
| Contrast only | 212 | 4.54 | 5.73 | 63 | 31 | 118 |
| Combined | 848 | 25.48 | 18.90 | 722 | 13 | 113 |
| All altered | 1,484 | 20.07 | 15.23 | 1,102 | 58 | 324 |
| Clean controls | 212 | 0 | 3.50 | 0 | 43 | 169 |

The worst increase in error was 21.30 levels on an altered example and 21.71 on a clean one. The model can interpret intentional lighting as an error. Auto balance starts off. Compare with Original before saving, especially for silhouettes, coloured stage lights or a deliberate low-contrast look.

## Reproduce

Use Python 3.12 with the versions in [requirements.txt](../requirements.txt). Run these commands from the repository root in a working copy. The camera training commands write the app assets and JSON reports. The source files and parity fixtures belong outside the repository.

```sh
python3 -m pip install -r training/requirements.txt
export OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1
data=../luma35-data
python3 training/skills/prepare.py "$data" --download
python3 training/skills/meter.py "$data/views"
python3 training/skills/bracket.py "$data" --test
python3 training/skills/balance.py "$data" --test --export "$data/parity"
python3 training/skin/train.py --test --model "$data/skin.bin" --report "$data/skin.json"
cmp "$data/skin.bin" app/src/main/assets/luma_skin_v1.bin
LUMA_BALANCE_PARITY="$(realpath "$data/parity")" ./gradlew :app:testDebugUnitTest --rerun-tasks
```

Each training report records results. Different BLAS or numerical-library builds can change fitted weights. The Android 15 Robolectric parity test compared five exported Auto balance fixtures, 34,560 pixels in total, and matched Python output exactly. The meter and bracket tests check known predictions and the face model test compares the complete pixel change map on a generated fixture. The physical device checklist is in the [app README](../../README.md#physical-device-checklist).
