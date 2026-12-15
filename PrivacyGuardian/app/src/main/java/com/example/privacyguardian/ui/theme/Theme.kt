package com.example.privacyguardian.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.RiskCategory

private val LightColors = lightColorScheme(
    primary = Navy800,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5E4F5),
    onPrimaryContainer = Navy900,
    secondary = Signal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFF5E6),
    onSecondaryContainer = Color(0xFF00382A),
    background = Slate50,
    onBackground = Ink900,
    surface = Color.White,
    onSurface = Ink900,
    surfaceVariant = Slate100,
    onSurfaceVariant = Slate600,
    error = RiskCritical
)

private val DarkColors = darkColorScheme(
    primary = SignalBright,
    onPrimary = Color(0xFF00382A),
    primaryContainer = Navy700,
    onPrimaryContainer = Color(0xFFD5E4F5),
    secondary = SignalBright,
    onSecondary = Color(0xFF00382A),
    secondaryContainer = Color(0xFF0E4D3C),
    onSecondaryContainer = Color(0xFFCFF5E6),
    background = Ink900,
    onBackground = Color(0xFFE3E8EE),
    surface = Ink800,
    onSurface = Color(0xFFE3E8EE),
    surfaceVariant = Ink700,
    onSurfaceVariant = Color(0xFFA9B5C2),
    error = Color(0xFFFF8A80)
)

private val AppTypography = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp)
    )
}

@Composable
fun PrivacyGuardianTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = AppTypography,
        content = content
    )
}

fun RiskCategory.color(): Color = when (this) {
    RiskCategory.LOW -> RiskLow
    RiskCategory.MEDIUM -> RiskMedium
    RiskCategory.HIGH -> RiskHigh
    RiskCategory.CRITICAL -> RiskCritical
}

fun RiskCategory.label(): String = when (this) {
    RiskCategory.LOW -> "Low"
    RiskCategory.MEDIUM -> "Medium"
    RiskCategory.HIGH -> "High"
    RiskCategory.CRITICAL -> "Critical"
}

fun AlertSeverity.color(): Color = when (this) {
    AlertSeverity.INFO -> SeverityInfo
    AlertSeverity.LOW -> RiskLow
    AlertSeverity.MEDIUM -> RiskMedium
    AlertSeverity.HIGH -> RiskHigh
    AlertSeverity.CRITICAL -> RiskCritical
}
