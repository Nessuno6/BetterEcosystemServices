package com.deangelis.notificationsync.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// One UI leans on bold headers and slightly larger, tighter body text.
// Default family resolves to SamsungOne on Galaxy devices and Roboto/Google Sans elsewhere.
private val Base = TextStyle(fontFamily = FontFamily.Default, letterSpacing = 0.sp)

val Typography = Typography(
    displaySmall = Base.copy(fontSize = 36.sp, lineHeight = 42.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = Base.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold),
    titleMedium = Base.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodyLarge = Base.copy(fontSize = 17.sp, lineHeight = 22.sp),
    bodyMedium = Base.copy(fontSize = 14.sp, lineHeight = 19.sp),
    bodySmall = Base.copy(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = Base.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold),
    labelMedium = Base.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold),
)
