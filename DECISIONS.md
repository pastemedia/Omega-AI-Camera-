# How Luma chooses camera skills

Try **Steady night scene** and **Person in low light** in the offline viewer. The two scenes have the same lighting. A recent face changes the second decision to a single exposure, reducing the chance of a double image. To compare another pair, select **Backlit window**, choose **AI noise reduction**, enable **Trace inputs**, then advance to **HDR fallback**. When the extra frames fail alignment, the graph allows the noise check on the first exposure.

## Reproduce the graph

From the repository root, run the following command using the [Android build prerequisites](README.md#build-and-test).

    ./gradlew :app:testDebugUnitTest --tests 'studio.luma.DecisionReportTest'

Open `app/build/reports/luma-decisions.html` in a browser. It works offline. Each example uses the Android decision code with simulated observations, settings and frame alignment results. A filled dot means a condition was met or a skill was enabled. The camera can still reject a request, and a model may decide to skip a particular image. The examples measure neither image quality nor capture speed.

## Inputs and priorities

| Situation | Decision |
| --- | --- |
| Starting the preview, changing cameras, zooming or missing a sample for over one second | Discard old observations. Automatic bursts wait for new evidence. |
| Recent movement | Hold off automatic bursts for 1.8 seconds. Request the fixed 30 fps auto-exposure range in Photo where supported. |
| Focus tap | Give manual focus priority over face metering and Auto Night for six seconds. |
| Device HDR, Night or Portrait extension active | Let the phone handle capture. Skip Luma stacking, software tone and noise filtering. A requested style can still run on a copy. |
| Pro mode | Retain camera output. Use RAW + JPEG only when bound. DNG development requires RAW and user opt-in. |
| Flash requested and available | Take one exposure, including when Luma HDR is set to On. |
| Two steady high-contrast samples | Auto HDR can request up to two extra exposures within the camera’s EV range. Forced HDR skips the contrast and stability requirements. |
| Three steady samples with mean luminance below 58 on a 0–255 scale | If Auto Night is enabled, require a successful face check within 2.4 seconds and no recent face. A positive detection lasts 2.4 seconds even if the next check misses it. HDR has priority. |
| Explicit software Night | Request three equal exposures. No automatic scene threshold is needed. |
| Software Portrait with blur | Use the person mask. Try AI depth only if enabled, the phone is not classified as low RAM and the heap limit is at least 192 MiB. Keep the mask if depth fails. |
| HDR alignment succeeds | Fusion handles tone. Skip extra tone mapping and noise filtering. |
| No extra frames align | Use the base frame. Reevaluate tone and filtering with the frozen settings. |

## Implementation

1. [SceneHistory](app/src/main/java/studio/luma/SceneHistory.kt) accumulates preview statistics sampled about every 600 ms. [Camera](app/src/main/java/studio/luma/Camera.kt) checks freshness at the shutter and freezes the inputs.
2. [SkillGraph](app/src/main/java/studio/luma/SkillGraph.kt) evaluates each rule once per plan in dependency order. Looking up another decision through `active()` records its edge. An edge can represent a requirement or a veto. Each rule gives its first blocking reason.
3. [Photos](app/src/main/java/studio/luma/Photos.kt) reports how many additional frames were accepted. `afterFusion` uses the same inputs to resolve dependent rules. [ShotExplanation](app/src/main/java/studio/luma/ShotExplanation.kt) combines the plan with the actual processing outcome for review.
4. To add a skill, declare it in `Skill`, evaluate it after its prerequisites, connect the decision to the relevant camera or processing step and add tests covering activation, exclusions and failure. [SkillGraphTest](app/src/test/java/studio/luma/SkillGraphTest.kt) checks graph ordering and incompatible actions across 3,072 combinations. [DecisionReportTest](app/src/test/java/studio/luma/DecisionReportTest.kt) exports the rules to the viewer.

This policy is deterministic. It does not store a history of people, upload images or retrain the models. Preview statistics may miss a moving subject or a face. Use the [physical device checklist](README.md#physical-device-checklist) to test the thresholds, shutter delay and image quality on each target camera.
