package se.dettmansfixeri.dukorforfort

import kotlin.math.atan2
import kotlin.math.hypot

/** En fartkamera (SWEREF 99 TM). [facing] = dit kameran tittar, alltså mot bilarna den mäter (grader från norr). */
data class Camera(val e: Double, val n: Double, val facing: Double)

/**
 * Hittar nästa fartkamera längs vägen man kör på, bara för kameror som mäter åt ens eget håll.
 * Listan kommer från Trafikverket (verktyg/hamta-kameror.mjs) och ligger i telefonen.
 */
object Cameras {
    /** Så långt före kameran (m) varnar appen. */
    const val WARN_DIST = 500.0
    /** Så långt från vägens mitt (m) kan en kamera stå. */
    private const val SIDE_M = 25.0
    /** Större sväng än så (grader) i en skarv räknas inte som att vägen fortsätter. */
    private const val MAX_TURN = 45.0
    /** Tittar kameran rakare än så mot bilarna är det säkert att den mäter dem. */
    private const val CLEAR = 120.0
    /** Några få kameror har en vinkel tvärs över vägen: då går det inte att veta, och appen varnar från båda hållen. */
    private const val UNCLEAR = 60.0

    /** Läser listan. null = trasig eller halv fil (då behålls den gamla). */
    fun parse(text: String): List<Camera>? {
        val lines = text.trim().lines()
        val head = lines.first().split(";")
        if (head.size != 2 || head[0] != "DKFK1") return null
        val list = lines.drop(1).map { l ->
            val v = l.split(";").map { it.trim().toDoubleOrNull() ?: return null }
            if (v.size != 3) return null
            Camera(v[0], v[1], v[2])
        }
        return list.takeIf { it.isNotEmpty() && it.size == head[1].toIntOrNull() }
    }

    class Hit(val camera: Camera, val distance: Double)

    /** Närmaste kameran framåt längs vägen, högst [maxDist] bort, eller null. */
    fun find(
        data: SpeedData, cameras: List<Camera>, road: SpeedData.Candidate,
        e: Double, n: Double, course: Double, maxDist: Double = WARN_DIST,
    ): Hit? {
        val close = cameras.filter { hypot(it.e - e, it.n - n) <= maxDist + SIDE_M }
        if (close.isEmpty()) return null
        // För varje kamera: där vägen går närmast den.
        val best = HashMap<Camera, DoubleArray>()   // avstånd från vägen, sträcka dit, vägens riktning
        follow(data, road, e, n, course, maxDist) { x0, y0, x1, y1, from ->
            val dx = x1 - x0; val dy = y1 - y0
            val l2 = dx * dx + dy * dy
            if (l2 > 0.0) for (c in close) {
                val raw = ((c.e - x0) * dx + (c.n - y0) * dy) / l2
                if (from == 0.0 && raw <= 0.0) continue   // redan passerad
                val t = raw.coerceIn(0.0, 1.0)
                val side = hypot(c.e - x0 - t * dx, c.n - y0 - t * dy)
                if (side < (best[c]?.get(0) ?: SIDE_M)) best[c] = doubleArrayOf(side, from + t * Math.sqrt(l2), bearing(dx, dy))
            }
        }
        return best.filter { (c, b) -> b[1] <= maxDist && measures(data, c, b[0], b[2]) }
            .minByOrNull { it.value[1] }?.let { Hit(it.key, it.value[1]) }
    }

    /** Mäter kameran bilar som kör åt [bearing] på vägen som ligger [side] meter från den? */
    private fun measures(data: SpeedData, c: Camera, side: Double, bearing: Double): Boolean {
        val diff = SpeedData.angleDiff(c.facing, bearing)
        if (diff < UNCLEAR) return false
        // Kameran hör till den närmaste vägen som den tittar längs med, inte till en korsande eller parallell väg intill.
        val roads = data.near(c.e, c.n, SIDE_M).map { r ->
            val with = SpeedData.angleDiff(c.facing, r.bearing)
            r.distance to when (r.direction) { 1 -> with; 2 -> 180.0 - with; else -> maxOf(with, 180.0 - with) }
        }
        val clear = roads.filter { it.second >= CLEAR }
        val nearest = clear.ifEmpty { roads.filter { it.second >= UNCLEAR } }.minOfOrNull { it.first } ?: return true
        return (clear.isEmpty() || diff >= CLEAR) && side <= nearest + 3.0
    }

