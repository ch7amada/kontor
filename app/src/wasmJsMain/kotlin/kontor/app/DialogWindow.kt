package kontor.app

import androidx.compose.ui.window.DialogProperties

// The dialog lays itself out in the full browser window.
internal actual fun edgeToEdgeDialogProperties() = DialogProperties(usePlatformDefaultWidth = false)
