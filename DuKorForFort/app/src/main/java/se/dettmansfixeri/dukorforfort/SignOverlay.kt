package se.dettmansfixeri.dukorforfort

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Rund hastighetsskylt ovanpå andra appar (t.ex. kartan).
 *  Under skylten står alltid din fart: vit när du håller gränsen, röd när du kör för fort.
 *  - För fort: skylten med gränsen, så länge du ligger över.
 *  - Förvarningen: när en lägre gräns närmar sig blinkar den kommande skylten i takt med tickandet,
 *    så länge förvarningen pågår.
 *  - När gränsen sänkts: den nya skylten syns stilla några sekunder och försvinner sedan.
 *  - När gränsen höjts: en mindre skylt utan fart i 5 sekunder, som sedan tonar ut.
 *  - Fartkamera framför: kamerasymbolen vid skylten. Syns ingen skylt visas den som gäller, tills kameran passerats.
 * Fingret går igenom den. Kräver behörigheten "Visa ovanpå andra appar".
 */
object SignOverlay {
    private const val SHOW_MS = 6_000L
    /** Så länge skylten och farten ligger kvar när för fort eller förvarningen tagit slut. */
    private const val LINGER_MS = 3_000L
    private const val SIZE_DP = 150
    /** Höjd gräns: mindre skylt, syns 5 s och tonar sedan ut på 1 s. */
    private const val SMALL_DP = 90
    private const val RAISED_MS = 5_000L
    private const val FADE_MS = 1_000L
    /** Mellanrum mellan hastighetsskylten och kameraskylten. */
    const val CAMERA_GAP_DP = 12
    private const val TOP_DP = 90
    private const val RED = 0xFFE53935.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()

    /** Sätts av MainActivity: syns appen själv behövs ingen skylt ovanpå. */
    @Volatile var appVisible = false

    private var view: View? = null
    /** Själva skylten (blinkar vid förvarningen; farten under blinkar inte). */
    private var signView: View? = null
    private val handler = Handler(Looper.getMainLooper())
    /** Förvarningen som blinkar nu: gräns, takt och starttid (null = ingen). */
    private var ahead: Triple<Int, Int?, Long>? = null
    /** För fort: gränsen som visas och fältet med farten (null = visas inte). */
    private var overLimit: Int? = null
    private var speedText: TextView? = null
    /** Kamerasymbolen vid skylten, och gränsen om skylten bara visas för kamerans skull (null = visas av annat). */
    private var cameraView: View? = null
    private var cameraLimit: Int? = null

    fun allowed(ctx: Context) = Settings.canDrawOverlays(ctx)

