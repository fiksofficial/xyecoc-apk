package com.xyecoc.mail.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private fun style(
    size: Int,
    height: Int,
    weight: FontWeight = FontWeight.Normal,
    spacing: Float = 0f,
) =
    TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = height.sp,
        letterSpacing = spacing.sp,
    )

val Typography =
    Typography(
        displaySmall = style(38, 44, FontWeight.Bold, -1.5f),
        headlineLarge = style(32, 38, FontWeight.Bold, -1f),
        headlineMedium = style(26, 32, FontWeight.SemiBold, -0.6f),
        headlineSmall = style(23, 29, FontWeight.SemiBold, -0.4f),
        titleLarge = style(20, 26, FontWeight.SemiBold, -0.3f),
        titleMedium = style(16, 22, FontWeight.SemiBold),
        titleSmall = style(15, 21, FontWeight.SemiBold),
        bodyLarge = style(16, 25),
        bodyMedium = style(14, 21),
        bodySmall = style(12, 18),
        labelLarge = style(14, 20, FontWeight.SemiBold),
        labelMedium = style(12, 16, FontWeight.Medium, 0.3f),
        labelSmall = style(11, 15, FontWeight.Medium, 0.4f),
    )
