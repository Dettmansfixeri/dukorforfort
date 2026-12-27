package se.dettmansfixeri.dukorforfort

import android.content.Context
import android.media.AudioManager

/**
 * Höjer mobilens larmvolym till max medan man kört för fort länge och ställer sedan tillbaka den.
 * Den gamla volymen sparas på disk: stängs appen mitt i larmet ställs den tillbaka nästa gång,
 * så att väckarklockan inte blir kvar på max.
 */
class AlarmVolume(ctx: Context) {
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val prefs = ctx.getSharedPreferences("larmvolym", Context.MODE_PRIVATE)
    private var raised = false

    init { restore(leftover = true) }

    fun raise() {
        if (raised) return   // höjs en gång: sänker man själv under larmet får det vara så
        try {
            val a = audio ?: return
            raised = true
            val old = a.getStreamVolume(STREAM)
            val max = a.getStreamMaxVolume(STREAM)
            if (old < max) {
                prefs.edit().putInt(KEY, old).commit()
                a.setStreamVolume(STREAM, max, 0)
            }
            EventLog.note("LARMVOLYM: höjd från $old till ${a.getStreamVolume(STREAM)}/$max")
        } catch (e: Exception) {
            EventLog.note("LARMVOLYM: gick inte att höja (${e.message})")
        }
    }

    fun restore(leftover: Boolean = false) {
        if (!raised && !leftover) return
        raised = false
        try {
            val a = audio ?: return
            val old = prefs.getInt(KEY, -1)
            if (old < 0) return
            // Har man själv ändrat volymen under larmet behålls den.
            if (a.getStreamVolume(STREAM) == a.getStreamMaxVolume(STREAM)) a.setStreamVolume(STREAM, old, 0)
            prefs.edit().remove(KEY).commit()
        } catch (e: Exception) { }
    }

    private companion object {
        const val STREAM = AudioManager.STREAM_ALARM
        const val KEY = "fore"
    }
}
