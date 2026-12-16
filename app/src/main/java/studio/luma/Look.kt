package studio.luma

import android.content.SharedPreferences

/** An immutable edit recipe, independent of the camera mode and saved only on Apply. */
data class Look(
    val style: PhotoStyle = PhotoStyle.NATURAL,
    val strength: Float = .75f,
    val retouch: Float = 0f,
    val filter: PhotoFilter = PhotoFilter.NONE,
    val filterStrength: Float = .65f,
    val balance: Float = 0f
) {
    val hasStyle get() = strength.isFinite() && strength > 0f
    val hasRetouch get() = retouch.isFinite() && retouch > 0f
    val hasFilter get() = filter != PhotoFilter.NONE && filterStrength.isFinite() && filterStrength > 0f
    val hasBalance get() = balance.isFinite() && balance > 0f
    val hasEdits get() = hasStyle || hasRetouch || hasFilter || hasBalance
    internal fun normalized() = copy(strength = strength.unit(), retouch = retouch.unit(),
        filterStrength = filterStrength.unit(), balance = balance.unit())

    internal fun save(prefs: SharedPreferences) {
        val safe = normalized()
        prefs.edit().putInt("style", style.ordinal).putFloat("intensity", safe.strength)
            .putFloat("retouch", safe.retouch).putString("filter", filter.name)
            .putFloat("filterStrength", safe.filterStrength).putFloat("balance", safe.balance).apply()
    }

    internal companion object {
        fun restore(prefs: SharedPreferences) = Look(
            PhotoStyle.entries.getOrNull(prefs.getInt("style", 0)) ?: PhotoStyle.NATURAL,
            prefs.getFloat("intensity", .75f),
            prefs.getFloat("retouch", 0f),
            PhotoFilter.entries.firstOrNull { it.name == prefs.getString("filter", null) } ?: PhotoFilter.NONE,
            prefs.getFloat("filterStrength", .65f),
            prefs.getFloat("balance", 0f)
        ).normalized()
    }
}

private fun Float.unit() = if (isFinite()) coerceIn(0f, 1f) else 0f
