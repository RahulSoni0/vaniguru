package com.vaniguru.app.ui

import com.vaniguru.app.domain.VoiceController
import com.vaniguru.app.ui.main.MainViewModel

const val OHMS_LAW_DEMO_QUERY = "Class 9 Science, Ohm's law samjhao."
const val PHOTOSYNTHESIS_TEACHER_DEMO_QUERY = "Photosynthesis ko gaon ke example se kaise samjhau?"

/** Emulator check from the task brief; null-safe so it also runs in plain JVM tests. */
internal fun isEmulatorBuild(fingerprint: String?, model: String?): Boolean {
    val print = fingerprint.orEmpty()
    val device = model.orEmpty()
    return print.contains("generic") ||
        print.contains("emu") ||
        device.contains("sdk_gphone") ||
        device.contains("Emulator")
}

/**
 * The pre-revamp entry point, kept for the cross-module seam test that drives the demo chips
 * through the real orchestrator. It starts the controller the old way (`start()` greets). The app
 * itself builds [MainViewModel] directly and greets through the start flow (docs/REVAMP_SPEC.md
 * §3.2, S-13).
 *
 * @param demoStripExpandedByDefault whether the demo chips are available (debug or emulator).
 */
@Suppress("FunctionName")
fun VaniGuruViewModel(controller: VoiceController, demoStripExpandedByDefault: Boolean = false): MainViewModel =
    MainViewModel(controller, demoAvailable = demoStripExpandedByDefault, startController = true)
