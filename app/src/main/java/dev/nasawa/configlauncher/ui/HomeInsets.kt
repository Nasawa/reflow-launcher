package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable

/**
 * #454 (Archimedes): the insets home draws inside, without the on-screen keyboard. `safeDrawing` includes the IME, and
 * the page grid is measured inside it, so an open keyboard (the widget picker's search, say) shrank the cells and a widget
 * picked, resized or size-checked meanwhile was sized against a window that was not the real one. The grid metrics
 * ignore the IME; the picker and the app drawer, which do need to make room for it, keep `safeDrawing`.
 */
internal val homeDrawingInsets: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.tappableElement)
