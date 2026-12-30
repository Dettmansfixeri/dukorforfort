package se.dettmansfixeri.dukorforfort

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Tänder skärmen när man kör för fort, eller en lägre gräns eller fartkamera närmar sig, och skärmen är släckt.
 * En gång per varning: släcker man själv skärmen under varningen tänds den inte igen förrän nästa.
 *
 * Med "Visa ovanpå andra appar" tillåtet visas skylten och farten ovanpå låsskärmen ([WakeActivity]).
 * Utan det tänds bara skärmen (låsskärmen syns).
 */
object WakeScreen {
    /** Varningen som pågår har redan tänt skärmen. */
    private var done = false
    private var logged = false

    fun update(ctx: Context, s: UiState) {
        val active = SpeedTracker.settings.value.wakeScreen && !s.manual && s.limitKmh != null &&
            (s.tooFast || s.aheadKmh != null || s.camera)
        if (!active) { done = false; logged = false; return }
        if (done) return
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return
        // I markeringen syns varför skärmen tändes eller inte.
        if (!logged) { logged = true; EventLog.note("SKÄRM: varning, skärmen " + if (pm.isInteractive) "redan tänd" else "släckt – tänds") }
        if (pm.isInteractive) return   // skärmen är redan tänd: skylten ovanpå andra appar räcker
        done = true
        val app = ctx.applicationContext
        if (SignOverlay.allowed(app)) {
            try {
                app.startActivity(Intent(app, WakeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
                EventLog.note("SKÄRM: bad om skylten på låsskärmen")
                return
            } catch (e: Exception) { EventLog.note("SKÄRM: fick inte visa skylten: ${e.javaClass.simpleName}") }
        } else EventLog.note("SKÄRM: \"Visa ovanpå andra appar\" saknas – tänder bara skärmen")
        // Utan tillåtelse: tänd bara skärmen en stund.
        try {
            @Suppress("DEPRECATION")
            pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "DuKorForFort:varning")
                .acquire(10_000L)
        } catch (e: Exception) { EventLog.note("SKÄRM: kunde inte tända: ${e.javaClass.simpleName}") }
    }
}

/**
 * Skylten och farten ovanpå låsskärmen. Telefonen låses inte upp. Stängs när varningen
 * varit slut i [LINGER_MS], eller när man trycker på den.
 */
class WakeActivity : Activity() {
    companion object {
        private const val LINGER_MS = 3_000L
        private const val SIZE_DP = 220
        private const val RED = 0xFFE53935.toInt()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private val blinker = Handler(Looper.getMainLooper())
    /** Blinkar skylten just nu: takt och starttid (null = stilla). */
    private var blinking: Pair<Int?, Long>? = null
    private var shownLimit: Int? = null
    /** Varningen är slut: stängs om en stund. */
    private var closing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        EventLog.note("SKÄRM: skylten på låsskärmen öppnad")

        val d = resources.displayMetrics.density
        val px = (SIZE_DP * d).toInt()
        val sign = ImageView(this)
        // Fartkamera: kameraskylten bredvid, lika stor. Båda krymper om skärmen är för smal.
        val gap = (SignOverlay.CAMERA_GAP_DP * d).toInt()
        val both = px.coerceAtMost((resources.displayMetrics.widthPixels - 3 * gap) / 2)
        val icon = ImageView(this).apply { setImageBitmap(SignPainter.cameraBitmap(both)); visibility = View.GONE }
        val speed = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 96f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            addView(LinearLayout(this@WakeActivity).apply {
                gravity = Gravity.CENTER
                addView(sign, LinearLayout.LayoutParams(px, px))
                addView(icon, LinearLayout.LayoutParams(both, both).apply { marginStart = gap })
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, px))
            addView(speed, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (12 * d).toInt() })
            setOnClickListener { finish() }
        })

        scope.launch {
            SpeedTracker.state.collect { s ->
                // För fort: skylten som gäller. Förvarningen: den kommande lägre skylten.
                val limit = if (s.tooFast) s.limitKmh else s.aheadKmh ?: (if (s.camera) s.limitKmh else null) ?: shownLimit
                icon.visibility = if (s.camera) View.VISIBLE else View.GONE
                val size = if (s.camera) both else px
                if (sign.layoutParams.width != size) sign.layoutParams = sign.layoutParams.apply { width = size; height = size }
                if (limit != null && limit != shownLimit) {
                    shownLimit = limit
                    sign.setImageBitmap(SignPainter.signBitmap(this@WakeActivity, limit, px))
                }
                // Förvarningen: den kommande lägre skylten blinkar i takt med tickandet, som ovanpå andra appar.
                blink(sign, if (!s.tooFast && s.aheadKmh != null) s.aheadBlinkMs to s.aheadSince else null)
                speed.text = s.speedKmh?.toString() ?: "–"
                speed.setTextColor(if (s.tooFast) RED else Color.WHITE)
                val active = (s.tooFast || s.aheadKmh != null || s.camera) && s.running
                if (active) { handler.removeCallbacksAndMessages(null); closing = false }
                else if (!closing) { closing = true; handler.postDelayed({ finish() }, LINGER_MS) }
            }
        }
    }

    /** Blinkar [v] med takten och starttiden (null = stilla och synlig). */
    private fun blink(v: View, want: Pair<Int?, Long>?) {
        if (want == blinking) return
        blinking = want
        blinker.removeCallbacksAndMessages(null)
        v.visibility = View.VISIBLE
        if (want == null) return
        val (blinkMs, since) = want
        val period = (blinkMs ?: CALM_BLINK_MS).toLong()
        val onMs = if (blinkMs == null) period / 2 else BLINK_ON_MS
        blinker.post(object : Runnable {
            override fun run() {
                val phase = (SystemClock.elapsedRealtime() - since).mod(period)
                val on = phase < onMs
                v.visibility = if (on) View.VISIBLE else View.INVISIBLE
                blinker.postDelayed(this, (if (on) onMs - phase else period - phase).coerceAtLeast(10L))
            }
        })
    }

    override fun onResume() { super.onResume(); SignOverlay.appVisible = true; SignOverlay.hide(this) }
    override fun onPause() { SignOverlay.appVisible = false; super.onPause() }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        blinker.removeCallbacksAndMessages(null)
        scope.cancel()
        super.onDestroy()
    }
}
