package se.dettmansfixeri.dukorforfort

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Spelar varningspipet som en slinga på en sekund, tätare ju mer för fort man kör.
 * Tonen stiger ett halvtonsteg för varje km/h över (660 Hz vid 1 km/h, en oktav högre vid 13).
 *
 *   1–2 km/h över  → ett pip i sekunden
 *   3–4            → två pip i sekunden
 *   5–7            → tre pip i sekunden
 *   8–10           → fyra pip i sekunden
 *   11–15          → tickande larm
 *   16–30          → snabbare tickande larm
 *   31+            → siren utan paus (körkortsgränsen; 21+ på vägar med gräns 30 eller lägre)
 *
 * Tonläget: i stället för pip en jämn ton utan paus, med samma tonhöjd per km/h.
 * Förvarningen (lägre gräns längre fram) spelas som ett dubbelklick, "tick-tick".
 *
 * [audio] satt: medan det piper sänks annat ljud (musik, radio), som när rösten pratar.
 */
class Beeper(private val audio: AudioManager? = null) {

    /**
     * Ett ljudmönster som upprepas var [periodMs]: [count] pip, [hz] tonhöjd, [ms] längd på varje pip.
     * 0 pip = siren. [tone] = jämn ton utan paus. [spacingMs] > 0 = pipen tätt efter varandra i början.
     */
    data class Pattern(
        val count: Int, val hz: Double, val ms: Int, val text: String,
        val tone: Boolean = false, val periodMs: Int = 1000, val spacingMs: Int = 0,
        /** Tonhöjden på vartannat pip (null = samma), t.ex. fartkamerans låg–hög. */
        val hz2: Double? = null,
    )

    companion object {
        private const val RATE = 22050
        /** Volym medan rösten pratar: tyst, annars dränker pipet rösternas första stavelse. */
        private const val DUCK = 0f
        /** Pipets styrka. Rösterna är utjämnade till −16 LUFS och blev mycket svagare än ett pip för fullt (ca −10 dB). */
        private const val LEVEL = 0.3f
        /** Mediavolym under så här stor del av max: pipet går på larmvolymen i stället. */
        private const val MEDIA_LOW = 0.5
        private val SIREN = Pattern(0, 0.0, 0, "siren utan paus")

        /** Pågår ett samtal (vanligt eller via app, t.ex. WhatsApp)? */
        fun inCall(a: AudioManager?): Boolean = try {
            a?.mode == AudioManager.MODE_IN_CALL || a?.mode == AudioManager.MODE_IN_COMMUNICATION
        } catch (e: Exception) { false }

        /** Lägsta tonen (1 km/h över). Tonen stiger ett halvtonsteg för varje km/h, upp till [TOP_OVER]. */
        private const val BASE_HZ = 660.0
        private const val TOP_OVER = 24

        /** Tonhöjd för [over] km/h över: ett halvtonsteg högre för varje km/h (660 Hz → 2640 Hz vid 25+). */
        fun hz(over: Int): Double = BASE_HZ * Math.pow(2.0, (over.coerceIn(1, TOP_OVER + 1) - 1) / 12.0)

        /** Körkortsgränsen: 31 km/h över, eller 21 över på väg med gräns 30 eller lägre. */
        fun licenseOver(limit: Int?): Int = if (limit != null && limit <= 30) 21 else 31

        /**
         * Mönstret för [over] km/h över (inklusive marginal). [sirenAt] = när sirenen tar över,
         * räknat på samma sätt. [tone] = tonläget.
         */
        fun pattern(over: Int, sirenAt: Int = 31, tone: Boolean = false): Pattern? = when {
            over <= 0 -> null
            over >= sirenAt -> SIREN
            tone -> Pattern(1, Math.round(hz(over)).toDouble(), 0, "jämn ton", tone = true)
            over <= 2 -> Pattern(1, hz(over), 140, "ett pip i sekunden")
            over <= 4 -> Pattern(2, hz(over), 120, "två pip i sekunden")
            over <= 7 -> Pattern(3, hz(over), 100, "tre pip i sekunden")
            over <= 10 -> Pattern(4, hz(over), 90, "fyra pip i sekunden")
            over <= 15 -> Pattern(8, hz(over), 35, "tickande larm")
            else -> Pattern(12, hz(over), 28, "snabbare tickande larm")
        }

        /** Förvarningens dubbelklick, upprepat var [periodMs]. */
        fun click(periodMs: Int): Pattern = Pattern(2, 2000.0, 14, "tick-tick", periodMs = periodMs, spacingMs = 130)

        /** Fartkamera: ett lågt och ett högt pip, går inte att blanda ihop med pipet för för fort (spelas en gång). */
        val CAMERA = Pattern(2, 880.0, 130, "fartkamera", spacingMs = 190, hz2 = 1320.0)

        /** En sekund ljud för mönstret, 16 bit mono. */
        fun render(p: Pattern): ShortArray {
            val out = ShortArray(RATE * p.periodMs / 1000)
            val amp = 0.8 * Short.MAX_VALUE
            if (p.count == 0) {
                // Siren: tonen glider 700 → 1500 → 700 Hz under en sekund.
                var phase = 0.0
                for (i in out.indices) {
                    val t = i.toDouble() / RATE
                    val hz = 1100.0 - 400.0 * kotlin.math.cos(2 * PI * t)
                    phase += 2 * PI * hz / RATE
                    out[i] = (amp * sin(phase)).toInt().toShort()
                }
                return out
            }
            if (p.tone) {
                // Heltal Hz på en sekund = hela svängningar, så slingan går runt utan klick.
                for (i in out.indices) out[i] = (0.6 * amp * sin(2 * PI * p.hz * i / RATE)).toInt().toShort()
                return out
            }
            val len = RATE * p.ms / 1000
            val fade = min(len / 4, RATE * 4 / 1000)   // mjuk början och slut, inget klick
            for (b in 0 until p.count) {
                val hz = if (b % 2 == 1) p.hz2 ?: p.hz else p.hz
                val start = if (p.spacingMs > 0) RATE * b * p.spacingMs / 1000 else out.size * b / p.count
                for (k in 0 until len) {
                    val env = when {
                        k < fade -> k.toDouble() / fade
                        k > len - fade -> (len - k).toDouble() / fade
                        else -> 1.0
                    }
                    out[start + k] = (amp * env * sin(2 * PI * hz * k / RATE)).toInt().toShort()
                }
            }
            return out
        }
    }

