package com.example.realmebuds.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.realmebuds.R

/** The bundled dot-matrix face; the display voice of the app. */
val Doto = FontFamily(Font(R.font.doto))

/**
 * Only the styles the app reads are overridden, everything else keeps the
 * Material defaults. Doto carries the display/headline voice; body and label
 * text stay in the default sans (no fontFamily) for legibility at small sizes.
 */
val Typography = Typography(
    displayLarge = TextStyle(fontFamily = Doto, fontSize = 40.sp, lineHeight = 44.sp),
    displayMedium = TextStyle(fontFamily = Doto, fontSize = 32.sp, lineHeight = 36.sp),
    headlineSmall = TextStyle(fontFamily = Doto, fontSize = 20.sp, lineHeight = 24.sp),
    bodyLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    bodySmall = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontSize = 11.sp, lineHeight = 14.sp),
    labelSmall = TextStyle(fontSize = 10.sp, lineHeight = 14.sp)
)
