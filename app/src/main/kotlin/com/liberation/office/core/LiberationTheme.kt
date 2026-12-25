package com.liberation.office.core

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object LiberationColors {
    val SlateBg = Color(0xFF0B1120)
    val SlateSurface = Color(0xFF111827)
    val SlateCard = Color(0xFF1E293B)
    val SlateBorder = Color(0xFF334155)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)

    val TabulatorAccent = Color(0xFF22C55E)
    val WorderAccent = Color(0xFF3B82F6)
    val PresenterAccent = Color(0xFFF97316)
    val SuiteCyan = Color(0xFF38BDF8)
}

private val LiberationColorScheme = darkColorScheme(
    primary = LiberationColors.SuiteCyan,
    onPrimary = Color(0xFF082F49),
    secondary = LiberationColors.TabulatorAccent,
    tertiary = LiberationColors.PresenterAccent,
    background = LiberationColors.SlateBg,
    surface = LiberationColors.SlateSurface,
    surfaceVariant = LiberationColors.SlateCard,
    onBackground = LiberationColors.TextPrimary,
    onSurface = LiberationColors.TextPrimary,
    onSurfaceVariant = LiberationColors.TextSecondary,
    outline = LiberationColors.SlateBorder
)

@Composable
fun LiberationTheme(
    accentColor: Color = LiberationColors.SuiteCyan,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = LiberationColorScheme.copy(primary = accentColor),
        content = content
    )
}