    private var track: AudioTrack? = null
    /** Begäran som sänker annat ljud medan det piper (null = ingen). */
    private var focus: AudioFocusRequest? = null
    private val focusListener = AudioManager.OnAudioFocusChangeListener { }
    private var playing: Pattern? = null
    /** Spelas pipet som larm (ingen röst)? Då full styrka, larmvolymen styr. */
    private var alarm = false
    /** Spelas pipet i samtalsljudet (samtal pågår)? */
    private var call = false
    /** Volym i procent av standard (null = inställningen). Provlyssningen i inställningarna sätter den. */
    var volume: Int? = null
    /** Ljudvägen (null = inställningen). Provlyssningen i inställningarna sätter den. */
    var output: BeepOutput? = null
    /** För fort länge (se [Warner.LOUD_MS]): pipet går bara som larm i mobilen, med full styrka. */
    var loud = false
    private var playedLoud = false
    /** Vanliga pipet i bilen medan larmet går i mobilen (null = inget). */
    private var extra: AudioTrack? = null
    private fun levelFor(asAlarm: Boolean) = if (asAlarm && loud) 1f else
        ((if (asAlarm) 1f else LEVEL) * (volume ?: SpeedTracker.settings.value.beepVolume) / 100f).coerceIn(0f, 1f)

    fun inCall(): Boolean = inCall(audio)

    /** Tar in en ändrad volym direkt, även mitt i ett pip. */
    fun refresh() = duck(ducked)

