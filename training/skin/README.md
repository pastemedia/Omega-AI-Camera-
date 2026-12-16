# Luma 3.5 face retouch training

The [4,132-byte model](../../app/src/main/assets/luma_skin_v1.bin) adjusts how gently Luma smooths fine luminance variations inside its existing face mask. It runs on the device when the user chooses face retouch. A missing or damaged model or an incomplete texture sample falls back to the fixed coefficient from 3.4.

**All examples were generated mathematically.** No personal photographs, real portrait datasets, retoucher edits, or camera captures were used. The model learns local luminance restoration. No ranking of beauty, skin colour, or facial geometry is involved.

## Method

1. Simulate pores at different scales, gradual light gradients, chromatic variation, permanent marks, wrinkles, hard shadows, saturated edges and simplified eyes, brows, nose and lips. Add noise, correlated grain, chroma noise and transient positive and negative speckles to form input and reference pairs. Keep clean controls. The reference retains pores, wrinkles and permanent marks.
2. Fit on 540 pairs from nine profiles, six RGB anchors and ten variations each, with seed 35017. Vary the filter radius from 2 to 8 pixels. Retain 1,823,961 pixel pairs passing geometry, contrast, clipping and chroma gates. The 128 development pairs use four other profile and colour combinations and seed 35139. Development informed the choice of per-face texture context, extra mixed-noise training profiles and a lower bound on smoothing.
3. Estimate the ratio of fine structure to directional contrast from three 13 × 13 cheek and forehead patches. Combine this face-level measurement with three local features from the existing eight neighbours. These measure the centre deviation from the neighbourhood mean, luminance range and directional gradient. Each feature selects one of eight bins.
4. Fit each cell by least squares to the luminance correction. For residual x = neighbour mean minus centre and target y = reference minus centre, pool sums of x·y and x² across neighbouring bins with a Gaussian of width 0.58. Add 64 units of prior weight toward the 3.4 coefficient of 0.45. Clamp the result to [0.225, 0.5] and quantize to steps of 1/256. The binary begins with LSK1, followed by 4,096 unsigned bytes in C order and a SHA-256 checksum of the preceding bytes.
5. The Android pixel path uses one lookup and the existing strength, feathering, colour and detail multipliers. The maximum change per channel is five 8-bit levels. RGB channels receive the same delta. The model cannot move pixels, change chroma, override landmark exclusions or force retouch when disabled.

## Held-out evaluation

The [metrics](metrics.json) cover 240 synthetic pairs, with six unseen profile configurations, five other RGB anchors and eight eye distances per combination, using seed 35579. All three treatments receive identical inputs. Use the root mean of case-level mean squared luminance errors in the geometric cheek and forehead regions, including any pixels vetoed by colour and contrast guards. Each case contributes equally. Lower values mean closer to the generated reference. The baseline reproduces the 3.4 pixel math from commit `df6048f`, including clipping and rounding. The parity fixture in [SkinModelTest](../../app/src/test/java/studio/luma/SkinModelTest.kt) compares the full pixel change map from each Kotlin path with its Python counterpart.

| Full-strength RMSE, 8-bit levels | Cases | Unchanged | 3.4 | Learned |
|---|---:|---:|---:|---:|
| Clean controls | 40 | 0.000 | 1.126 | 1.072 |
| Subtle | 40 | 1.819 | 1.586 | 1.585 |
| Grain | 40 | 4.185 | 3.265 | 3.198 |
| Correlated | 40 | 3.899 | 3.286 | 3.285 |
| Speckles | 40 | 2.029 | 1.769 | 1.742 |
| Low light | 40 | 6.366 | 5.212 | 5.119 |
| **All** | **240** | **3.667** | **3.042** | **2.998** |

The improvement over 3.4 is modest. At full strength the learned result was closer in 197 cases and farther in 43. The largest regression was 0.082 levels. The mean signed change was +0.00041 levels. Clean controls still change, with mean absolute change of 0.636 levels compared with 0.717 for 3.4. At half strength, overall RMSE went from 3.314 to 3.283 and the subtle-noise subset regressed from 1.657 to 1.671.

The same simulation family and horizontal landmark layout are shared across splits. This test isolates the local filter, assumes supplied landmarks and does not evaluate detector performance, capture, JPEG export, colour grading, visual preferences or real skin. Results on synthetic RGB anchors cannot establish demographic performance or human preferences. Evaluate real portraits with consent on target devices before drawing those conclusions.

## Reproduce

Use Python 3.12 with NumPy 2.3.5 and SciPy 1.17.0. Run from the repository root. The script writes files only at explicit output paths. Omit `--test` for the development split.

```sh
python3 training/skin/train.py --test --model /tmp/luma_skin_v1.bin --report /tmp/luma_skin_metrics.json
cmp /tmp/luma_skin_v1.bin app/src/main/assets/luma_skin_v1.bin
cmp /tmp/luma_skin_metrics.json training/skin/metrics.json
./gradlew :app:testDebugUnitTest --tests studio.luma.SkinModelTest
```

The shipped file has SHA-256 `96a5421205201b622f6bc9325ad61bc92fad24f52db978a12e60fa8fbd120b5f`.
