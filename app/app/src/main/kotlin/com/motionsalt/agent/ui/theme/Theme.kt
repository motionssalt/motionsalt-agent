package com.motionsalt.agent.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motionsalt.agent.data.ThemeChoice

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF28C3B9),
    onPrimary = Color(0xFF002724),
    primaryContainer = Color(0xFF0D4440),
    onPrimaryContainer = Color(0xFFA6F2EC),
    secondary = Color(0xFF8CA3B8),
    onSecondary = Color(0xFF152230),
    secondaryContainer = Color(0xFF1E2936),
    onSecondaryContainer = Color(0xFFD1E0EE),
    background = Color(0xFF0A0E14),
    onBackground = Color(0xFFE7ECF3),
    surface = Color(0xFF10151E),
    onSurface = Color(0xFFE7ECF3),
    surfaceVariant = Color(0xFF18202D),
    onSurfaceVariant = Color(0xFF9AA8BC),
    outline = Color(0xFF2B3648),
    error = Color(0xFFFF7A7A),
    onError = Color(0xFF3E0004),
    errorContainer = Color(0xFF5C151B),
    onErrorContainer = Color(0xFFFFDAD9),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF0E7C75),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFBDF2EE),
    onPrimaryContainer = Color(0xFF002724),
    background = Color(0xFFF6F8FB),
    onBackground = Color(0xFF121822),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF121822),
    surfaceVariant = Color(0xFFE9EEF5),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
)

val MsaMono = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 12.sp,
    lineHeight = 18.sp,
    fontWeight = FontWeight.Normal,
)

private val MsaShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
)

private val MsaTypography = Typography(
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun MsaTheme(
    choice: ThemeChoice = ThemeChoice.Dark,
    content: @Composable () -> Unit,
) {
    val dark = when (choice) {
        ThemeChoice.Dark -> true
        ThemeChoice.Light -> false
        ThemeChoice.System -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (dark) DarkScheme else LightScheme,
        shapes = MsaShapes,
        typography = MsaTypography,
        content = content,
    )
}
