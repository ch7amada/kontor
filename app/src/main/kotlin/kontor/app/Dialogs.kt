package kontor.app

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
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

private val EdgeToEdgeDialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)

/**
 * An alert dialog that spans the screen edge to edge so it stays clear of system bars and the keyboard,
 * scrolling only its [text] area when vertical space runs short.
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
    val screenFocus = LocalFocusManager.current
    DisposableEffect(screenFocus) { onDispose { screenFocus.clearFocus() } }
    Dialog(onDismissRequest, EdgeToEdgeDialogProperties) {
        Box(
            Modifier.fillMaxSize()
                .pointerInput(onDismissRequest) { detectTapGestures { onDismissRequest() } }
                .safeDrawingPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                Modifier.widthIn(min = 280.dp, max = 560.dp).pointerInput(Unit) { detectTapGestures { } },
                shape = AlertDialogDefaults.shape,
                color = AlertDialogDefaults.containerColor,
                tonalElevation = AlertDialogDefaults.TonalElevation,
            ) {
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

/** Shows a dialog-level error under a form and scrolls itself into view when set. */
@Composable
fun DialogStatus(error: String?) {
    val status = remember { BringIntoViewRequester() }
    LaunchedEffect(error) { if (error != null) status.bringIntoView() }
    Box(Modifier.bringIntoViewRequester(status)) {
        if (error != null) ErrorText(error)
    }
}
