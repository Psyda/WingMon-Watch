package dev.wingmon.data

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.text.format.DateFormat
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.SmallImage
import androidx.wear.watchface.complications.data.SmallImageComplicationData
import androidx.wear.watchface.complications.data.SmallImageType
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

val ALL_SERVICES = listOf(
    ThemeComplicationService::class.java,
    NextTaskComplicationService::class.java,
    PlayPauseComplicationService::class.java,
    NowPlayingComplicationService::class.java,
    MediaSwitchComplicationService::class.java,
    NextEventComplicationService::class.java,
    ClaudeComplicationService::class.java,
)

private val PREVIEW = Snapshot(
    theme = Theme.EMBER,
    secondClock = SecondClock.OFF,
    total = 5,
    done = 2,
    nextTask = "Write the report",
    event = Event("Design review", LocalDate.now().toString(), "14:00"),
    players = listOf(Player("preview", "Spotify", "Midnight City", "M83", true, "", "")),
    claudeState = "working",
    claudeDetail = "Editing main.js",
)

private fun text(value: String) = PlainComplicationText.Builder(value).build()

/**
 * Shared plumbing: each source turns the PC's snapshot into one piece of the face.
 * All but the theme source hand over a card drawn in the display's current theme.
 */
abstract class SnapshotComplicationService : SuspendingComplicationDataSourceService() {

    /** [snapshot] is null when the PC has never been reached. */
    protected abstract fun build(snapshot: Snapshot?): ComplicationData?

    override fun getPreviewData(type: ComplicationType) = build(PREVIEW)

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        WatchRepository.keepInSync(this)
        LiveLine.start(this) // the face is being drawn, so the watch is in use
        return build(WatchRepository.current(this))
    }

    protected fun painter(snapshot: Snapshot?) = CardPainter(this, snapshot?.theme ?: Theme.EMBER)

    protected fun tap(action: String): PendingIntent = ActionReceiver.tap(this, action)

    protected fun card(icon: Icon, description: String, tap: PendingIntent): ComplicationData =
        SmallImageComplicationData.Builder(SmallImage.Builder(icon, SmallImageType.PHOTO).build(), text(description))
            .setTapAction(tap)
            .build()
}

/**
 * Tells the face which of its themed clocks to show and how to show the second
 * clock. The face draws the clocks itself (it knows the time; this app is only
 * asked every few minutes), so everything it needs is packed into one ranged
 * value, unpacked in tools/gen-face.js:
 *   VALUE = theme index + 100 if the second clock is on + 200 if romance mode is on
 *   MAX   = 10000 + minutes to add to this watch's time to get the second clock's
 *   MIN   = -(second clock color as 0xRRGGBB)
 *   TEXT  = the second clock's label
 */
class ThemeComplicationService : SnapshotComplicationService() {
    override fun build(snapshot: Snapshot?): ComplicationData {
        val theme = snapshot?.theme ?: Theme.EMBER
        val second = snapshot?.secondClock ?: SecondClock.OFF
        val now = Instant.now()
        val zone = runCatching { ZoneId.of(second.zone) }.getOrNull()
        val offsetMinutes = if (zone == null) 0 else
            (zone.rules.getOffset(now).totalSeconds - ZoneId.systemDefault().rules.getOffset(now).totalSeconds) / 60
        val on = second.enabled && zone != null
        val rgb = (second.color ?: theme.text) and 0xFFFFFF // without its own color it matches the main clock
        return RangedValueComplicationData.Builder(
            value = (theme.index + (if (on) 100 else 0) + (if (second.romance) 200 else 0)).toFloat(),
            min = -rgb.toFloat(),
            max = 10000f + offsetMinutes,
            contentDescription = text("Theme"),
        ).setText(text(second.label.uppercase())).setTapAction(tap(ActionReceiver.REFRESH)).build()
    }
}

/** The first unfinished to-do, with overall progress. Tap: refresh. */
class NextTaskComplicationService : SnapshotComplicationService() {
    override fun build(snapshot: Snapshot?): ComplicationData {
        val open = snapshot?.let { it.total - it.done } ?: 0
        val task = when {
            !WatchRepository.isPaired(this) -> "Run setup to pair"
            snapshot == null -> "No link to PC"
            else -> snapshot.nextTask ?: "All done"
        }
        val label = if (snapshot == null) "To-do" else "To-do · $open open"
        val icon = painter(snapshot).task(label, task, snapshot?.done ?: 0, snapshot?.total ?: 0)
        return card(icon, "Next task: $task", tap(ActionReceiver.REFRESH))
    }
}

/** Play/pause button for the selected player. Tap: play/pause on the PC. */
class PlayPauseComplicationService : SnapshotComplicationService() {
    override fun build(snapshot: Snapshot?): ComplicationData {
        val player = snapshot?.let { WatchRepository.selectedPlayer(this, it) } ?: return NoDataComplicationData()
        return card(painter(snapshot).playButton(player.playing), if (player.playing) "Pause" else "Play", tap(ActionReceiver.TOGGLE))
    }
}

/** What the selected player is playing. Tap: offer to move it to the phone, or to the PC when it is on the phone. */
class NowPlayingComplicationService : SnapshotComplicationService() {
    override fun build(snapshot: Snapshot?): ComplicationData {
        val player = snapshot?.let { WatchRepository.selectedPlayer(this, it) } ?: return NoDataComplicationData()
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, HandoffActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return card(painter(snapshot).nowPlaying(player.title, player.artist.ifBlank { player.app }), player.title, open)
    }
}

/** Which player the watch is following. Tap: switch to the next one. */
class MediaSwitchComplicationService : SnapshotComplicationService() {
    override fun build(snapshot: Snapshot?): ComplicationData {
        val player = snapshot?.let { WatchRepository.selectedPlayer(this, it) } ?: return NoDataComplicationData()
        val count = snapshot.players.size
        val label = if (count > 1) "${player.app} · ${snapshot.players.indexOf(player) + 1}/$count" else player.app
        return card(painter(snapshot).switchPill(label), "Player: ${player.app}", tap(ActionReceiver.SWITCH))
    }
}

/** The next calendar event. Tap: refresh. */
class NextEventComplicationService : SnapshotComplicationService() {
    override fun build(snapshot: Snapshot?): ComplicationData {
        val event = snapshot?.event ?: return NoDataComplicationData()
        val whenText = whenLabel(event)
        return card(painter(snapshot).event(whenText, event.title), "$whenText ${event.title}", tap(ActionReceiver.REFRESH))
    }

    // "Today 2:00 PM", "Sat 2:00 PM", or just the day for all-day events.
    private fun whenLabel(event: Event): String {
        val date = runCatching { LocalDate.parse(event.date) }.getOrNull() ?: return event.start
        val day = if (date == LocalDate.now()) "Today" else date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
        val time = runCatching {
            val pattern = if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a"
            LocalTime.parse(event.start).format(DateTimeFormatter.ofPattern(pattern))
        }.getOrNull()
        return listOfNotNull(day, time).joinToString(" ")
    }
}

/** What Claude is doing on the PC. Tap: refresh. */
class ClaudeComplicationService : SnapshotComplicationService() {
    override fun build(snapshot: Snapshot?): ComplicationData {
        val state = snapshot?.claudeState ?: return NoDataComplicationData()
        return card(painter(snapshot).claude(state), "Claude: $state", tap(ActionReceiver.REFRESH))
    }
}
