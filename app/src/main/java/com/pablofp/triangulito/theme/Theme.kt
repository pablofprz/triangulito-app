package com.pablofp.triangulito.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

/**
 * One scheme, always. No light variant and no dynamic colour.
 *
 * Dynamic colour takes its palette from the user's wallpaper, which is a good default for an
 * app that wants to blend into the phone and a bad one for this: the app is going to be
 * handed to people along with the robot, so what they see has to be the robot's own colours
 * and the same on every phone. It was also why the thing looked lilac on this phone and
 * nobody had chosen lilac.
 */
private val Scheme = darkColorScheme(
    // Yellow is reserved for the action the screen is about. If two buttons are yellow, one
    // of them is lying.
    primary = Yellow,
    onPrimary = Black,
    primaryContainer = YellowDeep,
    onPrimaryContainer = Black,

    secondary = White,
    onSecondary = Black,
    secondaryContainer = Slate,
    onSecondaryContainer = White,

    tertiary = Yellow,
    onTertiary = Black,

    // Red is only ever "stop" or "this went wrong", never decoration.
    error = Red,
    onError = White,
    errorContainer = RedDeep,
    onErrorContainer = White,

    background = Black,
    onBackground = White,
    surface = Coal,
    onSurface = White,
    surfaceVariant = Slate,
    onSurfaceVariant = Ash,
    outline = Edge,
    outlineVariant = Edge,
)

@Composable
fun TriangulitoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = Typography, content = content)
}
