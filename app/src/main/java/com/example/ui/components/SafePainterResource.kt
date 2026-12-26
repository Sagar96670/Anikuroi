package com.example.ui.components

import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.VectorDrawable
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import com.example.R

/**
 * Loads only drawable types supported by Compose's painterResource.
 *
 * Adaptive icons, layer-lists, selectors, shapes and animated drawables are
 * replaced with the bundled raster launcher image before painterResource is
 * invoked, preventing unsupported XML drawable types from crashing composition.
 */
@Composable
fun safePainterResource(
    @DrawableRes id: Int,
    @DrawableRes fallbackId: Int = R.drawable.ic_launcher
): Painter {
    val context = LocalContext.current
    val safeResourceId = remember(context, id, fallbackId) {
        runCatching {
            val drawable = context.resources.getDrawable(id, context.theme)
            if (drawable is VectorDrawable || drawable is BitmapDrawable) {
                id
            } else {
                fallbackId
            }
        }.getOrDefault(fallbackId)
    }
    return painterResource(id = safeResourceId)
}
