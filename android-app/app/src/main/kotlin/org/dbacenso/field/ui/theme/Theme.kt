package org.dbacenso.field.ui.theme

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class FieldThemeController(
    val isNightOled: Boolean,
    val toggle: () -> Unit,
)

val LocalFieldThemeController = staticCompositionLocalOf {
    FieldThemeController(isNightOled = false) {}
}

private val SolarHighContrastScheme = lightColorScheme(
    primary = BrandGuinda,
    onPrimary = Color.White,
    primaryContainer = SolarGuindaContainer,
    onPrimaryContainer = SolarOnGuindaContainer,
    secondary = BrandTeal,
    onSecondary = Color.White,
    secondaryContainer = SolarTealContainer,
    onSecondaryContainer = SolarOnTealContainer,
    tertiary = BrandGold,
    onTertiary = Color(0xFF2B1D00),
    tertiaryContainer = SolarGoldContainer,
    onTertiaryContainer = SolarOnGoldContainer,
    error = FieldCrimson,
    onError = Color.White,
    errorContainer = SolarCrimsonContainer,
    onErrorContainer = SolarOnCrimsonContainer,
    background = SolarBackground,
    onBackground = SolarInk,
    surface = SolarSurface,
    onSurface = SolarInk,
    surfaceVariant = SolarSurfaceVariant,
    onSurfaceVariant = SolarInkMuted,
    outline = SolarOutline,
)

private val OledNightScheme = darkColorScheme(
    primary = OledGuinda,
    onPrimary = Color(0xFF3D060B),
    primaryContainer = OledGuindaContainer,
    onPrimaryContainer = OledOnGuindaContainer,
    secondary = OledTeal,
    onSecondary = Color(0xFF002426),
    secondaryContainer = OledTealContainer,
    onSecondaryContainer = OledOnTealContainer,
    tertiary = OledGold,
    onTertiary = Color(0xFF2B1D00),
    tertiaryContainer = OledGoldContainer,
    onTertiaryContainer = OledOnGoldContainer,
    error = OledCrimson,
    onError = Color(0xFF330800),
    errorContainer = OledCrimsonContainer,
    onErrorContainer = OledOnCrimsonContainer,
    background = OledBackground,
    onBackground = OledInk,
    surface = OledSurface,
    onSurface = OledInk,
    surfaceVariant = OledSurfaceVariant,
    onSurfaceVariant = OledInkMuted,
    outline = OledOutline,
)

private val OutdoorTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.ExtraBold,
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Bold,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Bold,
    ),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun institutionalTopBarColors(): TopAppBarColors {
    val isNight = LocalFieldThemeController.current.isNightOled
    return if (isNight) {
        TopAppBarDefaults.topAppBarColors(
            containerColor = OledSurface,
            titleContentColor = OledInk,
            navigationIconContentColor = OledInk,
            actionIconContentColor = OledGold,
        )
    } else {
        TopAppBarDefaults.topAppBarColors(
            containerColor = BrandBurgundy,
            titleContentColor = Color.White,
            navigationIconContentColor = Color.White,
            actionIconContentColor = Color.White,
        )
    }
}

@Composable
fun InstitutionalTopBarAccent() {
    val isNight = LocalFieldThemeController.current.isNightOled
    HorizontalDivider(
        thickness = 2.dp,
        color = if (isNight) OledGold else BrandGold,
    )
}

@Composable
fun FieldHighContrastTheme(
    isNightOled: Boolean = false,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (isNightOled) OledNightScheme else SolarHighContrastScheme,
        typography = OutdoorTypography,
        content = content,
    )
}

@Composable
fun DbaCensoTheme(
    isNightOled: Boolean = false,
    content: @Composable () -> Unit,
) {
    FieldHighContrastTheme(isNightOled = isNightOled, content = content)
}
