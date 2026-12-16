# Luma 3.1 camera audit

Reviewed against Luma 3.0, commit `debda90`. The design goal was quicker, more predictable one-handed photography on Android, with familiar iPhone camera gestures. The review covers source, automated tests and simulated screens.

## Capture experience

| Finding in 3.0 | Change in 3.1 | How to verify |
| --- | --- | --- |
| Additional controls could move the shutter. Mode names competed for space on narrow screens. | Fixed the shutter and gallery row. Moved mode adjustment controls into the viewfinder. The selected mode stays centered and the strip accepts swipes. | Switch between Photo, Portrait and Pro and expand adjustments. Compare shutter bounds. |
| Exposure, zoom and mode changes were separate actions. | Use a single gesture recognizer to distinguish tap, vertical exposure, horizontal swipe and two-finger zoom. Show a focus square, sun and current zoom. | Lift one finger after a pinch and check for an accidental mode or exposure change. |
| No hands-free delay and limited physical shutter options. | Added 3 s and 10 s timers and volume-button capture. Cancel on pause. Disable shooting behind sheets. | Test a countdown, a cancellation, a held key and returning from another app. |
| A small preview made it hard to compare fine details. | Pinch, double-tap and pan the latest image. Switching versions preserves the crop. The viewer loads scaled previews and shares the full saved file. | Inspect hair, faces and high-contrast edges in the original and processed versions. |
| Some setup choices reset each time. | Grouped composition and capture switches. Remember preferences and only expose supported options. | Restart, switch lens and check guides, processing choices and RAW availability. |

## Performance and image integrity

- The former periodic preview path copied a full viewfinder bitmap. The new CameraX analyzer requests a 640 × 480 stream and samples only requested frames on a worker. Scene statistics use 72 × 96 pixels. Face detection can use a 360 × 480 luminance image with neutral chroma. The 600 ms sampling interval is unchanged.
- Cameras that cannot bind a third stream use a small texture snapshot. The styles sheet takes a single preview snapshot when opened. Sampling pauses during review, settings and style selection. Stable face positions no longer repeatedly request focus. Pinch zoom submits at most one request per animation frame during the gesture.
- HDR and Night blend in strips. For a 4,000 × 3,000 frame, each strip holds 16 rows. A full overlap needs 188 pairs of bitmap reads per extra frame instead of 3,000. Unchanged strips skip the write. This is a calculation of calls in the blend loop. Actual elapsed time depends on the device.
- The original JPEG is saved first. Edited JPEGs discard obsolete HDR gain maps on Android 14 or newer. Portrait processing keeps subject segmentation if depth inference runs out of memory. Blurred regions use the background for local contrast to avoid revealing sharp texture.
- No new network or storage permission is needed. Photos are saved through MediaStore. Sharing requires the user to choose a destination.

## Verification

The debug build for Android 10 and newer passed all 52 tests with no skips. Tests cover gesture separation, centered mode selection, zoom, shutter placement, focus suppression, timer cancellation, settings persistence, sharing controls, crop bounds, portrait texture, HDR alignment and Night frame rejection. Robolectric exercised Android 15 screens at 320 × 568, 360 × 740 and 393 × 852 dp. The camera interaction tests use simulated capabilities and a substitute viewfinder. The optional preview uses a [sample landscape](https://images.unsplash.com/photo-1470770841072-f978cf4d019e?w=1200&q=88) outside the app.

Android lint reported zero errors and two orientation warnings. The UI keeps its portrait arrangement while capture rotation follows the phone. Large displays and multi-window layouts can show black margins.

The APK uses the same package name and debug signing certificate as the Luma 3.0 evaluation build. It requests camera access and has no internet permission. The bundled models and native libraries make the universal APK about 132 MiB.

## Remaining device checks

The simulated tests cannot measure shutter delay, preview frame rate, heat, battery use or final image quality. Test on a real phone before distribution. Prioritize front-camera face alignment, manufacturer extensions, RAW + JPEG, restoration of exposure after HDR, volume handling with other audio playing and backgrounding during capture. Compare against the built-in camera and an iPhone under the same lighting, framing and movement. See the [device checklist](README.md#physical-device-checklist).