    /**
     * Följer vägen framåt från (e, n), rakaste fortsättningen i varje skarv, och ger varje bit i färdriktningen
     * tillsammans med hur långt bort biten börjar.
     */
    internal fun follow(
        data: SpeedData, road: SpeedData.Candidate, e: Double, n: Double, course: Double, maxDist: Double,
        oneWay: Boolean = true, piece: (x0: Double, y0: Double, x1: Double, y1: Double, from: Double) -> Unit,
    ) {
        if (road.pts.size < 4) return
        // Närmaste bit och punkten på den.
        var bi = 0; var bt = 0.0; var bd = Double.MAX_VALUE
        for (i in 0 until road.pts.size / 2 - 1) {
            val x = road.pts[2 * i]; val y = road.pts[2 * i + 1]
            val dx = road.pts[2 * i + 2] - x; val dy = road.pts[2 * i + 3] - y
            val l2 = dx * dx + dy * dy
            if (l2 == 0.0) continue
            val t = (((e - x) * dx + (n - y) * dy) / l2).coerceIn(0.0, 1.0)
            val d = hypot(e - x - t * dx, n - y - t * dy)
            if (d < bd) { bd = d; bi = i; bt = t }
        }
        val p = road.pts
        val bx = p[2 * bi + 2] - p[2 * bi]; val by = p[2 * bi + 3] - p[2 * bi + 1]
        val fwd = SpeedData.angleDiff(course, bearing(bx, by)) < 90.0
        var x = p[2 * bi] + bt * bx; var y = p[2 * bi + 1] + bt * by
        var bear = if (fwd) bearing(bx, by) else bearing(-bx, -by)
        var dist = 0.0
        fun walk(points: List<Int>, q: DoubleArray) {
            for (i in points) {
                if (dist >= maxDist) return
                val nx = q[2 * i]; val ny = q[2 * i + 1]
                val len = hypot(nx - x, ny - y)
                if (len == 0.0) continue
                piece(x, y, nx, ny, dist)
                bear = bearing(nx - x, ny - y)
                dist += len; x = nx; y = ny
            }
        }
        walk(if (fwd) (bi + 1 until p.size / 2).toList() else (bi downTo 0).toList(), p)

        val seen = hashSetOf(road.id)
        while (dist < maxDist && seen.size < 40) {
            val (next, start) = data.near(x, y, SpeedData.END_TOL + 1.0).filter { it.id !in seen && it.pts.size >= 4 && (road.ramp || !it.ramp) }
                .flatMap { c -> listOf(c to true, c to false) }
                .filter { (c, s) ->
                    hypot((if (s) c.startE else c.endE) - x, (if (s) c.startN else c.endN) - y) <= SpeedData.END_TOL &&
                        !(oneWay && (c.direction == 1 && !s || c.direction == 2 && s))
                }
                .map { it to SpeedData.angleDiff(bear, entry(it.first, it.second)) }
                .filter { it.second <= MAX_TURN }.minByOrNull { it.second }?.first ?: return
            seen += next.id
            val last = next.pts.size / 2 - 1
            if (start) { x = next.startE; y = next.startN; walk((1..last).toList(), next.pts) }
            else { x = next.endE; y = next.endN; walk((last - 1 downTo 0).toList(), next.pts) }
        }
    }

    /** Riktningen in på sträckan från början ([start]) eller slutet. */
    private fun entry(c: SpeedData.Candidate, start: Boolean): Double {
        val p = c.pts
        val l = p.size
        return if (start) bearing(p[2] - p[0], p[3] - p[1]) else bearing(p[l - 4] - p[l - 2], p[l - 3] - p[l - 1])
    }

    private fun bearing(dx: Double, dy: Double) = (Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0
}

/** Håller reda på kameran man närmar sig, så att varje kamera bara piper en gång. */
class CameraWatch {
    /** Kameran framför bilen just nu (null = ingen, eller passerad). */
    var current: Camera? = null
        private set
    private var misses = 0
    private var movedAt = 0L
    private val warned = HashMap<Camera, Long>()

    /** Ingen kamera längre (GPS:en borta, avstängt, ingen väg). Glömmer inte vilka som redan pipit. */
    fun clear() { current = null; misses = 0 }

    /** Ny position ([now] i ms, [course] null = står nästan still). Sant om det är dags att pipa för en ny kamera. */
    fun update(data: SpeedData, cameras: List<Camera>, road: SpeedData.Candidate, e: Double, n: Double, course: Double?, now: Long): Boolean {
        // Står man i kö före kameran är kursen okänd: behåll symbolen.
        // Står man still länge (parkerat) släcks den, så att skärmen inte hålls tänd.
        if (course == null) {
            if (now - movedAt > STILL_MS) clear()
            return false
        }
        movedAt = now
        val hit = Cameras.find(data, cameras, road, e, n, course)?.camera
        if (hit == null) {
            // Ett enstaka GPS-hopp till en annan väg släcker inte symbolen, men en passerad kamera gör det direkt.
            val c = current ?: return false
            val rad = Math.toRadians(course)
            val passed = (c.e - e) * Math.sin(rad) + (c.n - n) * Math.cos(rad) <= 0
            if (passed || ++misses >= 3) clear()
            return false
        }
        misses = 0
        current = hit
        val last = warned[hit]
        warned[hit] = now   // räknas från senast den syntes, så att en kort kö inte ger nya pip
        return last == null || now - last > AGAIN_MS
    }

    private companion object {
        /** Samma kamera piper igen först när man varit borta från den så här länge. */
        const val AGAIN_MS = 3 * 60_000L
        const val STILL_MS = 2 * 60_000L
    }
}
