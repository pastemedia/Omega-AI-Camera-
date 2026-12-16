# Learning HDR bracket spacing

The small network in `luma_bracket_v1.bin` estimates how far to move the exposure below and above a metered frame. It chooses each offset independently from 0.67, 1, 1.33, 1.67 and 2 EV. Camera availability, motion, the decision to use a burst, available compensation steps and hardware bounds stay under app control.

## Reproduce

From the repository root, install the versions in `training/requirements.txt`. Use a local folder outside the source tree for the large files. These commands use a folder called `../luma-data`.

```sh
python training/skills/prepare.py ../luma-data --download
python training/skills/bracket.py ../luma-data
python training/skills/bracket.py ../luma-data --test
```

The second command runs model selection and prints development metrics without loading test files or writing a model. The final command repeats training, evaluates the selected model on the held-out split, then exports the asset and [metrics](bracket_metrics.json). Use the test split only after freezing the design. The [manifest](sources.json) records source URLs, authors, hashes and group assignments. Only [Poly Haven CC0](https://polyhaven.com/license) HDR panoramas from this manifest are used for this skill.

## Experiment

Each panorama supplies 12 views of 72 × 96 linear RGB pixels. Each view has nine simulated metering offsets from −1.6 to +1.6 EV in 0.4 EV steps. We set the winsorized geometric mean of scene luminance to 18% at zero offset, capping the log values at the 5th and 95th percentiles. This gives 3,564 examples from 33 training panoramas, 648 from six development panoramas and 1,620 from 15 held-out panoramas. Views and exposures from the same panorama stay together. Repeated views of a scene are correlated.

**Preview input.** Clip RGB to the simulated sensor range, draw gamma between 1.95 and 2.4, convert to grayscale and add Gaussian noise with a standard deviation of 1.25 code values. Take the square roots of 20 normalized histogram bin counts. The same features work on the device’s grayscale preview. If the preview contains fewer than 256 samples, the 5th to 95th percentile span is below 32 levels, or less than 2% of the frame lies between 16 and 247, prediction returns null. The benchmark uses the original ±1.33 EV bracket for these cases.

**Training signal.** For each candidate exposure the simulation looks at the original linear RGB data. A pixel is classed as usable if linear Rec. 709 luminance reaches 1/64 and no channel exceeds 0.96. These thresholds approximate a noise floor and a highlight margin. Coverage is the fraction usable in at least one of three frames. Pair overlap is the fraction usable in both the base and one additional exposure.

The utility score in points is 100 times the following fraction.

```text
coverage
− 0.08 × sum of base-usable fractions lost in each extra frame
− 0.40 × sum of max(0, 0.40 − pair overlap) for the two extra frames
− 0.004 × (2^brighter_EV − 1)
```

The second penalty discourages exposures that leave little common signal for registration. The final term estimates the cost of a longer exposure at constant sensitivity. These tradeoffs are design choices. Newly covered pixels from the dark and bright frames are disjoint under this model, so each side can be optimized separately.

**Network.** A 20-input MLP with 24 ReLU units and eight linear outputs predicts the utility difference relative to 0.67 EV for the other four choices per side. Training scales these differences by 20. Adam fits squared error on training examples. The model with the highest mean development utility among three regularization strengths wins. Export uses big-endian float32 weights, a four-byte LBR1 header and SHA-256 integrity check. The 2,852-byte model runs offline. `BracketModelTest` checks Python parity, weak-input fallbacks and malformed weights.

## Held-out results

The static high-contrast subset contains 236 exposures which satisfy the same bright and shadow area thresholds as the preview. It excludes time history and device eligibility checks. Each row averages the indicated simulated exposures. Shared signal is mean pair overlap. Time is the hypothetical bright-frame exposure divided by base exposure at fixed ISO.

| Subset | Offsets | Coverage | Shared signal | Time | Utility |
| --- | --- | ---: | ---: | ---: | ---: |
| High contrast | Fixed ±1.33 EV | 91.73% | 59.93% | 2.51× | 87.49 |
| High contrast | Best constant on train, −2 and +0.67 EV | 92.57% | 60.10% | 1.59× | 88.91 |
| High contrast | Learned | **93.37%** | **60.91%** | 2.10× | **89.88** |
| All | Fixed ±1.33 EV | 96.20% | 69.47% | 2.51× | 91.47 |
| All | Best constant on train, −2 and +0.67 EV | 96.56% | 72.00% | 1.59× | 93.66 |
| All | Learned | **97.06%** | **75.63%** | 1.94× | **94.66** |

On high-contrast examples the model used all five magnitudes on each side, selecting −2 EV on 173 of 236 and +0.67 EV on 141 of 236. It improved simulated coverage by 1.64 percentage points against the original bracket and 0.79 points against the best training-set constant. The latter captures the bright frame in less simulated time. The metrics file includes the upper bound from choosing offsets with access to the linear scene.

**Limits.** The simulation uses static radiance images. It cannot establish actual shutter speed, ISO, image quality, motion handling or registration success on a phone. Manufacturer tone curves, preview clipping, exposure quantization and highlight recovery vary. Compare paired bursts on physical devices under controlled lighting before drawing conclusions about photographic quality.
