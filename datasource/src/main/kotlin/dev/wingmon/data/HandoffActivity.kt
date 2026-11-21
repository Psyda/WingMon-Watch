package dev.wingmon.data

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.wear.remote.interactions.RemoteActivityHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Open on phone?" / "Open on PC?" Shown when the song on the face is tapped.
 * Yes asks the PC to move Spotify playback there, so it carries on from the same
 * spot. If the phone's Spotify is asleep, it is opened on the phone instead.
 */
class HandoffActivity : Activity() {

    private lateinit var question: TextView
    private lateinit var buttons: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val snapshot = WatchRepository.cached(this)
        val player = snapshot?.let { WatchRepository.selectedPlayer(this, it) }
        if (player == null) {
            finish()
            return
        }
        val theme = snapshot.theme
        val face = when (theme.font) {
            "mono" -> Typeface.MONOSPACE
            "serif" -> Typeface.SERIF
            else -> Typeface.DEFAULT
        }
        fun dp(value: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

        fun label(value: String, color: Int, sp: Float, strong: Boolean = false) = TextView(this).apply {
            text = value
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = if (strong) Typeface.create(face, Typeface.BOLD) else face
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }

        fun button(value: String, background: Int, color: Int, onClick: () -> Unit) = label(value, color, 15f, strong = true).apply {
            this.background = GradientDrawable().apply {
                setColor(background)
                cornerRadius = dp(theme.radius.toInt() * 2).toFloat()
                if (background == theme.card) setStroke(dp(1), theme.line)
            }
            setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener { onClick() }
        }

        question = label(if (player.handoff == "pc") "Open on PC?" else "Open on phone?", theme.text, 17f, strong = true)
        buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val gap = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = dp(10) }
            addView(button("No", theme.card, theme.text) { finish() }, gap)
            addView(button("Yes", theme.accent, theme.onAccent) { move(player) })
        }

        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(theme.bg)
                setPadding(dp(28), dp(20), dp(28), dp(20))
                addView(question)
                addView(label(player.title, theme.muted, 13f).apply { setPadding(0, dp(4), 0, dp(14)) })
                addView(buttons)
            },
        )
    }

    private fun move(player: Player) {
        if (player.handoff.isBlank()) {
            // Not something Spotify can move (a browser video, or Spotify is not linked on the PC).
            if (player.open.isBlank()) done("Can't move ${player.app} yet") else openOnPhone(player)
            return
        }
        question.text = "Moving…"
        buttons.visibility = View.INVISIBLE
        val app = applicationContext
        CoroutineScope(Dispatchers.Default).launch {
            val (ok, message) = WatchRepository.handoff(app, player.handoff)
            if (ok) {
                WatchRepository.current(app, force = true)
                WatchRepository.updateFace(app)
            }
            withContext(Dispatchers.Main) {
                when {
                    ok -> done(message)
                    // The phone's Spotify was not reachable: wake it up there instead.
                    player.handoff == "phone" && player.open.isNotBlank() -> openOnPhone(player)
                    else -> done(message)
                }
            }
        }
    }

    /** Opens the song in Spotify on the paired phone and pauses the PC. Does not keep the position. */
    private fun openOnPhone(player: Player) {
        val view = Intent(Intent.ACTION_VIEW).addCategory(Intent.CATEGORY_BROWSABLE).setData(Uri.parse(player.open))
        val sent = RemoteActivityHelper(this).startRemoteActivity(view)
        sent.addListener(
            {
                try {
                    sent.get()
                    if (player.playing) pausePc(player)
                    done("Opened on phone")
                } catch (e: Exception) {
                    done("No phone connected")
                }
            },
            mainExecutor,
        )
    }

    private fun pausePc(player: Player) {
        val app = applicationContext
        CoroutineScope(Dispatchers.Default).launch {
            WatchRepository.togglePlayback(app, player.id)
            WatchRepository.current(app, force = true)
            WatchRepository.updateFace(app)
        }
    }

    private fun done(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
