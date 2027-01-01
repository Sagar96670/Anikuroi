package com.example.seasonal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.ui.theme.Appearance
import com.example.ui.theme.BrandFontFamily
import com.example.ui.theme.BrandVaultPurple

/**
 * Restrained, static once-only greeting shown strictly on December 25, 2026.
 * No decorative dots, no promotional messaging, one dismiss action.
 */
@Composable
fun ChristmasGreetingDialog(onDismiss: () -> Unit) {
    val palette = Appearance.palette
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surface,
            border = BorderStroke(0.75.dp, palette.outline)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GiftIllustration(modifier = Modifier.size(48.dp))
                Text(
                    text = "Merry Christmas",
                    fontFamily = BrandFontFamily,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Warm wishes from AniKuroi & SNSR",
                    fontSize = 14.sp,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp, minWidth = 96.dp)
                ) {
                    Text("Close", color = BrandVaultPurple, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                }
            }
        }
    }
}

@Composable
private fun GiftIllustration(modifier: Modifier = Modifier) {
    val boxColor = Color(0xFFB8323F)
    val ribbonColor = Color(0xFFE7C266)
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = 1.6.dp.toPx()

        // Soft circular backdrop
        drawCircle(color = boxColor.copy(alpha = 0.12f), radius = size.minDimension / 2f)

        val bodyLeft = w * 0.24f
        val bodyTop = h * 0.44f
        val bodyW = w * 0.52f
        val bodyH = h * 0.34f
        val lidLeft = w * 0.20f
        val lidTop = h * 0.33f
        val lidW = w * 0.60f
        val lidH = h * 0.13f

        // Gift body & lid
        drawRoundRect(
            color = boxColor,
            topLeft = Offset(bodyLeft, bodyTop),
            size = Size(bodyW, bodyH),
            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
        )
        drawRoundRect(
            color = boxColor,
            topLeft = Offset(lidLeft, lidTop),
            size = Size(lidW, lidH),
            cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx())
        )

        // Vertical ribbon
        val ribbonW = w * 0.10f
        drawRect(
            color = ribbonColor,
            topLeft = Offset((w - ribbonW) / 2f, lidTop),
            size = Size(ribbonW, lidH + bodyH)
        )

        // Restrained bow loops
        val cx = w / 2f
        val bowBaseY = lidTop + 1.dp.toPx()
        val leftLoop = Path().apply {
            moveTo(cx, bowBaseY)
            cubicTo(cx - w * 0.16f, bowBaseY - h * 0.18f, cx - w * 0.22f, bowBaseY - h * 0.02f, cx, bowBaseY)
        }
        val rightLoop = Path().apply {
            moveTo(cx, bowBaseY)
            cubicTo(cx + w * 0.16f, bowBaseY - h * 0.18f, cx + w * 0.22f, bowBaseY - h * 0.02f, cx, bowBaseY)
        }
        drawPath(leftLoop, color = ribbonColor, style = Stroke(width = stroke, cap = StrokeCap.Round))
        drawPath(rightLoop, color = ribbonColor, style = Stroke(width = stroke, cap = StrokeCap.Round))
    }
}
