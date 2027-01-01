package com.example.music

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.seasonal.SeasonalBrandLogo
import com.example.ui.theme.Appearance
import com.example.ui.theme.CineHaptics
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

enum class EntertainmentMode(val id: String, val label: String) {
    CINEMA("cinema", "AniKuroi"),
    MUSIC("music", "AniKuroi Music");

    fun toggled(): EntertainmentMode = if (this == CINEMA) MUSIC else CINEMA

    companion object {
        fun fromId(id: String?): EntertainmentMode =
            entries.firstOrNull { it.id == id } ?: CINEMA
    }
}

object EntertainmentModeStore {
    private const val PREFS_NAME = "cinevault_mode_prefs"
    private const val KEY_MODE = "entertainment_mode"

    private var prefs: SharedPreferences? = null

    var current by mutableStateOf(EntertainmentMode.CINEMA)
        private set

    fun initialize(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        current = EntertainmentMode.fromId(p.getString(KEY_MODE, EntertainmentMode.CINEMA.id))
    }

    fun setMode(context: Context, mode: EntertainmentMode) {
        if (current == mode) return
        current = mode
        val p = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .also { prefs = it }
        p.edit().putString(KEY_MODE, mode.id).apply()
    }

    fun toggle(context: Context) {
        setMode(context, current.toggled())
    }
}

/**
 * Issue 35 header wordmark + compact visible two-way segmented switch (`[Movie | Music]`).
 * - Movie is ALWAYS left; Music is ALWAYS right.
 * - Uses the AniKuroi / CineMusic wordmarks.
 * - Active segment highlighted with the user's selected accent; restrained transition
 *   that becomes static when animations are disabled.
 */
@Composable
fun ModeHeaderWithSwapPill(
    mode: EntertainmentMode,
    onSelectMode: (EntertainmentMode) -> Unit,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 21.sp,
    compactPill: Boolean = false
) {
    val view = LocalView.current
    val pillShape = if (Appearance.isLegacy) RoundedCornerShape(8.dp) else CircleShape
    val segShape = if (Appearance.isLegacy) RoundedCornerShape(6.dp) else CircleShape
    val palette = Appearance.palette
    val animate = Appearance.animationsEnabled

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (mode == EntertainmentMode.CINEMA) {
            SeasonalBrandLogo(fontSize = fontSize)
        } else {
            Text(
                text = "AniKuroi",
                color = TextPrimary,
                fontSize = fontSize,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.6).sp,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(if (compactPill) 6.dp else 8.dp))
        Row(
            modifier = Modifier
                .selectableGroup()
                .clip(pillShape)
                .background(palette.surfaceElevated.copy(alpha = if (Appearance.isMinimal || Appearance.isLegacy) 1f else 0.72f))
                .border(0.75.dp, palette.outline.copy(alpha = 0.65f), pillShape)
                .padding(2.dp)
                .testTag("mode_swap_pill"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(
                Triple(EntertainmentMode.CINEMA, "Movie", Icons.Filled.Videocam),
                Triple(EntertainmentMode.MUSIC, "Music", Icons.Filled.MusicNote)
            ).forEach { (segMode, label, icon) ->
                val active = mode == segMode
                val bg by animateColorAsState(
                    targetValue = if (active) Appearance.accent else palette.surfaceElevated.copy(alpha = 0f),
                    animationSpec = if (animate) tween(180) else tween(0),
                    label = "mode_seg_bg_${segMode.id}"
                )
                val fg by animateColorAsState(
                    targetValue = if (active) Appearance.onAccent else TextSecondary,
                    animationSpec = if (animate) tween(180) else tween(0),
                    label = "mode_seg_fg_${segMode.id}"
                )
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 32.dp, minWidth = if (compactPill) 34.dp else 0.dp)
                        .clip(segShape)
                        .background(bg)
                        .clickable(role = Role.Tab) {
                            if (!active) {
                                if (Appearance.hapticsEnabled) CineHaptics.tick(view)
                                onSelectMode(segMode)
                            }
                        }
                        .semantics {
                            selected = active
                            contentDescription = "$label mode"
                        }
                        .padding(horizontal = if (compactPill) 7.dp else 9.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (compactPill) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = fg,
                            modifier = Modifier.size(15.dp)
                        )
                    } else {
                        Text(
                            text = label,
                            color = fg,
                            fontSize = 11.5.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
