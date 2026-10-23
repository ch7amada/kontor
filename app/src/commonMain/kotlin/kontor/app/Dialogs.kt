package kontor.app

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * The window of a [KontorDialog]: on Android it spans the screen edge to edge, so the dialog itself can keep clear of
 * the system bars and the keyboard (a platform-sized dialog window ignores the keyboard on Android 12+).
 */
internal expect fun edgeToEdgeDialogProperties(): DialogProperties

/**
 * An alert dialog (icon, title, content, actions; laid out as the M3 AlertDialog) that always fits the visible area:
 * it keeps clear of the status bar, the navigation bar and the keyboard, and only its [text] scrolls when space runs
 * short, so icon, title and actions stay in view (e.g. at a large font scale with the keyboard open). [text] gets its
 * scrolling from here, so it must not scroll itself. While it can scroll, dividers set it off from title and actions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KontorDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    // Whatever closes the dialog (save, cancel, a tap beside it), the screen behind it gets no focused field back, so
    // the keyboard does not pop up for it.
    val screenFocus = LocalFocusManager.current
    DisposableEffect(screenFocus) { onDispose { screenFocus.clearFocus() } }
    Dialog(onDismissRequest, edgeToEdgeDialogProperties()) {
        // The window fills the screen, so a tap beside the dialog lands here and dismisses it, as on a platform dialog.
        Box(
            Modifier.fillMaxSize()
                .pointerInput(onDismissRequest) { detectTapGestures { onDismissRequest() } }
                .safeDrawingPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                // Taps on the dialog itself must not reach the dismissing box behind it.
                Modifier.widthIn(min = 280.dp, max = 560.dp).pointerInput(Unit) { detectTapGestures { } },
                shape = AlertDialogDefaults.shape,
                color = AlertDialogDefaults.containerColor,
                tonalElevation = AlertDialogDefaults.TonalElevation,
            ) {
                // No side padding here: the dividers of scrolling content run the full width.
                Column(Modifier.padding(vertical = 24.dp)) {
                    icon?.let {
                        CompositionLocalProvider(LocalContentColor provides iconContentColor) {
                            Box(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 16.dp).align(Alignment.CenterHorizontally)) { it() }
                        }
                    }
                    title?.let {
                        CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.titleContentColor) {
                            ProvideTextStyle(MaterialTheme.typography.headlineSmall) {
                                Box(
                                    Modifier.padding(start = 24.dp, end = 24.dp, bottom = if (text != null) 8.dp else 16.dp)
                                        .align(if (icon == null) Alignment.Start else Alignment.CenterHorizontally),
                                ) { it() }
                            }
                        }
                    }
                    text?.let {
                        val scroll = rememberScrollState()
                        val dividerColor = MaterialTheme.colorScheme.outlineVariant
                        CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.textContentColor) {
                            ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                                // Takes what is left, so a long form scrolls instead of pushing title or actions out. The
                                // 16dp above and 24dp below are split around the dividers, which are drawn only while
                                // the content is taller than the room it gets (maxValue is MAX_VALUE before measuring).
                                Box(
                                    Modifier.weight(1f, fill = false)
                                        .fillMaxWidth()
                                        .drawWithContent {
                                            drawContent()
                                            if (scroll.maxValue in 1 until Int.MAX_VALUE) {
                                                val stroke = 1.dp.toPx()
                                                val top = stroke / 2
                                                val bottom = size.height - stroke / 2
                                                drawLine(dividerColor, Offset(0f, top), Offset(size.width, top), stroke)
                                                drawLine(dividerColor, Offset(0f, bottom), Offset(size.width, bottom), stroke)
                                            }
                                        }
                                        .verticalScroll(scroll)
                                        .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 12.dp),
                                ) { it() }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    ProvideTextStyle(MaterialTheme.typography.labelLarge) {
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            dismissButton?.invoke()
                            confirmButton()
                        }
                    }
                }
            }
        }
    }
}

/**
 * The dialog-level line under a form: what the server said ([error]) or, while offline, why everything is greyed
 * out. Field problems are shown on their fields instead. It sits at the end of a form that can be taller than the
 * screen, so a new [error] scrolls itself into view.
 */
@Composable
fun DialogStatus(error: String?) {
    val status = remember { BringIntoViewRequester() }
    LaunchedEffect(error) { if (error != null) status.bringIntoView() }
    Box(Modifier.bringIntoViewRequester(status)) {
        when {
            error != null -> ErrorText(error)
            !LocalEditsEnabled.current -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(KontorIcons.CloudOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Text(
                    "Offline – Änderungen sind erst wieder mit Verbindung möglich.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
