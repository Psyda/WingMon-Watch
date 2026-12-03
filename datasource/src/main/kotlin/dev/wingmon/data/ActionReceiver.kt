package dev.wingmon.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** Handles taps on the face's cards, the once-a-minute sync check, and the links of the [LiveLine]. */
class ActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                when (intent.action) {
                    FOLLOW -> LiveLine.follow(app)
                    // Quiet check: only touch the face when the PC has something new.
                    TICK -> refresh(app)
                    TOGGLE -> toggle(app)
                    SWITCH -> {
                        WatchRepository.cached(app)?.let { WatchRepository.switchPlayer(app, it) }
                        WatchRepository.updateFace(app)
                        refresh(app)
                    }
                    else -> refresh(app)
                }
                // Whatever brought us here, the watch is in use: stay on the line with the PC.
                if (intent.action != FOLLOW) LiveLine.start(app)
            } finally {
                pending.finish()
            }
        }
    }

    /**
     * Play/pause. The press goes to the PC straight away and the button flips at
     * once; the PC's answer then confirms it (or puts the button back).
     */
    private suspend fun toggle(app: Context) {
        // One press at a time: presses made while one is still on its way would
        // otherwise queue up and replay as play, pause, play...
        if (!toggling.compareAndSet(false, true)) return
        try {
            val snapshot = WatchRepository.cached(app) ?: WatchRepository.current(app, force = true) ?: return
            val player = WatchRepository.selectedPlayer(app, snapshot) ?: return
            WatchRepository.stayOn(app, player)
            WatchRepository.showToggled(app, player)
            WatchRepository.updateFace(app)
            if (WatchRepository.togglePlayback(app, player.id)) {
                // The player takes a moment to report its new state: wait for the PC to see it.
                if (!WatchRepository.sync(app, waitSeconds = 3)) WatchRepository.sync(app, force = true)
            } else {
                WatchRepository.showToggled(app, player) // it never reached the PC: put the button back
            }
            WatchRepository.updateFace(app)
        } finally {
            toggling.set(false)
        }
    }

    /** Sync now, and redraw the face if the PC had something new. */
    private suspend fun refresh(app: Context) {
        if (WatchRepository.sync(app, force = true)) WatchRepository.updateFace(app)
    }

    companion object {
        const val REFRESH = "dev.wingmon.data.REFRESH"
        const val TOGGLE = "dev.wingmon.data.TOGGLE"
        const val SWITCH = "dev.wingmon.data.SWITCH"
        const val TICK = "dev.wingmon.data.TICK"
        const val FOLLOW = "dev.wingmon.data.FOLLOW"

        private val toggling = AtomicBoolean(false)

        fun tap(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, ActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