    fun openSettings(ctx: Context) {
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Gränsen har sänkts: visa den nya skylten stilla i några sekunder. */
    fun show(ctx: Context, limit: Int) {
        val app = ctx.applicationContext
        val wm = app.getSystemService(WindowManager::class.java) ?: return
        stopAll(wm)
        if (!attach(app, wm, limit)) return
        handler.postDelayed({ stopAll(wm) }, SHOW_MS)
    }

    /**
     * Gränsen har höjts: en mindre skylt utan fart, i [RAISED_MS], som sedan tonar ut.
     * Visas bara när inget annat syns – för fort och förvarningen går före och tar bort den.
     */
    fun raised(ctx: Context, limit: Int) {
        val app = ctx.applicationContext
        val wm = app.getSystemService(WindowManager::class.java) ?: return
        if (view != null) return
        if (!attach(app, wm, limit, small = true)) return
        val shown = view
        handler.postDelayed({
            shown?.animate()?.alpha(0f)?.setDuration(FADE_MS)?.withEndAction { if (view === shown) stopAll(wm) }
        }, RAISED_MS)
    }

    /** För fort: skylten [limit] (null = inte för fort, tar bort den). Farten sätts med [speed]. */
    fun over(ctx: Context, limit: Int?, speed: Int?) {
        val app = ctx.applicationContext
        val wm = app.getSystemService(WindowManager::class.java) ?: return
        if (limit == null || speed == null) { if (overLimit != null) linger(wm); return }
        if (overLimit == limit && view != null) return
        stopAll(wm)
        if (!attach(app, wm, limit)) return
        overLimit = limit
    }

    /** Fartkamera framför: visa symbolen vid skylten med gränsen [limit] (null = ingen kamera). Anropas efter [over] och [ahead]. */
    fun camera(ctx: Context, limit: Int?) {
        val app = ctx.applicationContext
        val wm = app.getSystemService(WindowManager::class.java) ?: return
        if (limit == null) {
            cameraView?.visibility = View.GONE
            if (cameraLimit != null) stopAll(wm)   // passerad
            return
        }
        // För fort eller förvarningen visar redan en skylt: lägg bara till symbolen.
        if (overLimit == null && ahead == null && (cameraLimit != limit || view == null)) {
            stopAll(wm)
            if (!attach(app, wm, limit)) return
            cameraLimit = limit
        }
        cameraView?.visibility = View.VISIBLE
    }

    /** Visas skylten med farten just nu? Då får förvarningen vänta. */
    val showingOver get() = overLimit != null

    /**
     * Förvarningen: [limit] = den lägre gränsen som kommer (null = slut). [blinkMs] = tickandets takt
     * (null = rösten sa till, då blinkar den lugnt), [since] = när tickandet började, så blinket går i takt med pipen.
     */
    fun ahead(ctx: Context, limit: Int?, blinkMs: Int?, since: Long) {
        val app = ctx.applicationContext
        val wm = app.getSystemService(WindowManager::class.java) ?: return
        if (limit == null) { if (ahead != null) linger(wm); return }
        val want = Triple(limit, blinkMs, since)
        if (want == ahead) return
        stopAll(wm)
        if (!attach(app, wm, limit)) return
        ahead = want
        val period = (blinkMs ?: CALM_BLINK_MS).toLong()
        val onMs = if (blinkMs == null) period / 2 else BLINK_ON_MS
        val tick = object : Runnable {
            override fun run() {
                val v = signView ?: return
                val phase = (SystemClock.elapsedRealtime() - since).mod(period)
                val on = phase < onMs
                v.visibility = if (on) View.VISIBLE else View.INVISIBLE
                // Nästa byte: när den ska släckas, eller när nästa tick börjar.
                handler.postDelayed(this, (if (on) onMs - phase else period - phase).coerceAtLeast(10L))
            }
        }
        handler.post(tick)
    }

    /**
     * För fort eller förvarningen är slut: skylten (stilla) och farten ligger kvar [LINGER_MS] till,
     * så att man hinner se dem. Farten fortsätter uppdateras. Kommer något nytt under tiden byts den direkt.
     */
    private fun linger(wm: WindowManager) {
        handler.removeCallbacksAndMessages(null)
        ahead = null
        overLimit = null
        signView?.visibility = View.VISIBLE
        handler.postDelayed({ stopAll(wm) }, LINGER_MS)
    }

    fun hide(ctx: Context) { ctx.applicationContext.getSystemService(WindowManager::class.java)?.let { stopAll(it) } }

    /** Din fart under skylten: vit inom gränsen, röd när du kör för fort. Anropas vid varje ny position. */
    fun speed(kmh: Int?, tooFast: Boolean) {
        val t = speedText ?: return
        t.text = kmh?.toString() ?: "–"
        t.setTextColor(if (tooFast) RED else WHITE)
    }

    /** Lägger skylten på skärmen, med din fart under ([small] = mindre skylt utan fart). */
    private fun attach(app: Context, wm: WindowManager, limit: Int, small: Boolean = false): Boolean {
        if (!allowed(app)) return false
        val d = app.resources.displayMetrics.density
        // Två skyltar i bredd (kameran bredvid) ska få plats även på en smal skärm.
        val gap = (CAMERA_GAP_DP * d).toInt()
        val px = ((if (small) SMALL_DP else SIZE_DP) * d).toInt().coerceAtMost((app.resources.displayMetrics.widthPixels - gap) / 2)
        val sign = ImageView(app).apply { setImageBitmap(SignPainter.signBitmap(app, limit, px)) }
        val root = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            if (small) { addView(sign, LinearLayout.LayoutParams(px, px)); return@apply }
            // Kameraskylten bredvid, lika stor. Tar ingen plats när den är dold.
            val icon = ImageView(app).apply { setImageBitmap(SignPainter.cameraBitmap(px)); visibility = View.GONE }
            cameraView = icon
            addView(LinearLayout(app).apply {
                addView(sign, LinearLayout.LayoutParams(px, px))
                addView(icon, LinearLayout.LayoutParams(px, px).apply { marginStart = gap })
            })
            val t = TextView(app).apply {
                setTextColor(RED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 72f)   // stort, ska gå att läsa med en snabb blick
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                val padH = (14 * d).toInt()
                setPadding(padH, 0, padH, 0)
                background = GradientDrawable().apply { setColor(0xE6000000.toInt()); cornerRadius = 16 * d }
            }
            addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (6 * d).toInt() })
            speedText = t
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (TOP_DP * d).toInt()
            // Android 12+ släpper bara igenom tryck genom rutor som är högst 80 % täckande.
            alpha = 0.8f
        }
        SpeedTracker.state.value.let { speed(it.speedKmh, it.tooFast) }
        return try { wm.addView(root, lp); view = root; signView = sign; true } catch (e: Exception) { speedText = null; cameraView = null; false }
    }

    private fun stopAll(wm: WindowManager) {
        handler.removeCallbacksAndMessages(null)
        ahead = null
        overLimit = null
        speedText = null
        cameraView = null
        cameraLimit = null
        view?.let { try { wm.removeView(it) } catch (e: Exception) {} }
        view = null
        signView = null
    }
}
