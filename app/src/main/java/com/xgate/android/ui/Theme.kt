package com.xgate.android.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.xgate.android.R

object ObsidianColors {
    val BgCanvas = Color(0xFF0A0B0E)
    val BgSidebar = Color(0xFF0C0D11)
    val BgCard = Color(0xFF12141A)
    val BgElevated = Color(0xFF181B22)
    val BgSelected = Color(0xFF1C2624)

    // Subtle OLED hairline borders (0.5.dp at ~5% white avoids harsh 3px wireframe boxes on high-DPI phones)
    val BorderSubtle = Color(0x0EFFFFFF)
    val BorderHover = Color(0x1CFFFFFF)
    val BorderActive = Color(0x3D10A86E)

    val TextPrimary = Color(0xFFEEECE6)
    val TextSecondary = Color(0xFF9AA0AC)
    val TextMuted = Color(0xFF666C78)

    val AccentTeal = Color(0xFF10A86E)
    val AccentIndigo = Color(0xFF6366F1)
    val StatusGreen = Color(0xFF10A86E)
    val StatusAmber = Color(0xFFF59E0B)
    val StatusRed = Color(0xFFB02E3E)
    val ChampagneGold = Color(0xFFE6C87A)
}

val FontDisplay = FontFamily(
    Font(R.font.space_grotesk_medium, FontWeight.Medium),
    Font(R.font.space_grotesk_bold, FontWeight.Bold)
)

val FontUi = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold)
)

val FontMono = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
    Font(R.font.jetbrains_mono_semibold, FontWeight.SemiBold)
)

private val DarkScheme = darkColorScheme(
    primary = ObsidianColors.AccentTeal,
    onPrimary = Color(0xFF04140E),
    secondary = ObsidianColors.AccentIndigo,
    background = ObsidianColors.BgCanvas,
    surface = ObsidianColors.BgCard,
    surfaceVariant = ObsidianColors.BgElevated,
    onBackground = ObsidianColors.TextPrimary,
    onSurface = ObsidianColors.TextPrimary,
    onSurfaceVariant = ObsidianColors.TextSecondary,
    error = ObsidianColors.StatusRed
)

private val ObsidianTypography = Typography(
    headlineMedium = TextStyle(fontFamily = FontDisplay, fontWeight = FontWeight.Bold, fontSize = 24.sp),
    titleLarge = TextStyle(fontFamily = FontDisplay, fontWeight = FontWeight.Bold, fontSize = 19.sp),
    titleMedium = TextStyle(fontFamily = FontUi, fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
    bodyMedium = TextStyle(fontFamily = FontUi, fontWeight = FontWeight.Normal, fontSize = 13.5.sp),
    bodySmall = TextStyle(fontFamily = FontUi, fontWeight = FontWeight.Normal, fontSize = 12.sp),
    labelSmall = TextStyle(fontFamily = FontMono, fontWeight = FontWeight.Medium, fontSize = 11.sp)
)

@Composable
fun XGateTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        typography = ObsidianTypography,
        content = content
    )
}
