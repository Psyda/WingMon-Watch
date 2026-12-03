package dev.wingmon.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * [handoff] is where playback can be moved to: "phone", "pc", or "" when it cannot (only Spotify can).
 * [open] is a link that brings the same thing up on a phone, or "" when there is none.
 */
data class Player(
    val id: String,
    val app: String,
    val title: String,
    val artist: String,
    val playing: Boolean,
    val handoff: String,
    val open: String,
)

data class Event(val title: String, val date: String, val start: String)

/** The display's current theme: the same colors its themes.css uses. */
data class Theme(
    val index: Int,
    val bg: Int,
    val card: Int,
    val border: Int,
    val line: Int,
    val text: Int,
    val muted: Int,
    val accent: Int,
    val onAccent: Int,
    val ok: Int,
    val warn: Int,
    val radius: Float,
    val font: String, // "sans", "mono" or "serif"
) {
    companion object {
        /** The display's default theme, used until the PC has been reached. */
        val EMBER = Theme(
            0, 0xFF0E1013.toInt(), 0xFF181B20.toInt(), 0, 0xFF2A2F37.toInt(), 0xFFEEF0F3.toInt(), 0xFF8B93A1.toInt(),
            0xFFE8A15B.toInt(), 0xFF0E1013.toInt(), 0xFF7FD1A6.toInt(), 0xFFF0C35E.toInt(), 10f, "sans",
        )

        fun fromJson(o: JSONObject): Theme {
            fun color(name: String) = Color.parseColor(o.getString(name))
            return Theme(
                o.getInt("index"), color("bg"), color("card"), color("border"), color("line"), color("text"),
                color("muted"), color("accent"), color("onAccent"), color("ok"), color("warn"),
                o.optDouble("radius", 10.0).toFloat(), o.optString("font", "sans"),
            )
        }
    }
}

/**
 * The display's second-clock setting: another time zone's time beside the main clock.
 * [color] is its own color, or null to use the main clock's.
 */
data class SecondClock(val enabled: Boolean, val zone: String, val label: String, val romance: Boolean, val color: Int?) {
    companion object {
        val OFF = SecondClock(false, "UTC", "", false, null)

        fun fromJson(o: JSONObject) = SecondClock(
            o.optBoolean("enabled"),
            o.optString("zone", "UTC"),
            o.optString("label"),
            o.optBoolean("romance"),
            o.optString("color").takeIf { it.isNotBlank() }?.let { runCatching { Color.parseColor(it) }.getOrNull() },
        )
    }
}

/** What the desktop app's GET /watch/snapshot returns (see watch.js in the WingMon app). */
data class Snapshot(
    val theme: Theme,
    val secondClock: SecondClock,
    val total: Int,
    val done: Int,
    val nextTask: String?,
    val event: Event?,
    val players: List<Player>,
    val claudeState: String?,
    val claudeDetail: String,
) {
    companion object {
        fun fromJson(json: String): Snapshot {
            val root = JSONObject(json)
            val todos = root.getJSONObject("todos")
            val event = root.optJSONObject("event")
            val media = root.getJSONArray("media")
            val claude = root.optJSONObject("claude")
            return Snapshot(
                theme = root.optJSONObject("theme")?.let { runCatching { Theme.fromJson(it) }.getOrNull() } ?: Theme.EMBER,
                secondClock = root.optJSONObject("secondClock")?.let { SecondClock.fromJson(it) } ?: SecondClock.OFF,
                total = todos.getInt("total"),
                done = todos.getInt("done"),
                nextTask = todos.optJSONObject("next")?.getString("text"),
                event = event?.let { Event(it.getString("title"), it.getString("date"), it.optString("start")) },
                players = (0 until media.length()).map {
                    val p = media.getJSONObject(it)
                    Player(
                        p.getString("id"), p.optString("app"), p.optString("title"), p.optString("artist"),
                        p.optBoolean("playing"), p.optString("handoff"), p.optString("open"),
                    )
                },
                claudeState = claude?.getString("state"),
                claudeDetail = claude?.optString("detail").orEmpty(),
            )
        }
    }
}

/**
 * The watch's only link to the desktop app. The PC stays the source of truth:
 * this fetches its snapshot, caches the last good one, and sends actions back.
 * Everything on the wire is encrypted with a key made from the shared token
 * (see "encryption" in the WingMon app's watch.js).
 */
