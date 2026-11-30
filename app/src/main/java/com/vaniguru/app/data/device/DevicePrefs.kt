package com.vaniguru.app.data.device

import android.content.Context
import android.content.SharedPreferences

/**
 * The only thing VaniGuru remembers between launches (docs/REVAMP_SPEC.md §0.5): whether the
 * system microphone dialog has been shown on this phone. It is needed to tell "never asked" from
 * "permanently denied", which `shouldShowRequestPermissionRationale` cannot do. It says nothing
 * about a learner.
 *
 * SharedPreferences `vaniguru_prefs` with exactly one key, [KEY_MIC_ASKED]. The keys an older
 * build left behind are removed on every cold start by [LegacyDataWiper] through [removeAllExcept].
 */
class DevicePrefs(private val prefs: SharedPreferences) {

    /** True once the system mic dialog has been launched on this phone. */
    val micAsked: Boolean get() = prefs.getBoolean(KEY_MIC_ASKED, false)

    fun setMicAsked() {
        if (!micAsked) prefs.edit().putBoolean(KEY_MIC_ASKED, true).apply()
    }

    /** Every key in the file, including ones an older build wrote. */
    fun keys(): Set<String> = prefs.all.keys.toSet()

    /** Removes every key except [keep], synchronously; returns how many were removed. */
    fun removeAllExcept(keep: Set<String> = setOf(KEY_MIC_ASKED)): Int {
        val doomed = keys() - keep
        if (doomed.isEmpty()) return 0
        val editor = prefs.edit()
        doomed.forEach { editor.remove(it) }
        editor.commit()
        return doomed.size
    }

    companion object {
        const val FILE = "vaniguru_prefs"
        const val KEY_MIC_ASKED = "mic_asked"

        fun create(context: Context): DevicePrefs =
            DevicePrefs(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))
    }
}
