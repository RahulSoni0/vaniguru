package com.vaniguru.app.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * Icons the Main screen and the answer card need that `material-icons-core` lacks, built from
 * Material Icons path data (Apache-2.0 assets, not a dependency; docs/REVAMP_SPEC.md §2.4, §7.1).
 * The flask for "science" is drawn by hand in the same 24-unit grid.
 */
object MainIcons {
    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(pathData = PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black))
            .build()

    val MicOff: ImageVector by lazy {
        icon(
            "mic_off",
            "M19,11h-1.7c0,0.74 -0.16,1.43 -0.43,2.05l1.23,1.23c0.56,-0.98 0.9,-2.09 0.9,-3.28z" +
                "M14.98,11.17c0,-0.06 0.02,-0.11 0.02,-0.17L15,5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v0.18l5.98,5.99z" +
                "M4.27,3L3,4.27l6.01,6.01L9,11c0,1.66 1.33,3 2.99,3 0.22,0 0.44,-0.03 0.65,-0.08l1.66,1.66" +
                "c-0.71,0.33 -1.5,0.52 -2.31,0.52 -2.76,0 -5.3,-2.1 -5.3,-5.1L5,11c0,3.41 2.72,6.23 6,6.72L11,21h2v-3.28" +
                "c0.91,-0.13 1.77,-0.45 2.54,-0.9L19.73,21 21,19.73 4.27,3z",
        )
    }

    val VolumeOff: ImageVector by lazy {
        icon(
            "volume_off",
            "M16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v2.21l2.45,2.45c0.03,-0.2 0.05,-0.41 0.05,-0.63z" +
                "M19,12c0,0.94 -0.2,1.82 -0.54,2.64l1.51,1.51C20.63,14.91 21,13.5 21,12c0,-4.28 -2.99,-7.86 -7,-8.77v2.06" +
                "c2.89,0.86 5,3.54 5,6.71zM4.27,3L3,4.27 7.73,9H3v6h4l5,5v-6.73l4.25,4.25c-0.67,0.52 -1.42,0.93 -2.25,1.18" +
                "v2.06c1.38,-0.31 2.63,-0.95 3.69,-1.81L19.73,21 21,19.73l-9,-9L4.27,3zM12,4L9.91,6.09 12,8.18V4z",
        )
    }

    val Stop: ImageVector by lazy { icon("stop", "M6,6h12v12H6z") }

    /** "Naya session" on Main (docs/REVAMP_SPEC.md §0.7). */
    val AddComment: ImageVector by lazy {
        icon(
            "add_comment",
            "M22,4c0,-1.1 -0.9,-2 -2,-2H4c-1.1,0 -1.99,0.9 -1.99,2L2,16c0,1.1 0.9,2 2,2h14l4,4V4z" +
                "M17,11h-4v4h-2v-4H7V9h4V5h2v4h4v2z",
        )
    }

    /** The "<topic> se juda" line on a chained card (§0.6.5). */
    val Link: ImageVector by lazy {
        icon(
            "link",
            "M3.9,12c0,-1.71 1.39,-3.1 3.1,-3.1h4V7H7c-2.76,0 -5,2.24 -5,5s2.24,5 5,5h4v-1.9H7" +
                "c-1.71,0 -3.1,-1.39 -3.1,-3.1zM8,13h8v-2H8v2zM17,7h-4v1.9h4c1.71,0 3.1,1.39 3.1,3.1" +
                "s-1.39,3.1 -3.1,3.1h-4V17h4c2.76,0 5,-2.24 5,-5s-2.24,-5 -5,-5z",
        )
    }

    val Help: ImageVector by lazy {
        icon(
            "help",
            "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM13,19h-2v-2h2v2z" +
                "M15.07,11.25l-0.9,0.92C13.45,12.9 13,13.5 13,15h-2v-0.5c0,-1.1 0.45,-2.1 1.17,-2.83l1.24,-1.26" +
                "c0.37,-0.36 0.59,-0.86 0.59,-1.41 0,-1.1 -0.9,-2 -2,-2s-2,0.9 -2,2L8,9c0,-2.21 1.79,-4 4,-4" +
                "s4,1.79 4,4c0,0.88 -0.36,1.68 -0.93,2.25z",
        )
    }

    val GraphicEq: ImageVector by lazy {
        icon("graphic_eq", "M7,18h2V6H7v12zM11,22h2V2h-2v20zM3,14h2v-4H3v4zM15,18h2V6h-2v12zM19,10v4h2v-4h-2z")
    }

    /** "menu_book" in the spec; the simpler Material "book" reads the same at chip size. */
    val Book: ImageVector by lazy {
        icon(
            "book",
            "M18,2H6c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2z" +
                "M6,4h5v8l-2.5,-1.5L6,12V4z",
        )
    }

    val Lightbulb: ImageVector by lazy {
        icon(
            "lightbulb",
            "M9,21c0,0.55 0.45,1 1,1h4c0.55,0 1,-0.45 1,-1v-1H9v1zM12,2C8.14,2 5,5.14 5,9c0,2.38 1.19,4.47 3,5.74V17" +
                "c0,0.55 0.45,1 1,1h6c0.55,0 1,-0.45 1,-1v-2.26c1.81,-1.27 3,-3.36 3,-5.74 0,-3.86 -3.14,-7 -7,-7z",
        )
    }

    /** "quiz" in the spec: the Material "assignment" sheet. */
    val Quiz: ImageVector by lazy {
        icon(
            "quiz",
            "M19,3h-4.18C14.4,1.84 13.3,1 12,1c-1.3,0 -2.4,0.84 -2.82,2H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14" +
                "c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2zM12,3c0.55,0 1,0.45 1,1s-0.45,1 -1,1 -1,-0.45 -1,-1 0.45,-1 1,-1z" +
                "M14,17H7v-2h7v2zM17,13H7v-2h10v2zM17,9H7V7h10v2z",
        )
    }

    /** A flask, drawn in the 24-unit grid. */
    val Science: ImageVector by lazy {
        icon(
            "science",
            "M7,2v2h1v4.5L3.5,18.2C2.9,19.5 3.8,21 5.3,21h13.4c1.5,0 2.4,-1.5 1.8,-2.8L16,8.5V4h1V2H7z" +
                "M10,4h4v5l1.6,3.5H8.4L10,9V4z",
        )
    }

    val Calculate: ImageVector by lazy {
        icon(
            "calculate",
            "M19,3H5C3.9,3 3,3.9 3,5v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2V5C21,3.9 20.1,3 19,3z" +
                "M13.03,7.06L14.09,6l1.41,1.41L16.91,6l1.06,1.06l-1.41,1.41l1.41,1.41l-1.06,1.06L15.5,9.54l-1.41,1.41" +
                "l-1.06,-1.06l1.41,-1.41L13.03,7.06zM6.25,7.72h5v1.5h-5V7.72zM11.5,16h-2v2H8v-2H6v-1.5h2v-2h1.5v2h2V16z" +
                "M18,17.25h-5v-1.5h5V17.25zM18,14.75h-5v-1.5h5V14.75z",
        )
    }

    /** "Dheere" (slow speech): the Material "speed" gauge. */
    val Slow: ImageVector by lazy {
        icon(
            "slow",
            "M20.38,8.57l-1.23,1.85a8,8 0,0 1,-0.22 7.58H5.07A8,8 0,0 1,15.58 6.85l1.85,-1.23A10,10 0,0 0,3.35 19" +
                "a2,2 0,0 0,1.72 1h13.85a2,2 0,0 0,1.74 -1a10,10 0,0 0,-0.27 -10.44z" +
                "M10.59,15.41a2,2 0,0 0,2.83 0l5.66,-8.49l-8.49,5.66a2,2 0,0 0,0 2.83z",
        )
    }

    val ArrowDown: ImageVector by lazy {
        icon("arrow_downward", "M20,12l-1.41,-1.41L13,16.17V4h-2v12.17l-5.58,-5.59L4,12l8,8 8,-8z")
    }
}