    /** Byter till mönstret (null = tyst). Gör inget om samma mönster redan spelas. */
    fun play(p: Pattern?) {
        // Samma mönster: gör inget, utom när mediavolymen dragits över eller under gränsen – då byts ljudvägen direkt.
        // Samma sak när ett samtal börjar eller slutar.
        if (p == playing && (p == null || (alarm == (!inCall(audio) && wantAlarm()) && call == inCall(audio) && playedLoud == loud))) return
        if (p == null) { stop(); return }
        stopTrack()   // byter mönster: musiken ligger kvar sänkt, ingen kort topp emellan
        try {
            val pcm = render(p)
            // Vanligt ljud: samma ljudväg som rösten (navigering). Som larm går pipet både till telefonen och bilens
            // Bluetooth, och när rösten startar kan Android byta väg så att första stavelsen försvinner.
            // Larm: larmvolymen, hörs även när mediavolymen är nere.
            // Mediavolymen nerdragen under 50 %: pipet går som larm ändå, så att det hörs.
            // Under samtal: pipet går i samtalsljudet, alltså dit samtalet går (bilen eller hörlurarna),
            // aldrig som larm i mobilens högtalare och utan att sänka annat ljud.
            call = inCall(audio)
            if (call) stop()   // släpp en begäran som sänker annat ljud, om samtalet började mitt i ett pip
            alarm = !call && wantAlarm()
            playedLoud = loud
            val t = build(pcm, alarm).also { track = it }
            // Gick över till larm för att mediavolymen är nere: det vanliga pipet hörs i bilen samtidigt.
            val e = if (alarm && !loud && (output ?: SpeedTracker.settings.value.beepOutput) != BeepOutput.ALARM)
                build(pcm, false).also { extra = it } else null
            t.play()
            e?.play()
            // I markeringen syns vilken väg pipet tog och vad mobilen säger att mediavolymen är.
            EventLog.note("PIP: ${p.text} · " + (if (call) "i samtalet" else if (alarm) (if (loud) "larm i mobilen, full volym" else "larm i mobilen") else "vanligt ljud") +
                (if (e != null) " + vanligt i bilen" else "") + " · media ${mediaText()}")
            playing = p
            // Sänk musiken medan det piper. Den går upp igen när pipet slutar (se stop).
            if (focus == null && !call) audio?.let { a ->
                focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes((e ?: t).audioAttributes)
                    // Egen lyssnare: utan den räknar Android alla appens begäranden som en och samma,
                    // och när pipet slutade släpptes även röstens – musiken gick upp mitt i klippet.
                    .setOnAudioFocusChangeListener(focusListener).build()
                    .also { a.requestAudioFocus(it) }
            }
        } catch (e: Exception) {
            stop()
        }
    }

    /** Ett spår som upprepar [pcm]. [asAlarm] = larmvolymen, bara i mobilens högtalare. */
    private fun build(pcm: ShortArray, asAlarm: Boolean): AudioTrack {
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(when {
                    call -> AudioAttributes.USAGE_VOICE_COMMUNICATION   // samma väg som samtalet
                    asAlarm -> AudioAttributes.USAGE_ALARM
                    else -> AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                }).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        // Larm: bara i mobilens egen högtalare. Spelas det även i bilen eller hörlurar räknar Android det som
        // ett ljud och håller nere det till mediavolymen (skydd mot höga ljud i öronen) – då blir det svagt även i mobilen.
        if (asAlarm) speaker()?.let { t.setPreferredDevice(it) }
        t.write(pcm, 0, pcm.size)
        t.setLoopPoints(0, pcm.size, -1)
        t.setVolume(if (ducked) DUCK else levelFor(asAlarm))
        return t
    }

    /** Mobilens inbyggda högtalare (null = hittas inte, då väljer Android själv). */
    private fun speaker(): AudioDeviceInfo? = try {
        audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    } catch (e: Exception) { null }

    /** Larmvägen: vald i inställningarna, eller vanligt ljud med mediavolymen nerdragen. */
    private fun wantAlarm(): Boolean =
        loud || (output ?: SpeedTracker.settings.value.beepOutput) == BeepOutput.ALARM || mediaLow()

    /** Står mediavolymen under [MEDIA_LOW] av max? (Utan [audio] vet vi inte: nej.) */
    private fun mediaLow(): Boolean = try {
        val a = audio ?: return false
        val max = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        max > 0 && a.getStreamVolume(AudioManager.STREAM_MUSIC) < max * MEDIA_LOW
    } catch (e: Exception) { false }

    /** Mediavolymen som mobilen anger den, t.ex. "6/15". */
    private fun mediaText(): String = try {
        audio?.let { "${it.getStreamVolume(AudioManager.STREAM_MUSIC)}/${it.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}" } ?: "?"
    } catch (e: Exception) { "?" }

    /** Sänker volymen (t.ex. medan rösten pratar). */
    fun duck(on: Boolean) {
        ducked = on
        try { track?.setVolume(if (on) DUCK else levelFor(alarm)) } catch (e: Exception) { }
        try { extra?.setVolume(if (on) DUCK else levelFor(false)) } catch (e: Exception) { }
    }
    private var ducked = false

    /** Tystnar och låter annat ljud gå upp igen. */
    fun stop() {
        stopTrack()
        focus?.let { try { audio?.abandonAudioFocusRequest(it) } catch (e: Exception) { } }
        focus = null
    }

    private fun stopTrack() {
        try { track?.stop() } catch (e: Exception) { }
        track?.release()
        track = null
        try { extra?.stop() } catch (e: Exception) { }
        extra?.release()
        extra = null
        playing = null
    }
}
