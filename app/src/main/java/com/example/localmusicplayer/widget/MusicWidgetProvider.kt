package com.example.localmusicplayer.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.RemoteViews
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.localmusicplayer.R
import com.example.localmusicplayer.playback.PlaybackService
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor

class MusicWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        withController(context) { controller ->
            appWidgetIds.forEach { id ->
                updateWidget(context, appWidgetManager, id, controller)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_TOGGLE,
            ACTION_NEXT -> withController(context) { controller ->
                if (intent.action == ACTION_NEXT) {
                    controller.seekToNext()
                } else if (controller.playWhenReady) {
                    controller.pause()
                } else {
                    controller.play()
                }
                refresh(context, controller)
            }
        }
    }

    private fun withController(context: Context, action: (MediaController) -> Unit) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener(
            {
                try {
                    action(future.get())
                } catch (exception: ExecutionException) {
                    Log.e(TAG, "Unable to connect the music widget to playback.", exception)
                } catch (exception: InterruptedException) {
                    Thread.currentThread().interrupt()
                    Log.e(TAG, "Interrupted while connecting the music widget.", exception)
                } finally {
                    MediaController.releaseFuture(future)
                }
            },
            MAIN_EXECUTOR,
        )
    }

    companion object {
        const val ACTION_TOGGLE = "com.example.localmusicplayer.widget.TOGGLE"
        const val ACTION_NEXT = "com.example.localmusicplayer.widget.NEXT"
        private const val TAG = "MusicWidgetProvider"
        private const val REQUEST_TOGGLE = 1
        private const val REQUEST_NEXT = 2
        private val MAIN_HANDLER = Handler(Looper.getMainLooper())
        private val MAIN_EXECUTOR = Executor { command -> MAIN_HANDLER.post(command) }

        fun refresh(context: Context, player: androidx.media3.common.Player) {
            val manager = AppWidgetManager.getInstance(context)
            val provider = ComponentName(context, MusicWidgetProvider::class.java)
            manager.getAppWidgetIds(provider).forEach { id ->
                updateWidget(context, manager, id, player)
            }
        }

        private fun updateWidget(
            context: Context,
            manager: AppWidgetManager,
            appWidgetId: Int,
            player: androidx.media3.common.Player,
        ) {
            val metadata = player.mediaMetadata
            val title = metadata.title?.toString()?.takeIf(String::isNotBlank)
                ?: context.getString(R.string.widget_nothing_playing)
            val artist = metadata.artist?.toString().orEmpty()
            val views = RemoteViews(context.packageName, R.layout.music_widget).apply {
                setTextViewText(R.id.widget_title, title)
                setTextViewText(R.id.widget_artist, artist)
                setTextViewText(
                    R.id.widget_toggle,
                    context.getString(
                        if (player.playWhenReady) R.string.widget_pause else R.string.widget_play,
                    ),
                )
                setOnClickPendingIntent(
                    R.id.widget_toggle,
                    actionIntent(context, ACTION_TOGGLE, REQUEST_TOGGLE),
                )
                setOnClickPendingIntent(
                    R.id.widget_next,
                    actionIntent(context, ACTION_NEXT, REQUEST_NEXT),
                )
            }
            manager.updateAppWidget(appWidgetId, views)
        }

        private fun actionIntent(context: Context, action: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, MusicWidgetProvider::class.java).setAction(action)
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