object WatchRepository {
    private const val TAG = "WingMon"
    private const val PREFS = "watch"
    private const val KEY_JSON = "snapshot"
    private const val KEY_REV = "revision"
    private const val KEY_AT = "fetchedAt"
    private const val KEY_PLAYER = "player"
    private const val KEY_AWAY = "awayUrl" // the home's outside address, learned from the PC while at home
    private const val KEY_SERVERS = "servers" // where the PC is, set when pairing
    private const val KEY_TOKEN = "token" // shared with the PC, set when pairing
    private const val KEY_GUESSED = "guessed" // the cached snapshot holds a state we assumed, not one the PC reported
    private const val FRESH_MS = 15_000L
    private const val TICK_MS = 60_000L

    private val fetchLock = Mutex()

    /** Whether the most recent attempt to reach the PC failed (as opposed to "nothing new"). */
    @Volatile
    var lastSyncFailed = false
        private set

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The last snapshot received, however old; null if the PC has never been reached. */
    fun cached(context: Context): Snapshot? =
        prefs(context).getString(KEY_JSON, null)?.let { runCatching { Snapshot.fromJson(it) }.getOrNull() }

    /** The latest snapshot, asking the PC again if the cached one is older than a few seconds. */
    suspend fun current(context: Context, force: Boolean = false): Snapshot? {
        sync(context, force)
        return cached(context)
    }

    /**
     * Brings the cached snapshot up to date and says whether anything changed.
     * With [waitSeconds], the PC holds its answer until it has something the watch
     * does not (or the time is up), so a change shows up the moment it happens.
     */
    suspend fun sync(context: Context, force: Boolean = false, waitSeconds: Int = 0): Boolean {
        // A held-open request must never make anything else queue behind it.
        if (waitSeconds > 0) return fetch(context, waitSeconds)
        // Plain fetches share one: the face asks for all its cards at the same moment.
        return fetchLock.withLock {
            val age = System.currentTimeMillis() - prefs(context).getLong(KEY_AT, 0)
            if (!force && age in 0 until FRESH_MS) false else fetch(context, 0)
        }
    }

    private suspend fun fetch(context: Context, waitSeconds: Int): Boolean {
        val prefs = prefs(context)
        return try {
            val request = JSONObject().put("op", "snapshot").put("wait", waitSeconds)
            // After a guess (see showToggled) a plain fetch asks for everything, to replace the guess.
            val guessed = prefs.getBoolean(KEY_GUESSED, false)
            if (cached(context) != null && (waitSeconds > 0 || !guessed)) request.put("since", prefs.getString(KEY_REV, null))
            val reply = call(context, request, timeoutMs = (waitSeconds + 6) * 1000)
            val edit = prefs.edit().putLong(KEY_AT, System.currentTimeMillis())
            reply.optString("away").takeIf { it.startsWith("http") }?.let { edit.putString(KEY_AWAY, it) }
            val changed = !reply.optBoolean("unchanged")
            if (changed) {
                val json = reply.getJSONObject("snapshot").toString()
                Snapshot.fromJson(json) // refuse to cache something we cannot read
                edit.putString(KEY_JSON, json).putString(KEY_REV, reply.getString("rev")).putBoolean(KEY_GUESSED, false)
            }
            edit.apply()
            lastSyncFailed = false
            changed
        } catch (e: Exception) {
            Log.w(TAG, "Sync failed: $e")
            lastSyncFailed = true
            false // keep showing the last good data
        }
    }

    /**
     * Flips a player's play/pause state in the cached snapshot, so the face can
     * show a press the instant it happens instead of after the PC confirms it.
     * It is a guess: the next answer from the PC replaces it either way.
     */
    fun showToggled(context: Context, player: Player) {
        val prefs = prefs(context)
        val root = JSONObject(prefs.getString(KEY_JSON, null) ?: return)
        val media = root.getJSONArray("media")
        for (i in 0 until media.length()) {
            val entry = media.getJSONObject(i)
            if (entry.getString("id") == player.id) entry.put("playing", !entry.optBoolean("playing"))
        }
        prefs.edit().putString(KEY_JSON, root.toString()).putBoolean(KEY_GUESSED, true).apply()
    }

