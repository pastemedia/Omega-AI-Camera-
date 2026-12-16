# How Luma chooses camera skills

Start with **Soft light** to see the default enhanced photo path. The model adjusts tone and grain together. The graph withholds the separate tone and noise passes to avoid processing the image twice. The other examples keep Soft light off to illustrate individual skills.

Compare **Portrait retouch** with **Subject moved away**. Only the final photograph can enable face retouch. Then compare **Muted landscape** with **Protect skin tones**. Auto chooses Chrome for muted scenery and skips it for a face in the same light. **Edit a Pro JPEG** illustrates how a filter can be applied after capture while preserving the camera files.

Try **Steady night scene** and **Person in low light** in the offline viewer. The two scenes have the same lighting. A recent face changes the second decision to a single exposure, reducing the chance of a double image. To compare another pair, select **Backlit window**, choose **AI noise reduction**, enable **Trace inputs**, then advance to **HDR fallback**. When the extra frames fail alignment, the graph allows the noise check on the first exposure.

## Reproduce the graph

From the repository root, run the following command using the [Android build prerequisites](README.md#build-and-test).

    ./gradlew :app:testDebugUnitTest --tests 'studio.luma.DecisionReportTest'

Open `app/build/reports/luma-decisions.html` in a browser. It works offline. The 25 examples use the Android decision code with simulated observations, settings, frame alignment results, colour samples and face checks. A filled dot means a condition was met or a skill was enabled. The camera can still reject a request, and a model may decide to skip a particular image. The examples measure neither image quality nor capture speed.

## Focus and shake protection

**Locked focus** illustrates why a face entering the frame cannot take over after a hold. [FocusControl](app/src/main/java/studio/luma/FocusControl.kt) requests only AF with automatic cancellation disabled. CameraX must support the AF action at the point and report success. A failure, cancellation or timeout returns to normal camera focus. Late results cannot reinstate an old lock. The camera handles continuous focus where available. Luma cancels automatic face metering on motion while preserving the user’s lock.

**Camera shake** shows the decision between ordinary preview samples. [ShakeMonitor](app/src/main/java/studio/luma/ShakeMonitor.kt) looks for sustained angular speed of at least 0.10 rad/s across 12 ms or more. The sensor holds the shake signal for 650 ms. Each new shake and each full preview sampled during a shake clears the streak of still frames. The same 1.8 second settling period applies to camera shake and detected scene motion. An isolated gyro event cannot refresh the preview or old face detections. With an analysis stream, standard Photo and Portrait check for movement roughly every 200 ms while Motion protection is on. Only full samples qualify the scene for bursts. On a phone without a gyroscope, image motion still works. A lens without an analysis stream uses the regular thumbnail checks.

[MotionExposure](app/src/main/java/studio/luma/MotionExposure.kt) requests optical stabilization and a fixed 30 fps auto-exposure range during movement where supported. For a single standard Photo or Portrait capture with zero EV, a compatible manual sensor and a settled automatic exposure within 250 ms, Luma targets 1/125 s for movement or 1/250 s for shake or at least 2× zoom. It balances shutter time against sensitivity, increasing ISO at most fourfold and never above ISO 1600. It skips this change if the shutter would shorten by less than 20%, the reading is stale, focus lock is pending, zoom just changed or there is extra gain after sensor capture. Where the camera timestamps exposures on the Android elapsed-time clock, Luma measures freshness from the sensor timestamp. Other cameras use callback arrival time. A 250 ms timeout falls back to auto exposure. The app restores automatic exposure before processing the JPEG. **Why this shot** reports requests. Check the camera JPEG metadata for actual values.

Flash, an active HDR bracket, Night, Pro and device extensions keep their own exposure paths. If a bracket cannot run because enhanced copies are off or the lens lacks exposure range, the stored HDR preference leaves motion protection available. Video makes a separate stabilization and frame-rate request at binding. These changes use camera control rules. They do not change any model weights.

## Inputs and priorities

Compare **Protect highlights** with **Keep manual exposure** to see how the camera suppresses learned advice after you set EV. **Adaptive HDR spacing** uses a simulated histogram and the packaged bracket model. **Balance a JPEG** shows an edit that can run without checking for faces. See [training and evaluation](training/skills/README.md) for the distinction between learned predictions and the graph rules.

| Situation | Decision |
| --- | --- |
| Starting the preview, changing cameras, zooming or missing a sample for over one second | Discard old observations. Automatic bursts wait for new evidence. |
| Recent movement | Image motion holds off automatic bursts for 1.8 seconds. Gyroscope movement also vetoes automatic bursts. Request shorter exposures where supported in standard Photo and Portrait. |
| Focus lock | Suppress automatic face metering, Auto Night and exposure advice until release. Exposure remains independent. |
| Focus tap | Give manual focus priority over face metering and Auto Night for six seconds. |
| Device HDR, Night or Portrait extension active | Let the phone handle capture. Skip Luma stacking. Soft light and requested edits can run on a separate copy. |
| Pro mode | Retain camera output. Use RAW + JPEG only when bound. DNG development requires RAW and user opt-in. |
| Exposure advice | In standard Photo, the framing coach shows a hint after two steady samples agree. Suppress it for manual EV, focus priority, a recent face, bursts and flash. Never move the slider automatically. |
| HDR spacing | For Auto HDR the model chooses each offset separately. Forced HDR and missing estimates retain the standard ±1.33 EV target. Lens limits take priority. |
| Flash requested and available | Take one exposure, including when Luma HDR is set to On. |
| Two steady high-contrast samples | Auto HDR can request up to two extra exposures within the camera’s EV range. Forced HDR skips the contrast and stability requirements. |
| Three steady samples with mean luminance below 58 on a 0–255 scale | If Auto Night is enabled, require a successful face check within 2.4 seconds and no recent face. A positive detection lasts 2.4 seconds even if the next check misses it. HDR has priority. |
| Explicit software Night | Request three equal exposures. No automatic scene threshold is needed. |
| Software Portrait with blur | Use the person mask. Try AI depth only if enabled, the phone is not classified as low RAM and the heap limit is at least 192 MiB. Keep the mask if depth fails. |
| HDR alignment succeeds | Fusion handles the bracket. Skip the older tone and noise passes. Soft light can process the merged result. |
| No extra frames align | Use the base frame. Reevaluate tone and filtering with the frozen settings. |

## Edit decisions

An edit recipe holds a style and strength, independent balance and face retouch strengths and a filter and intensity. The graph has 30 nodes in total. These decisions govern image edits.

| Decision | Input and outcome |
| --- | --- |
| Soft light | With enhancements enabled, apply [automatic tone and grain control](training/soft/README.md) to the Photo, Night or Portrait copy before style and filter. The photo noise switch can disable smoothing separately. Pro, review edits and the original JPEG bypass this stage. CINE video uses the same model in its own renderer. |
| Edit copy | A nonempty enabled recipe permits a copy in Photo, Night or Portrait. Explicit edits in review use an independent recipe and skip the capture passes. |
| Check saved frame | Run one face check on an upright thumbnail for retouch or an Auto filter. Manual filters and styles require no such check. |
| Face in photo | Use only detection on the photograph for this decision. Distinguish an unavailable check from a successful check with no face. |
| Auto balance | Estimate midtone, temperature, tint and contrast corrections from the photo. Apply bounded curves at the selected strength before style and filter. |
| Face retouch | Require a detected face. Use a learned texture-dependent smoothing weight when possible. The renderer checks landmarks, samples local skin colours and softly adjusts luminance in the cheeks and forehead. Missing landmarks or sharp edges can prevent any change. |
| Photo style | Infer a recipe for the selected style. Reuse its prediction while changing the slider. Fall back to local statistics when the model is unavailable. |
| Auto filter and Colour filter | Auto checks a 100 × 100 colour sample. With a face, it uses only strong cast corrections. Manual filters work independently of the detector. A filter runs after style grading. |

If Portrait segmentation fails, the remaining selected edits can run without blur. Retouch and Auto filter share the same face check. Landmark positions are needed only during rendering and never become part of a saved shot.

## Implementation

1. [SceneHistory](app/src/main/java/studio/luma/SceneHistory.kt) accumulates preview statistics sampled about every 600 ms. [Camera](app/src/main/java/studio/luma/Camera.kt) checks freshness at the shutter and freezes the inputs.
2. [SkillGraph](app/src/main/java/studio/luma/SkillGraph.kt) evaluates each rule once per plan in dependency order. Looking up another decision through `active()` records its edge. An edge can represent a requirement or a veto. Each rule gives its first blocking reason.
3. [Photos](app/src/main/java/studio/luma/Photos.kt) reports how many additional frames were accepted. `afterFusion` uses the same inputs to resolve dependent rules. [ShotExplanation](app/src/main/java/studio/luma/ShotExplanation.kt) combines the plan with the actual processing outcome for review.
4. [PhotoEdits](app/src/main/java/studio/luma/PhotoEdits.kt) calls `afterPhoto` with the actual face count and RGB sample. [FaceRetouch](app/src/main/java/studio/luma/FaceRetouch.kt) and [PhotoFilter](app/src/main/java/studio/luma/PhotoFilter.kt) implement the local effects. Preview, capture and review use the same renderers. The preview is downsampled, so apparent detail and detections can differ at capture resolution.
5. To add a skill, declare it in `Skill`, evaluate it after its prerequisites, connect the decision to the relevant camera or processing step and add tests covering activation, exclusions and failure. [SkillGraphTest](app/src/test/java/studio/luma/SkillGraphTest.kt) checks graph ordering and incompatible actions across 3,072 combinations. [EditDecisionTest](app/src/test/java/studio/luma/EditDecisionTest.kt) checks 3,456 combinations of mode, switch settings, filter and detector result. [DecisionReportTest](app/src/test/java/studio/luma/DecisionReportTest.kt) exports the rules to the viewer.

This policy is deterministic. It does not store a history of people, upload images or retrain the models. Preview statistics may miss a moving subject or a face. Use the [physical device checklist](README.md#physical-device-checklist) to test the thresholds, shutter delay and image quality on each target camera.
