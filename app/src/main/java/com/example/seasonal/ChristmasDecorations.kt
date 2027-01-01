package com.example.seasonal

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import com.example.ui.theme.TextPrimary

/**
 * Seasonal brand wordmark hook.
 *
 * Uses the AniKuroi wordmark.
 */
@Composable
fun SeasonalBrandLogo(
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 26.sp
) {
    Text(
        text = "AniKuroi",
        modifier = modifier,
        color = TextPrimary,
        fontSize = fontSize,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.6).sp,
        maxLines = 1
    )
}
