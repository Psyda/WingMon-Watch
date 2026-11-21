package dev.wingmon.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Pairs the watch with a PC. Setup sends this over adb:
 *
 *   adb shell am broadcast -n dev.wingmon.data/.PairReceiver -a dev.wingmon.data.PAIR \
 *       --es servers "http://<pc address>:8765" --es token "<token from the PC's data/watch.json>"
 *
 * The manifest only lets senders holding the DUMP permission reach it, which
 * means adb and the system, not other apps on the watch.
 */
class PairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val servers = intent.getStringExtra("servers").orEmpty()
        val token = intent.getStringExtra("token").orEmpty()
        if (servers.isBlank() || token.isBlank()) {
            resultData = "missing servers or token"
            return
        }
        val app = context.applicationContext
        WatchRepository.pair(app, servers, token)
        Log.i("WingMon", "Paired")
        resultData = "paired"
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                WatchRepository.sync(app, force = true)
                WatchRepository.updateFace(app)
            } finally {
                pending.finish()
            }
        }
    }
}
