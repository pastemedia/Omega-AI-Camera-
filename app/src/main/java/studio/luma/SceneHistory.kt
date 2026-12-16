package studio.luma

internal data class SceneEvidence(
    val fresh: Boolean = false,
    val steady: Boolean = false,
    val dark: Boolean = false,
    val contrast: Boolean = false,
    val motion: Boolean = false,
    val face: Boolean = false,
    val facesChecked: Boolean = false,
    val spacing: BracketSpacing? = null,
    val meterAdvice: Int = 0
)

/** Main-thread evidence from preview samples. Times use elapsedRealtime milliseconds. */
internal class SceneHistory {
    private var lastSample: Long? = null
    private var lastMotion: Long? = null
    private var lastFace: Long? = null
    private var lastCheck: Long? = null
    private var stillFrames = 0
    private var darkFrames = 0
    private var contrastFrames = 0
    private var lastDirection = 0
    private var advice = 0
    private var bracket: BracketSpacing? = null

    private fun clearStreaks() {
        stillFrames = 0
        darkFrames = 0
        contrastFrames = 0
        lastDirection = 0
        advice = 0
        bracket = null
    }

    fun reset() {
        lastSample = null
        lastMotion = null
        lastFace = null
        lastCheck = null
        clearStreaks()
    }

    /** Gyroscope events can interrupt a streak between samples without refreshing the preview. */
    fun recordMotion(now: Long) {
        if (fresh(now)) clearStreaks() else reset()
        lastMotion = now
    }

    fun update(
        scene: Scene, now: Long, direction: Int = 0, spacing: BracketSpacing? = null,
        shaking: Boolean = false
    ) {
        val previous = lastSample
        if (previous != null && now - previous !in 0L..FRESH_MS) reset()
        val moving = scene.moving || shaking
        if (previous == now && !moving) return
        lastSample = now
        if (moving) {
            recordMotion(now)
            return
        }

        // Start gathering new evidence during the motion hold. An interruption
        // restarts just the affected streak, so one bright frame vetoes Night.
        // A single outlying reading must not produce a coaching prompt.
        advice = if (direction == lastDirection) direction else 0
        lastDirection = direction
        bracket = if (scene.contrast) spacing else null
        stillFrames = minOf(2, stillFrames + 1)
        contrastFrames = if (scene.contrast) minOf(2, contrastFrames + 1) else 0
        darkFrames = if (scene.average < 58) minOf(3, darkFrames + 1) else 0
    }

    fun observeFace(present: Boolean, now: Long) {
        // A missed detection cannot cancel a recent positive. A face callback
        // alone cannot revive a paused or expired preview.
        if (!fresh(now)) return
        lastCheck = now
        if (present) lastFace = now
    }

    private fun fresh(now: Long): Boolean =
        lastSample?.let { now - it in 0L..FRESH_MS } == true

    fun snapshot(now: Long): SceneEvidence {
        if (!fresh(now)) return SceneEvidence()
        val motion = lastMotion?.let { now - it in 0L until MOTION_HOLD_MS } == true
        val steady = stillFrames >= 2 && !motion
        return SceneEvidence(
            fresh = true,
            steady = steady,
            dark = steady && darkFrames >= 3,
            contrast = steady && contrastFrames >= 2,
            motion = motion,
            meterAdvice = if (steady) advice else 0,
            spacing = bracket.takeIf { steady && contrastFrames >= 2 },
            face = lastFace?.let { now - it in 0L until FACE_HOLD_MS } == true,
            facesChecked = lastCheck?.let { now - it in 0L until FACE_HOLD_MS } == true
        )
    }

    private companion object {
        // The preview is sampled every 600 ms. Allow jitter, but a missed
        // sample breaks continuity. Face detection runs about every 1800 ms.
        const val FRESH_MS = 1000L
        const val MOTION_HOLD_MS = 1800L
        const val FACE_HOLD_MS = 2400L
    }
}
