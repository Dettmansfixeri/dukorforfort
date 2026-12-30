package se.dettmansfixeri.dukorforfort

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Varnar med vibration och pip, i steg efter hur många km/h över gränsen (inkl. marginal) man ligger:
 *
 *   1 km/h över  → 1 kort puls, var 5:e sekund
 *   2 km/h över  → 2 korta, var 4:e sekund
 *   3 km/h över  → 3 korta, var 3:e sekund
 *   4 km/h över  → 4 korta, var 2:a sekund
 *   5 km/h över  → 5 korta, varje sekund
 *   6+ km/h över → surrar hela tiden
 *
 * Går man upp ett steg vibrerar den direkt. Pipet följer tabellen i [Beeper].
 *
 * Mot GPS-skakningar (±1 km/h) startar varningen först när man legat över i [GRACE_MS]
 * (ungefär två GPS-punkter i rad).
 */
class Warner(ctx: Context) {

    companion object {
        const val CONTINUOUS = 6
        private const val PULSE_ON = 90L
        private const val PULSE_OFF = 110L
        const val GRACE_MS = 1500L
        /** Passerat en förvarnad skylt för fort: larmar som "snabbare tickande larm" (16 över). */
        const val LATE_LEVEL = 16
        /** Så här många km/h över (inkl. marginal) pausas annan musik helt, i stället för att bara sänkas. */
        const val PAUSE_MUSIC = 5

        /** Kamerapipet stoppas innan slingan (1 s) börjar om. */
        private const val CAMERA_MS = 850L

        /** För fort så här länge i ett sträck: pipet hörs kanske inte i bilens stereo, larma i mobilen på full volym. */
        const val LOUD_MS = 10_000L

        /** Har man legat över sedan [since] (0 = inte över) tillräckligt länge för larmet på full volym? */
        fun isLoud(since: Long, now: Long): Boolean = since > 0L && now - since >= LOUD_MS

        /** Mellanrum mellan varje surr för ett visst steg. */
        fun intervalMs(level: Int): Long = when (level) {
            1 -> 5000L
            2 -> 4000L
            3 -> 3000L
            4 -> 2000L
            else -> 1000L
        }.coerceAtLeast(level.coerceAtMost(5) * (PULSE_ON + PULSE_OFF) + 150L)

        /** Beskrivning för testsidan. */
        fun describe(over: Int, sirenAt: Int = 31, tone: Boolean = false): String {
            if (over <= 0) return "Ingen varning"
            val vib = if (over >= CONTINUOUS) "surrar hela tiden"
            else "$over ${if (over == 1) "puls" else "pulser"} var ${seconds(intervalMs(over))} s"
            val p = Beeper.pattern(over, sirenAt, tone)
            val hz = if (p != null && p.count > 0) " (${p.hz.toInt()} Hz)" else ""
            return "$over km/h över → ljud: ${p?.text}$hz, vibration: $vib"
        }

        private fun seconds(ms: Long): String =
            if (ms % 1000 == 0L) (ms / 1000).toString() else String.format("%.1f", ms / 1000.0).replace('.', ',')
    }

    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    // Pipet och tick-ticket sänker musiken medan de hörs, som rösten.
    private val beeper = Beeper(ctx.getSystemService(AudioManager::class.java))
    private val music = MusicStopper(ctx)
    private val alarmVolume = AlarmVolume(ctx)
    private var musicWhenOver: Boolean? = null // tyst läge: spelades musik när man gick över?
    private var fastPause = false              // musiken pausad för att man kört PAUSE_MUSIC km/h över
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()

    private var job: Job? = null
    private var graceJob: Job? = null
    private var loudJob: Job? = null
    private var applied = 0         // senaste nivån till [apply]
    private var level = 0
    private var vibrateOn = true
    private var settings = Settings()
    private var overSince = 0L      // när man först kom över gränsen (0 = inte över)
    private var latestOver = 0
    private var sirenAt = 31
    private val clicker = Beeper(ctx.getSystemService(AudioManager::class.java))// förvarningens tick-tick, eget ljud bredvid varningen
    private var clickPeriod: Int? = null
    private val cameraBeeper = Beeper(ctx.getSystemService(AudioManager::class.java)) // fartkamerans dubbelpip, eget ljud
    private var cameraJob: Job? = null

    /**
     * [over] = km/h över gränsen + marginalen. [limit] = gränsen (för var sirenen börjar).
     * [early] = varningen kommer från uträknad fart (man gasar på) – då väntar den inte in GPS-skakningar.
     * [late] = man har passerat en lägre skylt som förvarnats om utan att ha saktat ner: larmar direkt
     * (inget uppehåll efter tickandet) och lika högt som "snabbare tickande larm" tills man är nere.
     */
    fun update(over: Int, s: Settings, limit: Int? = null, early: Boolean = false, late: Boolean = false) {
        settings = s
        sirenAt = Beeper.licenseOver(limit) - s.margin
        latestOver = over.coerceAtLeast(0)
        if (latestOver == 0) {
            overSince = 0L
            graceJob?.cancel(); graceJob = null
            loudJob?.cancel(); loudJob = null
            apply(0)
            return
        }
        clicks(null)
        val now = SystemClock.elapsedRealtime()
        if (overSince == 0L) {
            overSince = now
            loudJob?.cancel()
            loudJob = scope.launch { delay(LOUD_MS); if (latestOver > 0) apply(applied) }
        }
        val wait = GRACE_MS - (now - overSince)
        if (wait > 0 && !early && !late) {
            if (graceJob == null) graceJob = scope.launch { delay(wait); graceJob = null; apply(latestOver) }
            return
        }
        graceJob?.cancel(); graceJob = null
        apply(if (late) maxOf(latestOver, minOf(LATE_LEVEL, sirenAt - 1)) else latestOver)
    }

