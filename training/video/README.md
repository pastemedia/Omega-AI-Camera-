# Luma 3.6 video training and validation

CINE uses two stages. A learned model estimates unwanted variation in exposure, warmth, green–magenta tint and contrast over time. A hand-tuned SDR shader then applies a film curve with a soft toe and shoulder, split toning reduced on warm hues, and lower highlight saturation. **STD** bypasses both. The phone performs inference only.

The learning objective is to recover the colours of a stable reference as simulated camera settings drift. No commercial films, studio grading pairs, user recordings or private albums were used. These measurements cannot establish cinema production quality, colourist preference or physical camera performance.

## Sources and split

| Source | Training | Development | Test |
| --- | ---: | ---: | ---: |
| [Wikimedia Commons clips](clips.json) | 5 | 1 | 3 |
| Non-overlapping six-second video windows | 17 | 1 | 14 |
| [Poly Haven CC0 panoramas](../skills/sources.json) | 33 | 6 | 15 |
| Six-second perspective sequences | 264 | 48 | 120 |

The video manifest lists direct downloads, source pages, authors, public-domain declarations or CC0 licenses, splits and SHA-256 hashes. The panorama loader uses only the HDR subset of the previous training set and retains its groups. All windows and derived variants of a source stay together. Repeat video contributors also stay together. No footage is packaged in the APK. Check source terms for any proposed reuse of the raw materials.

The held-out videos are JaredMcKenzie's Forster beach, Andrew Krizhanovsky's aerial winter view of Kolpino and Vicky Ponce's January sunset. These three scenes give limited coverage of moving subjects, indoor lighting, faces, device pipelines and low light. Sample counts include correlated frames.

## Method

[Preparation](sequences.py) verifies the originals and decodes up to 36 seconds per video at 24 fps. It samples 32 × 18 RGB values at bilinearly interpolated texel centres to approximate the renderer. It also projects eight camera paths per HDR panorama with a fixed starting key, including stationary shots, pans and zooms.

[Training](train.py) adds controlled time-varying exposure and colour errors and noise. Training samples include clean controls, isolated brightness or white-balance changes, combined changes and faster oscillations. Each real video window receives four runs of augmentation to increase representation. There were **1,992 training sequences and 69,720 labelled steps**. The target averages the inverse perturbation over the next five frames to account for the response time of the renderer. Only the training labels use future samples.

The 48 → 32 → 16 → 4 ReLU network was fitted with Adam for 57 epochs using seed 36001. The 9,076-byte [LV01 model](../../app/src/main/assets/luma_cinema_v1.bin) contains standardization statistics, big-endian float32 parameters and a SHA-256 checksum. The model supplies four numbers for a whole frame. It does not synthesize detail or recover clipped pixels.

[Android inference](../../app/src/main/java/studio/luma/CinemaGrade.kt) compares channel means, tonal weights and quantiles to an exponentially weighted history, with a 1.3-second time constant. It also considers current brightness, pixel movement and two recent changes in colour and tonal range. Evaluating opposite signed changes and taking half the difference removes static bias. Dead bands and caps limit the response. Scene cuts and stale samples reset the model. Focus taps, exposure and zoom gestures fade the correction and establish a new baseline over four samples.

The [CameraX effect](../../app/src/main/java/studio/luma/CinemaEffect.kt) reads an ungraded 32 × 18 thumbnail roughly six times per second. The renderer blends between predictions over 100 ms using camera timestamps and applies the same shader to preview and recording. The full frame stays on the GPU. Camera frames never pass through the still-photo edit pipeline.

## Held-out measurements

The reference is the clean sequence with the fixed film look. Both test branches receive the same simulated error and use that same look. **Fixed** means the temporal correction is disabled in the experiment. It differs from the app's STD option, which also skips the film look. Measurements use floating-point 8-bit RGB code values at 32 × 18 before video encoding. Lower is better.

| Live-action test | Six-second cases | Fixed RGB MAE | CINE RGB MAE | Improved |
| --- | ---: | ---: | ---: | ---: |
| Exposure | 14 | 8.83 | 3.62 | 13 |
| White balance | 14 | 3.73 | 2.18 | 13 |
| Combined | 14 | 9.38 | 4.09 | 14 |
| Three conditions together | 42 | 7.31 | 3.29 | 40 |
| Faster oscillations, separate stress test | 14 | 8.91 | 5.06 | 14 |
| Clean controls | 14 | 0.00 | 1.44 | 0 |

On the 42 primary altered windows, mean absolute RGB error fell **55.0%**. Mean error in the change in frame-average RGB over half a second fell from 7.05 to 2.83 levels. At a one-frame interval that metric fell from 0.632 to 0.585 levels overall, but rose from 0.337 to 0.385 on white-balance-only cases. An individual frame can therefore look less steady even when longer-term drift is reduced. In the separate simulated panorama test, error fell from 8.66 to 3.05 on 360 altered windows. Clean panorama error increased from zero to 0.78.

The model can confuse a pan, unusual colour or deliberate light changes with exposure drift. Stabilization, microphone quality, hardware cadence, thermal limits, actual encoded colour and camera-specific behaviour require [device evaluation](../../README.md#physical-device-checklist). Camera video stabilization is a separate hardware request. The neural correction cannot fix camera shake, rolling shutter, motion blur or mains-frequency banding.

[Full metrics](metrics.json) include development and test results. Each static and temporal array contains mean pixel RGB absolute error, error in the change of average RGB over 12 frames, then over one frame. The Android 15 Robolectric replay checked all 40,320 model control values from 10,080 held-out video frames against Python at 0.00001 tolerance. A separate headless Mesa test of the actual OpenGL shader and an external texture checked 29,376 colour components at 17 settings. The maximum deviation from the CPU calculation was one 8-bit level. These checks exclude the physical camera and encoder.

## Reproduce

Use Python 3.12 with [the pinned packages](../requirements.txt) and FFmpeg with ffprobe (tested with 7.1.5). Run from the repository root. Save source data and generated fixtures outside the Git tree.

```sh
python3 -m pip install -r training/requirements.txt
export OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1
data=../luma36-data
python3 training/video/sequences.py "$data" --download
python3 training/video/train.py "$data" --verify --test --parity "$data/parity.bin"
LUMA_CINEMA_PARITY="$(realpath "$data/parity.bin")" ./gradlew :app:testDebugUnitTest --rerun-tasks
```

For a fresh development fit, run `python3 training/video/train.py "$data"`. This writes weights and development scores under the data directory. To retrain and replace the app asset and full report, run `python3 training/video/train.py "$data" --test`. Recheck parity fixtures and fixed regression expectations after retraining. Decoder, numerical library and processor differences can affect exact reproducibility.