    /**
     * Checks the PC about once a minute for as long as the watch is awake, and
     * redraws the face when something changed. The alarm does not wake the watch:
     * while it sleeps nothing is sent, and the check runs as soon as it wakes.
     * This is the safety net; while the screen is on, [LiveLine] is what keeps
     * the face current to the second, and each of these checks restarts it.
     */
    fun keepInSync(context: Context) {
        val intent = Intent(context, ActionReceiver::class.java).setAction(ActionReceiver.TICK)
        val armed = PendingIntent.getBroadcast(context, 1, intent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        if (armed != null) return
        val tick = PendingIntent.getBroadcast(context, 1, intent, PendingIntent.FLAG_IMMUTABLE)
        context.getSystemService(AlarmManager::class.java)
            .setInexactRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + TICK_MS, TICK_MS, tick)
    }

    /** The player the watch is showing and controlling: the chosen one, else whatever is playing. */
    fun selectedPlayer(context: Context, snapshot: Snapshot): Player? {
        val chosen = prefs(context).getString(KEY_PLAYER, null)
        return snapshot.players.firstOrNull { it.id == chosen }
            ?: snapshot.players.firstOrNull { it.playing }
            ?: snapshot.players.firstOrNull()
    }

    /**
     * Keeps the watch on this player. Without it, pausing the one that was picked
     * for being the one playing would let the choice jump to another player, and
     * the next press of play would start that one instead.
     */
    fun stayOn(context: Context, player: Player) {
        prefs(context).edit().putString(KEY_PLAYER, player.id).apply()
    }

    /** Moves the watch on to the next player the PC reports. */
    fun switchPlayer(context: Context, snapshot: Snapshot) {
        val players = snapshot.players
        if (players.isEmpty()) return
        val index = players.indexOf(selectedPlayer(context, snapshot))
        prefs(context).edit().putString(KEY_PLAYER, players[(index + 1) % players.size].id).apply()
    }

    /**
     * Presses play/pause on the PC. A press that got no answer is sent once more:
     * the first try after the watch wakes is the one most likely to be lost
     * (Wi-Fi still coming up). Each try is a request of its own, and the first
     * never arrived, so the PC cannot end up acting twice.
     */
    suspend fun togglePlayback(context: Context, playerId: String): Boolean {
        repeat(2) { attempt ->
            try {
                return call(context, JSONObject().put("op", "media.toggle").put("player", playerId)).optBoolean("ok")
            } catch (e: Exception) {
                Log.w(TAG, "Play/pause failed (try ${attempt + 1}): $e")
            }
        }
        return false
    }

    /**
     * Asks the PC to move Spotify playback to "phone" or "pc". Returns whether it
     * worked and a short message to show. Slow when the PC has to start Spotify first.
     */
    suspend fun handoff(context: Context, to: String): Pair<Boolean, String> = try {
        val reply = call(context, JSONObject().put("op", "media.handoff").put("to", to), timeoutMs = 20_000)
        reply.optBoolean("ok") to reply.optString("message")
    } catch (e: Exception) {
        Log.w(TAG, "Hand-off failed: $e")
        false to "No link to PC"
    }

    fun updateFace(context: Context) {
        for (service in ALL_SERVICES) {
            ComplicationDataSourceUpdateRequester.create(context, ComponentName(context, service)).requestUpdateAll()
        }
    }

    // ---------- encryption ----------
    // AES-256-GCM, the same layout as the PC: 12 random bytes, then ciphertext and tag.

    /** HKDF-SHA256 of the token (empty salt, info "wingmon-v1"), as on the PC. */
    private fun keyFor(token: String): SecretKeySpec {
        fun hmac(key: ByteArray, data: ByteArray) =
            Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
        val extracted = hmac(ByteArray(32), token.toByteArray())
        return SecretKeySpec(hmac(extracted, "wingmon-v1".toByteArray() + 1.toByte()), "AES")
    }

