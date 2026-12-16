See [Luma 3.5 camera and retouch training](skills/README.md) for the exposure, HDR, colour balance and skin models.

# Luma 3.2 training and evaluation

## What changed

The new [noise model](../app/src/main/assets/luma_noise_v1.bin) estimates how strongly to smooth a photo. The Android app runs the 5,352-byte model offline. Its learned coefficients replace the fixed detail thresholds used by version 3.1. The bundled AdaptivePhotoNet and MiDaS models are unchanged. The analysis and alignment changes below are deterministic algorithms.

The model runs on Luma-processed Photo, Night and Portrait copies before tone and style rendering. Night first combines the usable frames. Manufacturer extensions, successfully fused HDR brackets, originals and Pro captures skip the denoiser. **AI noise reduction** starts enabled. Turning it off skips the detail filter. Luma remembers that choice. A missing or corrupt asset also skips filtering.

## Results

The final test used two previously unseen source images. For each image, we used two brightness levels, four simulated noise strengths and three noise processes. This produced **48 noisy cases**. Four additional clean cases used no injected noise and no JPEG re-encoding. The [per-case results](metrics.json) list every source, condition and selected filter.

| Test condition | Cases | Unfiltered | 3.1 Photo | 3.1 Night | 3.2 |
|---|---:|---:|---:|---:|---:|
| Light noise, strength 3 | 12 | 39.50 | 39.58 | 39.42 | 40.07 |
| Strength 7 | 12 | 32.35 | 32.29 | 32.65 | 34.69 |
| Strength 13 | 12 | 26.44 | 26.12 | 26.43 | 30.12 |
| Strong noise, strength 21 | 12 | 23.35 | 22.76 | 22.88 | 26.88 |
| **Mean noisy PSNR, dB** | **48** | **30.41** | **30.19** | **30.34** | **32.94** |
| Clean mean absolute error, 8-bit levels | 4 | 0 | 0.73 | 1.37 | 0 |

We calculated RGB peak signal-to-noise ratio (PSNR) per noisy case against its corresponding clean image and averaged the scores in decibels. Higher means closer to the reference. For clean inputs the error metric measures the absolute change in pixel values. Lower is better.

The new filter improved on 3.1 Photo in 44 cases and fell behind in four, all at strength 3. The worst regression was 0.92 dB. Compared with leaving the noisy input untouched, 40 improved and eight tied. The mean gain over 3.1 Photo was **2.75 dB**. The new filter preserved all four clean tests exactly.

Testing isolates the noise and detail stage. The baseline reproduces the Photo and Night detail rules from commit `c0ae52d` with a neutral tone curve. Inputs use identical noise and compression for all methods. The comparison excludes camera hardware, burst merging, styling, portrait masks and final JPEG export. PSNR does not measure aesthetic quality. The two underlying scenes limit how far these results generalize.

## Training

1. Use 144 random crops from each of eight CC0 or public-domain sources. Crop sizes are 144 or 160 pixels per side. Apply rotations, exposure and channel variations before making paired examples.
2. Simulate independent channel noise, signal-dependent luminance and colour noise, and spatially correlated grain with a row component. Vary JPEG quality from 91 to 99 and use either full chroma or 4:2:0 subsampling. Include clean controls. The references are existing photographs and can contain residual noise of their own.
3. Measure 49 native-resolution tiles of 24 × 24 pixels. Compute three quantiles of four statistics covering luminance residuals, gradients, diagonal differences and chroma residuals. Fit a 12-input, 20-hidden-unit ReLU network with one scalar output and 281 trainable parameters. The target is the mean absolute high-frequency luminance error measured after degradation. Training used 1,152 crops with seed 3207 and converged after 1,256 L-BFGS iterations.
4. Learn a 16 × 16 × 16 table of smoothing weights from **2,359,296 sampled pixel pairs** by least squares. For each measured noise level, detail and gradient bin, estimate the fraction of the distance from the noisy pixel toward its four-neighbour mean that best reconstructs the target RGB value. Smooth the statistics across adjacent bins, limit weights in high-contrast regions and quantize to bytes.
5. At inference time, evaluate the network once per image. Limit its prediction in quiet or highly textured scenes. Bypass the lowest two noise bins. For other cases, use a bounded table lookup per pixel and preserve hard colour edges. The same coefficient applies to all channels.

### Source separation

We separated images before cropping. The training set contains no user photos. The extended evaluation used a development scene and a four-scene validation set. The initial denoiser smoothed fine grass texture, so the final algorithm limits smoothing in coherent textures and uses measured training errors to fit the filter bank. The four validation images informed this decision. The two final test photos were kept separate until the last evaluation.

