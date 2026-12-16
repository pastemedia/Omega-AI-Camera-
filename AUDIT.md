# Luma 3.10 orientation audit

The app follows Android’s screen rotation setting. It supports portrait and both landscape directions. The change removes the portrait restriction in 3.9. The following checks cover the Android 10+ debug build.

## What changes when you turn the phone

- The activity handles orientation changes in place. The same preview stays attached while the layout moves the shutter and mode selector to the right in landscape. Photo keeps a 4:3 frame and video a 16:9 frame, with the axes swapped in portrait.
- The preview and analysis streams follow display rotation, including a half turn without a change in screen dimensions. Each burst and recording keeps its own starting orientation. Stale face and motion samples are discarded. A locked focus point is mapped from normalized coordinates into the new frame.
- The face detector receives a 360 × 480 or 480 × 360 image. The scene models retain their 72 × 96 input grid. The fallback thumbnail path applies the preview texture transform.
- In landscape the editor puts the preview beside its controls. Photo review keeps the same zoom and clamps the centre to the newly visible area.

## Verification

All 220 automated tests in 41 suites passed with no skips. Android lint reported no issues. The APK signature matches the 3.9 evaluation build. All 16 app assets match the source. The 25 offline decision examples passed the viewer checks.

Robolectric tests cover 852 × 393 and 568 × 320 dp landscape layouts, portrait regression cases, resizing a running view, focus lock, zoom, exposure and a timer across turns. The CameraX tests check target rotations on preview, analysis, still capture and a pending recorder. The [sample landscape](https://images.unsplash.com/photo-1470770841072-f978cf4d019e?w=1200&q=88) in the UI renders stands in for camera input.

No physical camera or live encoder was available. Verify front and rear camera framing, face alignment, recording continuity and saved photo and video orientation on hardware. See the [device checklist](README.md#physical-device-checklist).

---

# Luma 3.9 camera audit

Reviewed the Android camera against version 3.8, commit `c52dbe2`. This update changes camera control, saving and interface behavior. It keeps the existing on-device models and processing defaults.

## Findings and changes

| Area | Finding | Change in 3.9 |
| --- | --- | --- |
| Focus and zoom | A temporary focus point could survive a change in framing. Zoom and exposure readouts could outlast the camera session. | Zoom, manual focus and leaving the app release temporary metering. Luma reads the controls back on resume and reopen. Late replies from older slider requests cannot undo newer choices. |
| Shake and exposure | A gyro event could leave older steady samples eligible for automatic HDR or Night. Delayed metering callbacks could make an old exposure look recent. | Movement clears the steady history and framing tips. Luma checks the sensor timestamp where the camera shares Android’s elapsed-time clock. On other cameras it uses callback arrival time. |
| HDR priority | Storing HDR On and then disabling enhanced copies or moving to an incompatible lens could suppress motion protection on single exposures. | The motion rule checks whether a bracket will actually run. Flash, manual exposure and device processing retain their priority. |
| Camera access | A stream configuration failure could leave only a retry of the same setup. | Switch modes or lenses after a stream failure. The shutter stays disabled until a camera binds. A camera provider failure still requires a retry. |
| Viewfinder and settings | Returning to zero exposure required a precise drag. Instructions and common controls competed for space. | Tap the EV reading to reset it without releasing focus. Mode controls come first. Short descriptions sit next to the switches. Camera tips expands on demand. |
| CINE recording | A delayed start could show a red timer too early. Repeated frame callbacks could submit the same frame twice. | The timer distinguishes startup, recording and saving. Each input accepts increasing timestamps. A retired input cannot resume after its replacement delivers frames. Finalized recording handles close even after interruption. |
| Photo storage | Empty files or interrupted copies could reach the gallery. One member of a RAW pair could finish late. | Copy each file from private storage while the gallery entry is pending. Reject empty sources and short reads. Close the output before publication and remove failed entries. Save a successful JPEG or DNG independently, including late arrivals. |

## Verification

- The debug APK built for Android 10 and newer. All **207 tests in 41 suites passed** with no skips. Coverage includes mock-camera interactions, simulated movement, camera setting persistence, paired-file failures, recording state, and processing model checks.
- The offline decision viewer passed checks for 25 scenarios and 30 nodes at five simulated widths. The preview images use a [sample landscape](https://images.unsplash.com/photo-1470770841072-f978cf4d019e?w=1200&q=88) in place of camera input. The image stays outside the APK.
- Android lint reported zero errors. Two warnings remain for the portrait-locked activity. Tablets, foldables and multi-window displays may show margins. Capture rotation follows the phone.
- The APK passed signing and ZIP alignment checks. The package and signing certificate match the 3.8 evaluation build. All 16 bundled app assets matched the source. All 16 packaged 64-bit native libraries had ELF load segment alignment of at least 16 KiB. Runtime compatibility on a 16 KiB phone remains untested.
- The package requests camera and optional microphone access. It has no internet permission. This is an evaluation build signed with the debug key.

## Remaining device checks

No physical Android camera was available. The automated results cover camera requests and simulated responses. They cannot establish optical sharpness, sensor exposure, real recording cadence or stabilization quality.

1. Lock focus on a stationary subject, slide to change EV, then tap the EV value. Confirm the focus distance is steady. Zoom and confirm the lock releases. Repeat in CINE.
2. Photograph an approaching subject with focus unlocked. Compare motion protection on and off in bright light and indoors. Check the original JPEG’s exposure time, ISO, fine detail and grain. Shake briefly in a dark scene and check that automatic stacking waits for a steady preview.
3. Switch apps during zoom and after adjusting exposure. Check the readouts against framing and brightness on return. Try lens and mode recovery on phones with limited stream support.
4. Record CINE and STD while walking and panning. Check startup, saving, frame cadence, audio sync, stabilization crop and interrupted recording. Test playback before and after switching lenses.
5. Verify JPEG and DNG files in the gallery on a RAW-capable phone. Private staging needs temporary free space. Test interrupted writes in a controlled low-storage environment.

---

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
