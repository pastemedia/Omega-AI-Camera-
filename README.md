# Luma AI Camera 3.10

| Credit | Details |
| --- | --- |
| Author | SB Luwang |
| Company | Omega Offset Printers |
| Website | [omegaoffsetprinters.in](https://omegaoffsetprinters.in) |

Luma is a photo and video camera for Android 10 or newer. Open **About Luma** on the permission screen or in **Camera settings** to see the credits. Tapping the website opens your browser. Luma saves photos and videos on your device. Sound recording is optional. Luma requires no account, has no internet permission and adds no watermark.

## Install

Open `Luma-3.10-debug.apk` on the phone and select **Install** or **Update**. If Android asks, allow installs from that file manager temporarily and disable the permission afterwards. This is a debug build for evaluation. Developers can also use `adb install -r Luma-3.10-debug.apk`. The package name is `studio.luma.camera`. Locally rebuilt APKs may use a different signing key.

## Portrait and landscape

Turn on Android **Auto-rotate**, then turn the phone either way. Photo, Night, Portrait, Pro and Video all support landscape. The Portrait camera mode controls background blur and works in either orientation.

- **Upright**, the shutter and mode strip sit below the viewfinder. **Sideways**, tap the mode list beside the right-hand shutter. The camera switch is above the shutter and the last capture is below it. Swipe horizontally on the image in either layout. Photo controls move to the left, and video controls stay across the top.
- **While shooting**, the preview and analysis rotate in place. A held focus point follows the frame. You can rotate during a countdown. A photo burst uses the orientation at shutter release. Each video uses the orientation at the start of the take. Start a new clip to change the saved orientation.
- **In review**, turn the phone to inspect a wide shot. The viewer retains zoom and keeps the subject centred within the available pan range. In the landscape editor the image stays beside the controls.
- **With system rotation locked**, the interface follows Android’s lock. Luma can still use the phone’s orientation sensor for a new photo or video.

See the [orientation audit](AUDIT.md) for automated coverage and hardware checks.

## Focus and motion

- **For a fixed distance**, press and hold the subject until the yellow **AF LOCK** appears. The lock stays through photo captures and video recording. You can recompose or slide vertically to change exposure. Tap the viewfinder or badge to unlock. Tap while **Focusing…** to cancel. Zooming, switching cameras or modes, rebinding the camera, selecting manual focus or leaving the app releases the lock.
- **For an approaching or receding subject**, leave focus unlocked so continuous autofocus can adjust on supported lenses. Luma releases its automatic face focus during movement. A short tap can temporarily prioritize a point. Pressing and holding fixes the focus distance and cannot track changes in subject distance.
- **For handheld photos**, Motion protection starts on in standard Photo and Portrait. It checks the preview for subject movement and uses the gyroscope when available. On supported lenses Luma requests optical stabilization and a faster shutter. Faster exposures can add grain. Turn off **Motion protection** in settings for a comparison. With **Device HDR** or **Use device portrait** on, the phone controls exposure. Turn off the device mode to use Luma’s motion controls.
- **For handheld video**, CINE and STD request stabilization when available. The camera may crop the edges. Try STD in good light for a 30 fps request. For both modes the actual shutter speed depends on the phone and lighting.

AF LOCK reflects a successful CameraX focus result. Fixed-focus cameras, extensions and scenes with little contrast can restrict focusing. Stabilization reduces camera movement within the lens or sensor’s limits. Fast motion and dim light can still cause blur. See [the capture rules](DECISIONS.md#focus-and-shake-protection) for limits and fallbacks.

## Automatic Soft light

**Soft light** starts on. One setting controls enhanced photos and CINE video. The model estimates brightness and grain on the phone. Luma lifts midtones, softens contrast and smooths similar neighbouring pixels. Large colour differences reduce the smoothing across edges. You can switch it off in camera settings for deliberately dark shots, bright scenes that look washed out or a closer match to the original.

- **Photo, Night and Portrait** keep the camera JPEG. Leave **Save enhanced copy** on in Photo or **Apply Soft light and edits** on in Night and Portrait. The adjustment works on copies made from a single exposure, a merged burst or the phone’s own HDR, Night or Portrait processing. In **Camera looks**, tap **Original** to compare a frozen preview. The saved result uses a fresh estimate at working resolution. Check **Why this shot** for what ran. Choose Natural for a clean look. Film deliberately adds grain.
- **CINE** applies the look to both the preview and the saved clip. Change the setting before recording. Luma adjusts brightness and grain reduction gradually without blending moving subjects across frames. **STD** bypasses the effect.
- **Pro, RAW and review edits** keep their existing processing. Editing a previously enhanced JPEG does not apply Soft light again.

The [Soft light training report](training/soft/README.md) describes the 19,728 training examples, controlled tests with simulated noise, bright-scene limitations and reproduction steps.

## Record video

1. Tap **Video** beside **Photo**. **CINE** starts on when supported. It adds a soft film curve, slightly cooler shadows, warm highlights and learned smoothing of exposure and colour changes. The preview and saved clip use the same effect. Tap **CINE** to switch to **STD** for the phone’s usual SDR processing.
2. Sound starts off. Tap the microphone before recording to opt in and grant microphone access. A crossed-out microphone means silent video.
3. Tap the red button or press a volume key to start and stop. Wait for the red time counter. **Starting…** means the recorder is preparing. **Saving…** means the clip is being finalized. During the take you can tap to focus, slide vertically for exposure or pinch to zoom. The model lets the camera settle after deliberate adjustments. Choose the lens, grade and audio before starting. Back or leaving the camera stops recording.
4. Tap the play thumbnail to open your latest clip in an installed video player. Each take saves **one MP4** under **Movies/Luma**. The CINE look is baked into the recording. Choose STD if you want an ungraded source for editing later.

Luma prefers 1080p and negotiates an available resolution. CINE requests fixed 24 fps and STD requests fixed 30 fps where advertised. Both try stabilization, shared with the preview where supported. The badges show camera requests. The camera can vary cadence and stabilization. A compatibility retry removes both requests. Unsupported processing falls back to STD with a message. If processing fails during a take, check the interrupted clip before recording again. These modes produce SDR video. There is no log, RAW or HDR video output.

The [video training report](training/video/README.md) covers the licensed source clips, synthetic camera errors, measured gains and limitations. The creative look is hand-tuned. A small on-device neural network estimates changes in brightness, colour and contrast over time. It can also react to intentional lighting changes. No footage leaves the phone for training.

## Photo models from version 3.5

Four small models add exposure advice, variable Auto HDR exposures, Auto balance and texture-aware face retouch. All run offline. Read the [training report](training/skills/README.md) for sources, measured gains, regressions, simulation limits and reproduction instructions.

- **Exposure advice** appears in Photo with the framing coach enabled on supported cameras. If two steady previews agree, Luma can suggest sliding up to lift shadows or down to protect bright areas. Your exposure stays under manual control. Flash, a recent face or focus tap, manual EV, a burst or vendor processing can suppress a suggestion.
- **Luma HDR Auto** uses preview brightness to select a darker and a brighter exposure separately. **Why this shot** shows the planned offsets when the model was used. The original base exposure is unchanged.
- **Auto balance** is a new slider under **Retouch**. Begin at a low strength and compare with **Original**. The correction can affect intentionally dark shots and scenes with unusual lighting. It starts off and works independently of face detection.
- **Face retouch** uses a trained texture model on the cheeks and forehead. The model was trained on simulated skin patches. Use the slider to control how much smoothing you want. It starts off.

## Camera looks and review edits

**Before capture**, choose Photo, Night or Portrait and tap the three circles on the camera toolbar. **Camera looks** combines three tabs on a frozen frame. Tap **Original** to compare. **Apply** remembers your choices for future enhanced copies. **Reset** clears them and **Cancel** discards adjustments. Selecting an effect enables the copy. Pro captures retain their original JPEG and optional DNG.

| Control | What it changes |
| --- | --- |
| **Styles** | Choose Natural, Vivid, Cinema, Portrait, Film or Moody. Set strength to zero to skip the adaptive grade. |
| **Retouch** | Set **Auto balance** and **Face retouch** independently. Luma uses facial landmarks to gently soften texture on the cheeks and forehead. It leaves facial geometry unchanged. A failed check, missing landmarks or insufficient skin detail can leave the photo unchanged. |
| **Filters** | Choose None, Auto, Warm, Cool, Chrome, Fade, Mono, Noir or Sepia. Set intensity independently. At 100%, Mono and Noir produce black and white. |

**Auto filter** looks for a consistent colour cast or unusually soft or harsh contrast. It can choose Warm, Cool, Chrome, Fade or no filter. With a detected face it applies stricter thresholds and limits choices to Warm, Cool or none. When face detection is unavailable, Auto skips the filter. Manual filters remain available. Both Auto and retouch are opt-in and run on the phone.

**After capture**, tap the latest photo, select the JPEG version you want to use, then tap **Edit**. The editor starts with all adjustments off. **Save copy** edits that version and publishes a new JPEG under **DCIM/Luma**. Other files and future capture preferences stay unchanged. If no selected effect can be applied, review keeps the current photo. DNG files cannot be edited. Choose the original as the starting point to avoid repeated JPEG compression.

**Why this shot** describes the capture and the most recent review edit, including when retouching was skipped or which filter Auto selected. The preview is a scaled approximation. Luma checks the actual photo again before saving.

## Camera decisions

**Contextual camera decisions** run entirely on the phone. A 30-node decision graph combines recent light, contrast, movement and face checks with your settings and camera capabilities. The shutter locks those choices for the burst. When the frames arrive, Luma checks which images aligned before deciding whether to apply tone mapping and noise reduction. The rules use the existing on-device models and do not learn from your photos.

**Auto Night** is off by default. In **Photo**, turn on **Save enhanced copy**, turn off **Device HDR** if shown and set **Luma HDR** to **Auto** or **Off** if available. Enable **Auto Night** and hold steady in a dim scene. After three dark samples and a recent check that found no face, Luma can request three frames at the same exposure setting. The viewfinder shows **Auto Night • Hold steady**. Movement, a recent face, flash or a recent focus tap can prevent the burst. HDR has priority when both qualify. You can still choose **Night** yourself.

**Why this shot** appears when you tap the latest photo. It explains the capture choice, the number of usable frames for a burst, relevant processing decisions and the files saved. These notes stay in memory for the latest shot of the session. Luma omits them from shared images.

See [how Luma chooses camera skills](DECISIONS.md) to trace 25 simulated scenes in the offline viewer.

## AI noise reduction

**AI noise reduction** starts on and controls grain smoothing for photos. Switch it off to keep the Soft light tone curve without its grain smoothing. This choice is independent of CINE video. The app remembers both switches.

With **Soft light** off, Luma uses the earlier [photo denoiser](training/README.md) for eligible software copies. It checks for grain at the working resolution after any Night stacking. Manufacturer modes, successful HDR merges and Pro captures skip that denoiser. For a single-exposure comparison, select Photo, enable **Save enhanced copy** and turn off **Device HDR**, **Luma HDR** and **Auto Night** where available.

**Auto HDR and Night** now account for brightness changes and local motion. When combining frames, Luma checks for ambiguous alignment and can discard extra exposures instead of risking double edges.

## Camera controls

The viewfinder has a fixed shutter, a mode selector and a row of zoom stops based on the lens range. The automatic camera mode is now called **Photo**. Read the [UI and performance audit](AUDIT.md) for implementation details and remaining device checks.

- Swipe left or right across the preview or the horizontal mode strip. Tap a visible mode to go there directly.
- Tap to focus. Hold to lock focus and tap to release. Slide vertically in the viewfinder to change exposure where supported. A yellow square and sun show the focus point and exposure adjustment. Tap the EV reading to reset exposure. Pinch to zoom or tap a zoom ratio.
- Press either volume button once to shoot. Tap the timer to cycle through 3 seconds, 10 seconds and off. To cancel the countdown, tap the square stop button or press Back. Leaving the camera cancels it as well.
- Tap the sliders icon for settings. The app remembers selected guides, processing preferences and supported RAW settings. Flash and self-timer choices are temporary.
- Tap the last photo, then pinch or double-tap to zoom. Drag to pan, tap once to hide the controls, or switch versions to inspect the same area.

## Photography tools

**Photographic styles** — In Photo, Night or Portrait, tap the three overlapping circles on the camera toolbar. Compare Natural, Vivid, Cinema, Portrait, Film and Moody on a single preview frame. Move the strength slider, then tap **Apply** to use the selection for future processed copies. Zero disables style grading. Luma remembers the selection and strength. Previews approximate the final look because the scene and the camera’s processing can change at capture. Pro mode leaves the camera JPEG and DNG alone.

The on-device model analyzes a 224 × 224 copy and predicts colour and tone adjustments. Luma applies these at the processed photo’s resolution. Its renderer softens changes on skin-like colours and limits clipping. Low-RAM devices and phones where the model cannot run use adjustments derived from pixel statistics. No photos are sent to a server.

**Luma HDR** — Photo uses the manufacturer’s HDR extension where available. To try Luma’s own exposure fusion, switch off **Device HDR** in settings and keep **Save enhanced copy** on. On cameras that support exposure compensation you’ll see three options.

- **Auto** requests additional exposures for steady, high-contrast scenes.
- **On** requests them on every supported capture.
- **Off** disables HDR bracketing. Auto Night can still request three frames at the same exposure setting.

Keep the phone still through the bracket. Luma takes the normal JPEG first. Auto can request up to two more frames with offsets between 0.67 and 2 EV on each side, rounded to the camera’s supported steps and limits. On and fallback captures use approximately ±1.33 EV where possible. Flash disables bracketing. Luma aligns the images, reduces blending around movement, and ignores mismatched frames. If none qualify it processes the first frame alone. The resulting image is a standard sRGB JPEG. RAW merging and Ultra HDR gain maps are outside this release.

**Framing coach** — In Photo and Portrait, hold the phone steady to see a suggestion when there is a clear adjustment to make. The coach uses face position, edge patterns, screen thirds and the level sensor. A gold target suggests a new subject position. Turn off **Framing coach** in settings to hide it. This does not crop or change your image.

## Take a photo

Tap **Allow camera**, then swipe across the preview or tap a mode label. Tap a subject to focus where supported. Face metering in Photo and Portrait pauses for up to six seconds after a tap. Zooming cancels that temporary focus point. Tap the white shutter to capture.

- **Photo** prefers device HDR where available. Turn off Device HDR for flash. To keep enhancement to one frame, also turn off Luma HDR and Auto Night. Standard Photo mode requests a fixed 30 fps exposure range during movement on compatible cameras. The hardware may override this request.
- **Night** prefers the phone’s Night extension. To try Luma’s three-frame processing, turn off **Use device Night mode** if available. Hold steady through all three shots. Luma aligns up to two additional JPEGs to the first, rejects large differences and reduces blending on moving subjects. It keeps the first JPEG and saves a processed copy. If no other frame aligns, Luma processes one exposure. The on-screen message reports how many frames were used.
- **Portrait** uses an on-device person mask. Tap the aperture icon on the toolbar and adjust blur before shooting. **Estimate depth with AI** uses MiDaS to reduce blur near the subject’s estimated depth. Low-memory phones or unavailable inference fall back to the person mask. Fine hair and object boundaries may show artifacts. If separation fails, Luma skips blur. Independent edits can still be saved on a copy. Select **Use device portrait** for the manufacturer’s processing where supported.
- **Pro** exposes controls supported by the selected camera. Changing ISO or Time switches both to manual, initializing the other at ISO 100 or 1/100 s within the available ranges. Focus is in diopters, with zero representing infinity. WB selects camera presets. Reset restores automatic control. Tap-to-focus and EV depend on automatic focus and exposure.
- **Pro RAW** is optional. Select Pro and tap the settings sliders. Enable **Save RAW + JPEG** on a compatible lens before adjusting manual controls. Changing the format resets those controls. Enable **Develop an extra JPEG from DNG** for a third file where the platform can decode the DNG within memory limits. Luma adjusts shadows and highlights on the decoded image. DNG decoding and the use of embedded previews depend on the phone. Development does not overwrite the original files.

Use the zoom buttons or switch between front and rear cameras. Android chooses physical lenses or digital cropping. A zoom ratio does not guarantee optical zoom. The interface follows the display. New captures follow the phone’s orientation. The grid, level and histogram are in settings. Histogram and motion hints sample the preview.

## Review and share

Tap the thumbnail beside or below the shutter for the latest shot in this session. Compare versions, share the displayed photo, or use **Share DNG** for the paired sensor file. Find previous photos in the system gallery or **DCIM/Luma**. A compatible RAW viewer may be needed for DNG files.

The viewer uses scaled previews up to 5 MP per version. Sharing sends the selected file at its saved resolution. The original JPEG uses the resolution negotiated by CameraX for 4:3 capture. It may differ from the sensor’s maximum resolution. Software copies are limited to 16 MP for Photo, Portrait and review edits, 12 MP for bracketed HDR and stacked Night and 8 MP for DNG development. Memory limits may further reduce the size.

## Build and test

Open the source in Android Studio with JDK 17, SDK Platform 35, Build Tools 34.0.0 and Android SDK Platform Tools. Set ANDROID_HOME or configure the SDK through Android Studio. The first build and Robolectric test need access to Google Maven, Maven Central and Gradle downloads.

    ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug

On Windows use gradlew.bat. The APK is in app/build/outputs/apk/debug/. Gradle 8.10.2 is pinned. No private signing key is included. Use a private release keystore and a non-debuggable build before distributing commercially.

## Credits and dependencies

Luma uses Kotlin, Jetpack Compose, CameraX, Camera2 interop, bundled ML Kit models and LiteRT. The [MiDaS v2.1 Small model](https://github.com/isl-org/MiDaS/releases/tag/v2_1) from Intel ISL was converted to 8-bit weights for this build. See the [MIT license and conversion details](app/src/main/assets/Depth-LICENSE.txt), also available in **About Luma**. [PhotonCamera](https://github.com/bjzhou/PhotonCamera) informed the feature choices. The Luma capture and processing code was implemented independently.

[AdaptivePhotoNet](https://github.com/phiiggfdg/adaptive-retouch-6m-onnx/tree/3caa0885d3efff5632bb0d70b15d38df25a9bcc6) supplies a quantized ONNX model. See [attribution](app/src/main/assets/Retouch-NOTICE.txt), the [upstream Apache 2.0 license](app/src/main/assets/Retouch-LICENSE.txt), the [ONNX Runtime MIT license](app/src/main/assets/ORT-LICENSE.txt) and [third-party notices](app/src/main/assets/ORT-ThirdPartyNotices.txt). The app contains no training photos or third-party example APK. The repository flags separate rights for source photos. Review upstream and original data terms before commercial deployment. Luma’s framing and exposure fusion algorithms use no externally sourced training datasets.

## Physical device checklist

1. Check credits, denied permission, settings recovery, background and foreground transitions, mode changes and camera switches.
2. Test rotated photographs, focus, original metadata, gallery viewing, version comparison, sharing and low storage.
3. Check HDR, Portrait and Night with and without vendor extensions. Compare the same scene with depth estimation on and off. Try moving subjects and steady scenes under dim lighting.
4. Test paired RAW capture, manual exposure, zoom, DNG sharing and development on supported hardware. Verify that a JPEG-only lens still captures normally.
5. Compare with the stock camera and an iPhone under matched framing and lighting. Include mixed light, backlit faces across skin tones, motion and dim scenes. Evaluate highlights, noise, colour, fine detail, blur boundaries and shutter delay. Record the phone, OS, lens, mode and output sizes.
6. In Photo, try a backlit static subject, then a moving one. Check Auto, On and Off, EV restoration, exposure-limit behaviour, style strength and flash. Confirm that camera JPEGs remain unchanged. Check all six styles on faces under different light and record processing time, memory usage and capture delay.
7. Verify volume buttons, cancellation during the countdown and return from the background. Check pinch, tap and exposure gestures on front and rear cameras. Check the face box and histogram in vendor and RAW modes.
8. Compare AI noise reduction on and off in the same static scene, using matching exposure, zoom and style. Inspect hair, fabric, foliage, fine print and flat shadows at 100% on the saved files. Test moving faces, indoor light flicker and burst alignment on textures with repeating patterns.
9. Enable Auto Night, hold steady in a dim room and wait for the indicator. Check that flash, movement, a focus tap or a detected face suppresses it. Open **Why this shot** and compare its frame count with the status message. Check that the notes are absent from shared files.
10. Compare face retouch at 0%, 40% and 100% on varied skin tones, head angles, glasses, makeup and groups. Check eyes, brows, hair, skin texture and feature boundaries. Try a scene with no faces and a partly obscured face.
11. Compare all seven manual filters and Auto on steady scenes. Test the combined preview and Reset. Save an edit of a Pro JPEG with RAW enabled. Verify the original JPEG and DNG, the previous copy, the new copy, review notes and sharing.
12. With device HDR off, try bright and dark scenes in Photo and keep EV at zero. Check that an exposure tip never moves the slider. Verify manual EV and tap priority, exposure limits, bracketing offsets and restoration of the original exposure after capture.
13. Compare Auto balance at zero and several strengths on neutral charts, mixed light, deliberate colour casts and high- or low-key scenes. Check centre and corners, skin detail and channel clipping on the actual saved files.
14. Compare CINE and STD on front and back lenses. Switch from manual Pro exposure to Video and verify automatic exposure and focus resume. Check portrait and landscape files, framing, rotation, stabilization crop, saved colours, audio sync, duration, presentation timestamps and dropped frames on several phones.
15. Try denied and revoked microphone access, recording without sound, repeated stop, interruptions, low storage and playback. Confirm that no recording continues in the background. Test a long take for thermal throttling and encoder backpressure. Check that a failed Cinema effect returns to standard recording and that Photo mode still works.
16. Record neutral charts, backlit faces, pans across mixed lighting, deliberate exposure changes, flickering light and fast movement. Inspect colour shifts, skin tones and clipped details in exported files. Compare matched takes with independent viewers before drawing conclusions about image quality.
17. Toggle Soft light and check persistence across Photo, Night, Portrait and CINE. Compare the original, frozen preview and enhanced copy of a dim textured subject, a bright sky and a backlit face. Test motion, cuts, a focus tap and a slow pan from shadows into daylight. Inspect the recorded file for exposure pumping, detail loss, dropped frames and heating. Verify STD and Pro bypass the adjustment.
18. Lock on near text, wait ten seconds and recompose with a distant background or a face entering the scene. Take two photos, then repeat before and during video recording. Check exposure drags, tap release, zoom, camera changes, manual focus, interruptions, unsuccessful locks and fixed-focus lenses. Verify continuous focus resumes when the subject approaches.
19. Compare Motion protection on and off with a moving target and handheld shake in daylight and indoor light. Check original JPEG EXIF against the requests in **Why this shot**. Compare sharpness, noise, shutter delay, exposure recovery, burst suppression and video stabilization crop. Include a lens without manual sensor control and a phone without a gyroscope.
20. Rotate from portrait to each landscape direction in every mode. Check tap focus, the AF lock indicator, face boxes, zoom, guides, the countdown and both volume keys. Check front camera mirroring. Test with Auto-rotate enabled and with rotation locked.
21. Turn the phone during a burst and during CINE and STD recording. Verify the saved orientation stays fixed for each take and the next take uses the new orientation. Compare the preview with playback, including on phones whose natural display orientation is landscape.
