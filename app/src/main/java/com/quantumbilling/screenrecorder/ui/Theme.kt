package com.quantumbilling.screenrecorder.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BrandRed = Color(0xFFE53935)
val BrandNavy = Color(0xFF1B2A4A)
val BrandGold = Color(0xFFF5B942)

private val Light = lightColorScheme(
    primary = BrandRed,
    onPrimary = Color.White,
    secondary = BrandNavy,
    onSecondary = Color.White,
    tertiary = BrandGold,
    background = Color(0xFFF6F7FB),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE9ECF4),
    secondaryContainer = Color(0xFFDDE3F3),
    onSecondaryContainer = BrandNavy,
)

private val Dark = darkColorScheme(
    primary = Color(0xFFFF6659),
    onPrimary = Color.White,
    secondary = Color(0xFFB8C6E8),
    tertiary = BrandGold,
    background = Color(0xFF0E1424),
    surface = Color(0xFF151D31),
    surfaceVariant = Color(0xFF222C45),
    secondaryContainer = Color(0xFF2A3654),
    onSecondaryContainer = Color(0xFFDDE3F3),
)

@Composable
fun QRecTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