| Split | Source files | Provenance |
|---|---|---|
| Train | camera, coffee, chelsea | CC0 by Lav Varshney, Rachel Michetti and Stefan van der Walt respectively |
| Train | brick, gravel | CC0 Textures, distributed by scikit-image |
| Train | text, clock_motion, hubble_deep_field | Public-domain Wikipedia corner sample, Stefan van der Walt and NASA |
| Development | rocket | SpaceX, public domain |
| Validation | astronaut, grass | NASA public-domain astronaut portrait and linolafett CC0 grass texture |
| Validation | china, flower | Scikit-learn samples under [CC BY 2.0](https://creativecommons.org/licenses/by/2.0/), [danielbuechele](https://www.flickr.com/photos/danielbuechele/6061409035/) and [vultilion](https://www.flickr.com/photos/vultilion/6056698931/) |
| Final test | coins, grace_hopper | Brooklyn Museum collection, no known restrictions, and U.S. Navy public-domain portrait supplied by Matplotlib |

See the [scikit-image source notes](https://github.com/scikit-image/scikit-image/blob/v0.25.2/skimage/data/_fetchers.py), [scikit-learn photo credits](https://github.com/scikit-learn/scikit-learn/blob/1.8.0/sklearn/datasets/images/README.txt) and [Matplotlib sample](https://github.com/matplotlib/matplotlib/blob/v3.10.8/lib/matplotlib/mpl-data/sample_data/grace_hopper.jpg). Only the trained weights are included in the app. The metrics file records source hashes.

## Reproduce

Use Python 3.12 on Linux. Run these commands in the repository root. The script reads the reference images directly from the wheel and installed package data. Use the explicit output paths to leave the shipped asset untouched.

```sh
python3 -m venv /tmp/luma-training
. /tmp/luma-training/bin/activate
python -m pip install -r training/requirements.txt
mkdir -p /tmp/luma-eval
python -m pip download --no-deps --only-binary=:all: -d /tmp/luma-eval scikit-image==0.25.2
OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1 python training/train.py \
    --data /tmp/luma-eval/scikit_image-0.25.2-*.whl --test \
    --model /tmp/luma-eval/model.bin --report /tmp/luma-eval/metrics.json \
    --export /tmp/luma-eval/parity
cmp /tmp/luma-eval/model.bin app/src/main/assets/luma_noise_v1.bin
LUMA_PARITY_DIR=/tmp/luma-eval/parity ./gradlew :app:testDebugUnitTest --rerun-tasks
```

The shipped model has SHA-256 `a48d5feb70b0a199f52564cf4b56f94e65a28e709daa199483271412ff581ca2`. Repeated runs in the build environment were byte-identical. Different BLAS, CPU or JPEG implementations can change the fitted parameters. The optional Android parity test compares the shipped weights with a full-brightness signal-dependent test image at strength 13 from each development, validation and final test source. The Kotlin implementation matched all 1,767,680 reference pixels in these seven fixtures under Robolectric on Android 15.

## HDR and Night

Auto HDR measures local brightness blocks inside the shared field of view. It accounts for exposure flicker, checks nearby changes for subject motion and recognizes backlighting before highlights fully clip. The burst aligner checks for similar scores at competing offsets and refines candidate shifts on a denser pixel grid. It can skip a frame when confidence is low.

The seeded `RegistrationBenchmarkTest` compares 36 synthetic pairs per class. Counts below are exact matches, incorrect matches and skipped pairs, in that order. Independent noise and unrelated pairs have no valid match.

| Pair type | 3.1 exact / wrong / skipped | 3.2 exact / wrong / skipped |
|---|---:|---:|
| Repeating stripes | 15 / 21 / 0 | 8 / 0 / 28 |
| Shifted noisy texture | 23 / 13 / 0 | 36 / 0 / 0 |
| Independent noise | 0 / 36 / 0 | 0 / 0 / 36 |
| Unrelated scenes | 0 / 36 / 0 | 0 / 0 / 36 |

The stricter check gave up seven previously correct stripe matches. Stacking fewer frames may leave more noise. The alignment algorithm estimates integer shifts only. Rotation, moving subjects and parallax remain difficult.

## Device validation still needed

A physical Android phone is needed to evaluate real sensor noise, skin texture, lettering, motion, heat and shutter-to-save latency. Use identical framing and exposure with the filter on and off. Compare originals and processed copies at full size, then repeat on different sensor and manufacturer combinations. These results provide no comparison with an iPhone.
