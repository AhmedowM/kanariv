package com.kanariv.app.widgets

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.kanariv.app.KanarivBridge
import com.kanariv.app.MainActivity
import com.kanariv.app.data.KanarivStateBus

private val KEY_CMD = ActionParameters.Key<String>("cmd")

class KanarivWidgetActionCallback : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val cmd = parameters[KEY_CMD] ?: return
        if (!KanarivBridge.isDaemonRunning()) return
        val json = when (cmd) {
            "prev" -> """{"type":"Prev"}"""
            "next" -> """{"type":"Next"}"""
            "toggle" -> {
                if (KanarivStateBus.state.value.isPlaying) """{"type":"Pause"}"""
                else """{"type":"Play"}"""
            }
            else -> return
        }
        runCatching { KanarivBridge.dispatchJson(json) }
    }
}

class KanarivCompactWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = KanarivStateBus.state.value
        provideContent {
            GlanceTheme {
                WidgetCard(
                    title = snap.title.ifBlank { "Kanariv" },
                    subtitle = snap.artist.ifBlank { "Tap to open player" },
                    isPlaying = snap.isPlaying,
                    compact = true,
                )
            }
        }
    }
}

class KanarivFullWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = KanarivStateBus.state.value
        provideContent {
            GlanceTheme {
                WidgetCard(
                    title = snap.title.ifBlank { "Kanariv" },
                    subtitle = listOf(snap.artist, snap.album).filter { it.isNotBlank() }.joinToString(" · ")
                        .ifBlank { "Ready to play" },
                    isPlaying = snap.isPlaying,
                    compact = false,
                )
            }
        }
    }
}

class KanarivLyricsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = KanarivStateBus.state.value
        provideContent {
            GlanceTheme {
                Column(
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .cornerRadius(20.dp)
                        .background(GlanceTheme.colors.surface)
                        .clickable(actionStartActivity<MainActivity>())
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = snap.title.ifBlank { "Kanariv Lyrics" },
                        style = TextStyle(
                            color = GlanceTheme.colors.primary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                    Spacer(GlanceModifier.height(4.dp))
                    Text(
                        text = if (snap.isPlaying) {
                            snap.artist.ifBlank { "Synced lyrics active" }
                        } else {
                            "Start playback to view synced lyrics"
                        },
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        maxLines = 3,
                    )
                }
            }
        }
    }
}

@Composable
private fun WidgetCard(
    title: String,
    subtitle: String,
    isPlaying: Boolean,
    compact: Boolean,
) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(20.dp)
            .background(GlanceTheme.colors.surface)
            .clickable(actionStartActivity<MainActivity>())
            .padding(horizontal = 14.dp, vertical = if (compact) 10.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = if (compact) 14.sp else 16.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        Text(
            text = subtitle,
            style = TextStyle(
                color = GlanceTheme.colors.onSurfaceVariant,
                fontSize = 12.sp,
            ),
            maxLines = 1,
        )
        Spacer(GlanceModifier.height(if (compact) 6.dp else 12.dp))
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            WidgetControlPill("⏮", "prev")
            Spacer(GlanceModifier.width(10.dp))
            WidgetControlPill(if (isPlaying) "⏸" else "▶", "toggle")
            Spacer(GlanceModifier.width(10.dp))
            WidgetControlPill("⏭", "next")
        }
    }
}

@Composable
private fun WidgetControlPill(label: String, cmd: String) {
    Text(
        text = label,
        style = TextStyle(
            color = GlanceTheme.colors.primary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
        ),
        modifier = GlanceModifier
            .cornerRadius(12.dp)
            .background(GlanceTheme.colors.secondaryContainer)
            .clickable(
                actionRunCallback<KanarivWidgetActionCallback>(
                    actionParametersOf(KEY_CMD to cmd),
                ),
            )
            .padding(horizontal = 14.dp, vertical = 6.dp),
    )
}

class KanarivCompactWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = KanarivCompactWidget()
}

class KanarivFullWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = KanarivFullWidget()
}

class KanarivLyricsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = KanarivLyricsWidget()
}
