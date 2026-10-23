package kontor.app

import androidx.compose.ui.window.DialogProperties

// A full-screen window that does not fit the system windows: Compose then hands the dialog the system bar and keyboard
// insets (with a fitting window it sets adjustNothing on Android 12+, and the keyboard covers the dialog).
internal actual fun edgeToEdgeDialogProperties() = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