    /** Pip och tick-tick tysta medan rösten pratar. */
    // Förvarningens tick-tick sänks inte när rösten pratar: lägre gräns framme går före kommentarerna.
    fun duck(on: Boolean) { beeper.duck(on) }

    /** Ny volym från inställningarna. */
    fun refreshVolume() { beeper.refresh(); clicker.refresh() }

    /** Förvarning om lägre gräns: tick-tick var [periodMs] (null = tyst). Hörs bara när ingen varning pågår. */
    fun clicks(periodMs: Int?) {
        val p = if (latestOver > 0 || !settings.beep) null else periodMs
        clickPeriod = p   // samma takt: play gör inget, utom att byta ljudväg om mediavolymen ändrats
        clicker.play(p?.let { Beeper.click(it) })
    }

    /** Fartkamera framför: dubbelpipet en gång och en kort vibration. Under samtal hörs det bara i samtalet. */
    fun camera() {
        cameraJob?.cancel()
        cameraBeeper.stop()
        cameraJob = scope.launch {
            // Vibrerar det redan för att man kör för fort: låt kamerans hinna kännas och fortsätt sedan.
            val busy = level
            job?.cancel()
            vibrator?.cancel()
            vibrate(longArrayOf(0, 180, 120, 180), intArrayOf(0, 255, 0, 255), -1)
            if (busy > 0) job = scope.launch { delay(800); loop(busy, immediate = true) }
            cameraBeeper.play(Beeper.CAMERA)
            delay(CAMERA_MS)
            cameraBeeper.stop()
        }
    }

    private fun apply(over: Int) {
        applied = over
        // Tyst läge: spelas musik pausas den (inget pip) så länge man är över och fortsätter direkt man är under.
        // Spelas ingen musik piper det som vanligt.
        if (over <= 0) musicWhenOver = null
        else if (musicWhenOver == null) musicWhenOver = settings.silentOn && music.otherMusicPlaying()
        val pauseMusic = settings.silentOn && musicWhenOver == true
        // Från PAUSE_MUSIC km/h över pausas musiken helt (under det sänks den bara medan det piper).
        // Den fortsätter först när man är under gränsen igen.
        if (over <= 0) fastPause = false else if (over >= PAUSE_MUSIC) fastPause = true
        music.hold(pauseMusic || fastPause)
        val p = if (settings.beep && !pauseMusic) Beeper.pattern(over, sirenAt, settings.sound == SoundMode.TONE) else null
        // För fort länge: bara larm i mobilen, på full volym. Under samtal pipar det i samtalet som vanligt.
        beeper.loud = p != null && isLoud(overSince, SystemClock.elapsedRealtime()) && !beeper.inCall()
        if (beeper.loud) alarmVolume.raise()
        beeper.play(p)
        if (!beeper.loud) alarmVolume.restore()
        val newLevel = over.coerceIn(0, CONTINUOUS)
        if (newLevel == level && settings.vibrate == vibrateOn) return
        val rising = newLevel > level
        level = newLevel
        vibrateOn = settings.vibrate
        job?.cancel()
        vibrator?.cancel()
        if (newLevel == 0 || !settings.vibrate) return
        job = scope.launch { loop(newLevel, immediate = rising) }
    }

    private suspend fun loop(lvl: Int, immediate: Boolean) {
        if (!immediate) delay(intervalMs(lvl))
        if (lvl >= CONTINUOUS) {
            vibrateContinuous()
            return
        }
        while (true) {
            pulses(lvl)
            delay(intervalMs(lvl))
        }
    }

    private fun pulses(n: Int) {
        val timings = LongArray(n * 2) { if (it % 2 == 0) (if (it == 0) 0L else PULSE_OFF) else PULSE_ON }
        val amps = IntArray(n * 2) { if (it % 2 == 0) 0 else 255 }
        vibrate(timings, amps, -1)
    }

    private fun vibrateContinuous() = vibrate(longArrayOf(0, 600, 80), intArrayOf(0, 255, 0), 1)

    private fun vibrate(timings: LongArray, amps: IntArray, repeat: Int) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val effect = if (v.hasAmplitudeControl()) VibrationEffect.createWaveform(timings, amps, repeat)
        else VibrationEffect.createWaveform(timings, repeat)
        @Suppress("DEPRECATION")
        v.vibrate(effect, attrs)
    }

    fun release() {
        job?.cancel()
        graceJob?.cancel()
        loudJob?.cancel()
        vibrator?.cancel()
        scope.cancel()
        beeper.stop()
        alarmVolume.restore()
        clicker.stop()
        cameraBeeper.stop()
        music.hold(false)
        musicWhenOver = null
        fastPause = false
        clickPeriod = null
        level = 0
    }
}
