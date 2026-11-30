package com.vaniguru.app

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import com.vaniguru.app.session.ClearReason
import com.vaniguru.app.ui.VaniGuruApp
import com.vaniguru.app.ui.common.hasMicPermission
import com.vaniguru.app.ui.isEmulatorBuild
import com.vaniguru.app.ui.main.MainViewModel
import com.vaniguru.app.ui.theme.VaniGuruTheme

/**
 * The only activity. It hosts the start flow and Main (docs/REVAMP_SPEC.md §0.3, §0.4):
 * - every launch starts on the start flow; a launch after the activity was destroyed while the
 *   process lived ends any session still in the app (`session.clear reason=relaunch`);
 * - `onStop`/`onStart` times drive the 5-minute background rule in [com.vaniguru.app.session.SessionManager];
 * - finishing for good (a swipe from Recents while the process survives) ends the session;
 * - the permission is re-checked on every `onStart`, because a one-time grant expires once the
 *   app leaves the foreground (R4).
 */
class MainActivity : ComponentActivity() {

    private val container by lazy(LazyThreadSafetyMode.NONE) { (application as VaniGuruApplication).container }

    private val rootViewModel: RootViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this, RootViewModel.factory(container))[RootViewModel::class.java]
    }

    private val mainViewModel: MainViewModel by lazy(LazyThreadSafetyMode.NONE) {
        // The greeting comes from the session start on Main entry, not from start() (S-13, S-15).
        val factory = MainViewModel.factory(
            controller = container.voiceController,
            progress = container.ttsProgress,
            logger = container.logger,
            // Every session start, "Naya session" and end clears the visible history (§0.4).
            sessionStarts = container.sessionManager.changes,
            // The Settings "Demo" section: debug builds and emulators only (§4.1).
            demoAvailable = BuildConfig.DEBUG || isEmulatorBuild(Build.FINGERPRINT, Build.MODEL),
            // Output modes (§5.7): text-only, the no-voice notice, Dobara while muted, volume 0.
            output = container.outputModes.status,
            replayOnce = container.outputModes::replayOnce,
            mediaVolumeZero = container::mediaVolumeZero,
            stopTurn = container::stopTurn,
        )
        ViewModelProvider(this, factory)[MainViewModel::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The UI is always dark, so both system bars get light icons over a transparent scrim.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // A new launch while the old process is still alive: nothing of the last session survives.
        if (savedInstanceState == null) container.sessionManager.end(ClearReason.RELAUNCH)
        // Created before the first frame: the route and the engine warm-up (prepare()).
        val root = rootViewModel
        val main = mainViewModel
        setContent {
            VaniGuruTheme {
                VaniGuruApp(root = root, main = main, container = container)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        container.sessionManager.onForeground(SystemClock.elapsedRealtime())
        if (hasMicPermission()) {
            // Covers a grant made in system Settings while the app was away.
            mainViewModel.onMicPermissionGranted()
        } else if (container.sessionManager.current.value != null) {
            // In a session and the permission is gone (a one-time grant expired, R4): Main shows
            // the mic-off state. Reported once; the controller knows from then on.
            mainViewModel.onMicPermissionStillDenied()
        }
    }

    override fun onStop() {
        if (!isChangingConfigurations && !isFinishing) {
            container.sessionManager.onBackground(SystemClock.elapsedRealtime())
        }
        super.onStop()
    }

    override fun onDestroy() {
        // Swiped away from Recents while the process survives (back already ended its session).
        if (isFinishing && !isChangingConfigurations) container.sessionManager.end(ClearReason.SWIPE)
        super.onDestroy()
    }
}