    private fun seal(key: SecretKeySpec, value: JSONObject): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD("req".toByteArray())
        return iv + cipher.doFinal(value.toString().toByteArray())
    }

    /** Throws if the reply was not made with our key or was altered on the way. */
    private fun open(key: SecretKeySpec, message: ByteArray): JSONObject {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, message, 0, 12))
        cipher.updateAAD("res".toByteArray())
        return JSONObject(String(cipher.doFinal(message, 12, message.size - 12)))
    }

    // ---------- transport ----------

    // ---------- pairing ----------
    // Setup tells the watch where the PC is and the token they share (PairReceiver).
    // Nothing about a particular PC is built into the app.

    private class Pairing(val servers: List<String>, val key: SecretKeySpec)

    @Volatile
    private var pairing: Pairing? = null

    fun isPaired(context: Context) = !prefs(context).getString(KEY_TOKEN, null).isNullOrEmpty()

    /** Stores a new pairing and forgets everything learned from the previous PC. */
    fun pair(context: Context, servers: String, token: String) {
        prefs(context).edit().clear().putString(KEY_SERVERS, servers).putString(KEY_TOKEN, token).apply()
        pairing = null
        recent = null
    }

    private fun pairing(context: Context): Pairing = pairing ?: run {
        val prefs = prefs(context)
        val token = prefs.getString(KEY_TOKEN, null)
        check(!token.isNullOrEmpty()) { "Not paired with a PC yet" }
        val servers = prefs.getString(KEY_SERVERS, "").orEmpty().split(',').map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }
        Pairing(servers, keyFor(token)).also { pairing = it }
    }

    // The address that answered most recently, and when. Only trusted for a minute,
    // so the watch goes back to trying the home network first as soon as it can.
    @Volatile
    private var recent: Pair<String, Long>? = null

    /**
     * Every address the PC may answer on: the ones given at pairing (its home-network
     * address) first, then the home's outside address, which the PC itself tells us.
     * One that has just been answering goes to the front.
     */
    private fun addresses(context: Context): List<String> {
        val known = (pairing(context).servers + listOfNotNull(prefs(context).getString(KEY_AWAY, null))).distinct()
        val last = recent?.takeIf { SystemClock.elapsedRealtime() - it.second < 60_000 }?.first
        return if (last != null && last in known) listOf(last) + (known - last) else known
    }

    private val racers = CoroutineScope(Dispatchers.IO)

    /**
     * Sends one encrypted request and returns the decrypted reply.
     *
     * The preferred address goes first. If it fails, or has not answered within
     * a moment, the next address is tried alongside it, and the first good
     * reply wins. So a dead address never costs more than that moment, instead
     * of a full timeout. Sending the same request to several addresses is safe:
     * the PC acts on each request id only once.
     */
    private suspend fun call(context: Context, request: JSONObject, timeoutMs: Int = 4000): JSONObject {
        val op = request.optString("op")
        val id = UUID.randomUUID().toString()
        val key = pairing(context).key
        val body = seal(key, request.put("id", id).put("at", System.currentTimeMillis()))
        val addresses = addresses(context)
        if (addresses.isEmpty()) error("No server address configured")
        // A held-open request is slow by design: give the first address longer before doubting it.
        val headStart = if (timeoutMs > 6000) 1500L else 300L
        val started = SystemClock.elapsedRealtime()

        val winner = CompletableDeferred<Pair<String, JSONObject>>()
        val inFlight = ConcurrentHashMap.newKeySet<HttpURLConnection>()
        val failed = AtomicInteger(0)
        var previousFailed: CompletableDeferred<Unit>? = null
        for (address in addresses) {
            val waitFor = previousFailed
            val thisFailed = CompletableDeferred<Unit>()
            previousFailed = thisFailed
            racers.launch {
                // Start when the address before this one fails, or after its head start, whichever is first.
                if (waitFor != null) withTimeoutOrNull(headStart) { waitFor.await() }
                if (winner.isCompleted) return@launch
                try {
                    val reply = open(key, post("$address/watch", body, timeoutMs, inFlight))
                    check(reply.optString("id") == id) { "Reply is for another request" }
                    winner.complete(address to reply)
                } catch (e: Exception) {
                    // Unreachable here, or some other device answered: leave it to the other addresses.
                    thisFailed.complete(Unit)
                    if (failed.incrementAndGet() == addresses.size) winner.completeExceptionally(e)
                }
            }
        }
        try {
            val (address, reply) = winner.await()
            recent = address to SystemClock.elapsedRealtime()
            val where = if (address == prefs(context).getString(KEY_AWAY, null)) "outside address" else "home network"
            Log.i(TAG, "$op answered via $where in ${SystemClock.elapsedRealtime() - started} ms")
            return reply
        } finally {
            inFlight.forEach { runCatching { it.disconnect() } } // drop the attempts that lost
        }
    }

    private fun post(url: String, body: ByteArray, timeoutMs: Int, inFlight: MutableSet<HttpURLConnection>): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        inFlight += connection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 2000
            connection.readTimeout = timeoutMs
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            // One request per connection: a connection kept for reuse can have been
            // closed by the PC in the meantime, and the request sent on it would be lost.
            connection.setRequestProperty("Connection", "close")
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode != 200) error("HTTP ${connection.responseCode}")
            return connection.inputStream.use { it.readBytes() }
        } finally {
            inFlight -= connection
            connection.disconnect()
        }
    }
}
