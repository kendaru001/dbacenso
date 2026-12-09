package org.dbacenso.field.ui.theme

import androidx.compose.ui.graphics.Color

// Identidad institucional Guinda + Gris Pantone 424 + Acentos armónicos cálidos/fríos
val BrandGuinda = Color(0xFFB3282D)       // Pantone 1805 C · RGB(179, 40, 45)
val BrandBurgundy = Color(0xFF6D1A2E)     // Borgoña profundo (cabeceras e insignias)
val BrandRuby = Color(0xFF9B111E)         // Rojo rubí
val BrandPlum = Color(0xFF5E2A5A)         // Ciruela
val BrandGold = Color(0xFFD4A017)         // Mostaza / Oro institucional
val BrandTeal = Color(0xFF00757A)         // Verde azulado técnico
val NeutralPantone424 = Color(0xFF808285) // Pantone 424 · RGB(128, 130, 133)

// Tokens semánticos GIS (separados del Guinda de marca para lectura inmediata en campo)
val FieldEmerald = Color(0xFF00704A)      // En ruta / Sincronizado / Perros
val FieldCrimson = Color(0xFFD92D20)      // Fuera de polígono / Alerta crítica
val FieldAmber = Color(0xFFD4A017)        // Pendiente / Precisión baja / Pin a distancia
val FieldCobalt = BrandTeal               // Gatos / Polígonos urbanos / Secundario

// Aliases de compatibilidad
val FieldGreen = FieldEmerald
val FieldRed = FieldCrimson
val FieldBlue = FieldCobalt

// Modo Día (Solar - Alto Contraste Marfil Cálido)
val SolarBackground = Color(0xFFF7F5F4)
val SolarSurface = Color(0xFFFFFFFF)
val SolarSurfaceVariant = Color(0xFFECE9E8)
val SolarInk = Color(0xFF1C191A)
val SolarInkMuted = Color(0xFF55575A)
val SolarOutline = NeutralPantone424
val SolarGuindaContainer = Color(0xFFFBE4E5)
val SolarOnGuindaContainer = Color(0xFF5B1018)
val SolarTealContainer = Color(0xFFD4F0F1)
val SolarOnTealContainer = Color(0xFF00383B)
val SolarGoldContainer = Color(0xFFFDF2D0)
val SolarOnGoldContainer = Color(0xFF4F3700)
val SolarCrimsonContainer = Color(0xFFFFE5E3)
val SolarOnCrimsonContainer = Color(0xFF631008)

// Modo Nocturno (OLED)
val OledBackground = Color(0xFF000000)
val OledSurface = Color(0xFF120E10)
val OledSurfaceVariant = Color(0xFF1E171A)
val OledInk = Color(0xFFFAF8F8)
val OledInkMuted = Color(0xFFC2BEC0)
val OledOutline = Color(0xFF7D787B)
val OledGuinda = Color(0xFFE35D63)
val OledTeal = Color(0xFF38B2AC)
val OledGold = Color(0xFFE9B93B)
val OledCrimson = Color(0xFFFF5630)
val OledGuindaContainer = Color(0xFF4B1218)
val OledOnGuindaContainer = Color(0xFFFFD9DC)
val OledTealContainer = Color(0xFF0B373A)
val OledOnTealContainer = Color(0xFFC5F4F6)
val OledGoldContainer = Color(0xFF3E2D00)
val OledOnGoldContainer = Color(0xFFFFECB3)
val OledCrimsonContainer = Color(0xFF4D1009)
val OledOnCrimsonContainer = Color(0xFFFFD0CB)
