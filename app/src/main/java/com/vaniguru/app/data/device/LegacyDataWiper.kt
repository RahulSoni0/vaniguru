package com.vaniguru.app.data.device

import com.vaniguru.app.util.VgLogger
import com.vaniguru.app.util.smoke

/**
 * Nothing about a learner persists (docs/REVAMP_SPEC.md §0.5). On every cold start, on IO, this
 * deletes `learner.db` (Room also drops its `-wal`, `-shm` and `-journal` files through
 * `Context.deleteDatabase`) and every `vaniguru_prefs` key except `mic_asked`. It is idempotent,
 * so an upgraded install loses its old records on the first launch of this build and a clean
 * phone reports `absent` and `prefs_removed=0`.
 *
 * It never touches `filesDir` (models, the NCERT pack, Sherpa models) or the curriculum database:
 * that is content, not learner data. The file and preference operations are parameters, so it is
 * unit-tested without Android.
 *
 * @param databaseExists true when `learner.db` is on the phone.
 * @param deleteDatabase deletes `learner.db` and its side files; true when something was deleted.
 * @param removePrefs removes every pref except `mic_asked`; returns how many keys went.
 */
class LegacyDataWiper(
    private val databaseExists: () -> Boolean,
    private val deleteDatabase: () -> Boolean,
    private val removePrefs: () -> Int,
    private val logger: VgLogger,
) {
    /** What one run did, as logged. */
    data class Result(val learnerDbDeleted: Boolean, val prefsRemoved: Int)

    fun wipe(): Result {
        val existed = runCatching(databaseExists).getOrDefault(false)
        val deleted = existed && runCatching(deleteDatabase).getOrDefault(false)
        val removed = runCatching(removePrefs).getOrElse {
            logger.w(TAG, "legacy prefs could not be removed", it)
            0
        }
        logger.smoke("legacy.wipe learner_db=${if (deleted) "deleted" else "absent"} prefs_removed=$removed")
        return Result(deleted, removed)
    }

    companion object {
        private const val TAG = "VaniGuru"

        /** The database an older build kept per-learner records in. */
        const val LEARNER_DB = "learner.db"
    }
}
