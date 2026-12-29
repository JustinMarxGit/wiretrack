package io.github.justinmarxgit.wiretrack.ui

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/*
 * WireTrack's own versions of a few Material controls, with the same names and parameters. A screen gets these by NOT
 * importing the Material one. They exist because Material's are pill-shaped buttons, small floating dialogs in the
 * middle of the screen and list rows without lines; here corners follow the person's look, dialogs sit at the bottom
 * where the thumb is, and rows are separated by a hairline like on the desktop.
 */

@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.Button(onClick, modifier.heightIn(min = 48.dp), enabled, shape = MaterialTheme.shapes.medium, content = content)

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.OutlinedButton(onClick, modifier.heightIn(min = 48.dp), enabled, shape = MaterialTheme.shapes.medium,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline), content = content)

@Composable
fun ExtendedFloatingActionButton(onClick: () -> Unit, icon: @Composable () -> Unit, text: @Composable () -> Unit,
                                 modifier: Modifier = Modifier) =
    // The version with its own row: Material's text-and-icon one hides the words from screen readers
    androidx.compose.material3.ExtendedFloatingActionButton(onClick = onClick, modifier = modifier, shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
        icon(); Spacer(Modifier.width(10.dp)); text()
    }

/** How far list rows keep from the sides: nothing inside a page or dialog (those have their own margin). */
val LocalRowInset = compositionLocalOf { 0.dp }

/** One row of a list, with a hairline under it. */
@Composable
fun ListItem(headlineContent: @Composable () -> Unit, modifier: Modifier = Modifier, supportingContent: (@Composable () -> Unit)? = null,
             leadingContent: (@Composable () -> Unit)? = null, trailingContent: (@Composable () -> Unit)? = null,
             inset: Dp = LocalRowInset.current) {
    Column(Modifier.fillMaxWidth().then(modifier)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = inset, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (leadingContent != null) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) { leadingContent() }
                Spacer(Modifier.width(16.dp))
            }
            Column(Modifier.weight(1f)) {
                ProvideTextStyle(MaterialTheme.typography.bodyLarge) { headlineContent() }
                if (supportingContent != null) CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) { supportingContent() }
                }
            }
            if (trailingContent != null) {
                Spacer(Modifier.width(12.dp))
                ProvideTextStyle(MaterialTheme.typography.bodyMedium) { trailingContent() }
            }
        }
        HorizontalDivider(Modifier.padding(start = inset))
    }
}

/** The main button of a dialog: filled, so it's plain which one saves. */
@Composable
fun MainButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    Button(onClick, modifier.widthIn(min = 96.dp), enabled, content)

/**
 * A dialog as a sheet at the bottom, as wide as the phone: the fields get the whole width, and the buttons are by the
 * thumb and stay above the keyboard. Tapping beside it only closes it when nothing can be lost ([keepOpen] is the rule).
 */
@Composable
fun AlertDialog(onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit, modifier: Modifier = Modifier,
                dismissButton: (@Composable () -> Unit)? = null, title: (@Composable () -> Unit)? = null,
                text: (@Composable () -> Unit)? = null, properties: DialogProperties = DialogProperties()) {
    Dialog(onDismissRequest, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        dismissOnBackPress = properties.dismissOnBackPress, dismissOnClickOutside = false)) {
        SheetWindow(MaterialTheme.colorScheme.surface.luminance() > 0.5f)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            val outside = remember { MutableInteractionSource() }
            Box(Modifier.fillMaxSize().clickable(outside, null, enabled = properties.dismissOnClickOutside, onClick = onDismissRequest))
            val corner = MaterialTheme.shapes.large.topStart
            Surface(modifier.statusBarsPadding().padding(top = 24.dp).widthIn(max = 600.dp).fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, null, enabled = false) {}
                .semantics { paneTitle = "Dialog" },
                shape = MaterialTheme.shapes.large.copy(topStart = corner, topEnd = corner, bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)),
                color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.navigationBarsPadding().imePadding().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 12.dp)) {
                    CompositionLocalProvider(LocalRowInset provides 0.dp) {
                        if (title != null) ProvideTextStyle(MaterialTheme.typography.titleLarge) {
                            Box(Modifier.padding(bottom = 12.dp)) { title() }
                        }
                        if (text != null) ProvideTextStyle(MaterialTheme.typography.bodyLarge) {
                            Box(Modifier.weight(1f, fill = false).fillMaxWidth()) { text() }
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            dismissButton?.invoke()
                            confirmButton()
                        }
                    }
                }
            }
        }
    }
}

/** The phone's own buttons under a dialog sheet: on the sheet's colour, not on a black strip. */
@Suppress("DEPRECATION")
@Composable
private fun SheetWindow(light: Boolean) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    SideEffect {
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = light
    }
}
