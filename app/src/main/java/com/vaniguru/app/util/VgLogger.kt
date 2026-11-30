package com.vaniguru.app.util

import android.util.Log

/**
 * CONTRACT FILE — owned by the foundation. Do not change signatures.
 *
 * Logging goes through this interface so domain code stays free of android.util.Log
 * and runs in plain JVM unit tests.
 */
interface VgLogger {
    fun d(tag: String, msg: String)
    fun w(tag: String, msg: String, t: Throwable? = null)
    fun e(tag: String, msg: String, t: Throwable? = null)
}

/** Tag of every line the smoke-test harness asserts on. */
const val SMOKE_TAG = "VaniGuru"

/**
 * Emit a machine-readable smoke marker: `D/VaniGuru: SMOKE <event>`.
 * scripts/smoke_test.sh greps for these, so the event names in docs/KRD.md §8.4 are a contract.
 */
fun VgLogger.smoke(event: String) = d(SMOKE_TAG, "SMOKE $event")

object AndroidVgLogger : VgLogger {
    override fun d(tag: String, msg: String) {
        Log.d(tag, msg)
    }

    override fun w(tag: String, msg: String, t: Throwable?) {
        Log.w(tag, msg, t)
    }

    override fun e(tag: String, msg: String, t: Throwable?) {
        Log.e(tag, msg, t)
    }
}

object NoopVgLogger : VgLogger {
    override fun d(tag: String, msg: String) = Unit
    override fun w(tag: String, msg: String, t: Throwable?) = Unit
    override fun e(tag: String, msg: String, t: Throwable?) = Unit
}

/** Collects lines in memory; handy for asserting smoke markers in unit tests. */
class RecordingVgLogger : VgLogger {
    private val _lines = mutableListOf<String>()
    val lines: List<String> get() = synchronized(_lines) { _lines.toList() }

    override fun d(tag: String, msg: String) = add("D/$tag: $msg")
    override fun w(tag: String, msg: String, t: Throwable?) = add("W/$tag: $msg")
    override fun e(tag: String, msg: String, t: Throwable?) = add("E/$tag: $msg")

    private fun add(line: String) {
        synchronized(_lines) { _lines.add(line) }
    }
}
