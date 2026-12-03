package dev.wingmon.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the face current while the watch is being looked at.
 *
 * The once-a-minute check alone means a change on the PC (a new theme, a song
 * paused there) can take a minute or two to show. So while the screen is on,
 * the watch keeps one request open with the PC, which answers the moment
 * something changes; the face then redraws within a second.
 *
 * It is a chain of short links rather than one long-running job, because
 * Android freezes an app like this one a few seconds after it stops handling
 * a broadcast. Each link is one broadcast to [ActionReceiver]: it holds a
 * request for a few seconds, then sends the next link. The chain ends when the
 * screen goes off or the PC cannot be reached, and starts again on the next
 * tap, the next minute check, or the moment the watch wakes.
 */
object LiveLine {
    private const val TAG = "WingMon"
    private const val HOLD_SECONDS = 6 // how long the PC may hold one request
    private const val LINK_LIMIT_MS = 9_000L // a link must end well inside the time Android allows a broadcast
    private const val WAKE_DELAY_MS = 2_000L
    private const val WAKE_DELAY_MAX_MS = 8_000L // kept short: Android may deliver an alarm late by most of its delay

    private val busy = AtomicBoolean(false)

    @Volatile
    private var wakeDelay = WAKE_DELAY_MS

    private fun link(context: Context) = Intent(context, ActionReceiver::class.java).setAction(ActionReceiver.FOLLOW)

    /** Starts the chain if it is not already running. Safe to call as often as you like. */
    fun start(context: Context) {
        if (!busy.get()) context.sendBroadcast(link(context))
    }

    /** One link of the chain. Called by [ActionReceiver] for a FOLLOW broadcast. */
    suspend fun follow(app: Context) {
        if (!busy.compareAndSet(false, true)) return // a link is already holding the line
        var next = false
        try {
            val power = app.getSystemService(PowerManager::class.java)
            if (!power.isInteractive) {
                resumeOnWake(app)
                return
            }
            wakeDelay = WAKE_DELAY_MS
            val changed = withTimeoutOrNull(LINK_LIMIT_MS) { WatchRepository.sync(app, waitSeconds = HOLD_SECONDS) }
            if (changed == true) WatchRepository.updateFace(app)
            when {
                // No answer: leave it to the minute check, so an unreachable PC costs one try a minute, not a stream of them.
                changed == null || WatchRepository.lastSyncFailed -> Log.i(TAG, "Live line down: no answer from the PC")
                power.isInteractive -> next = true
                else -> resumeOnWake(app)
            }
        } finally {
            busy.set(false)
        }
        if (next) app.sendBroadcast(link(app))
    }

    /**
     * Picks the chain up again when the watch wakes. The alarm does not wake the
     * watch itself: it waits while the watch sleeps and goes off the moment
     * something else (a raised wrist, a touch) wakes it. If it goes off while
     * the screen is still off (the watch is awake inside for some other reason:
     * charging, a workout), it is set again, a little further out each time, so
     * waking the screen is then noticed within a few seconds rather than at once.
     */
    private fun resumeOnWake(app: Context) {
        val alarm = PendingIntent.getBroadcast(app, 2, link(app), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        app.getSystemService(AlarmManager::class.java).set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + wakeDelay, alarm)
        wakeDelay = (wakeDelay * 2).coerceAtMost(WAKE_DELAY_MAX_MS)
    }
}
