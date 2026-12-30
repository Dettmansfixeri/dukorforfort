package se.dettmansfixeri.dukorforfort

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.atan2
import kotlin.math.hypot

/** Fartkamerorna mot de riktiga vägarna: rätt håll varnar, fel håll är tyst. */
class CamerasTest {
    private fun data(): SpeedData {
        val f = File("../../data/hastigheter.bin")
        assumeTrue("data/hastigheter.bin saknas", f.exists())
        return SpeedData.open(f)!!
    }
    private fun cameras(): List<Camera> {
        val f = File("../../data/kameror.txt")
        assumeTrue("data/kameror.txt saknas", f.exists())
        return Cameras.parse(f.readText())!!
    }

    private class Point(val e: Double, val n: Double, val course: Double, val dist: Double)

    /** Punkter längs vägen bort från kameran åt [away], med kursen [toward] kameran eller bort från den. */
    private fun points(data: SpeedData, c: Camera, away: Double, toward: Boolean): List<Point> {
        val road = data.near(c.e, c.n, 25.0).filter { r ->
            val a = SpeedData.angleDiff(away, r.bearing); minOf(a, 180 - a) <= 45
        }.minByOrNull { it.distance } ?: return emptyList()
        val out = ArrayList<Point>()
        Cameras.follow(data, road, c.e, c.n, away, 600.0, oneWay = false) { x0, y0, x1, y1, from ->
            val l = hypot(x1 - x0, y1 - y0)
            var s = Math.ceil(from / 25) * 25
            while (s < from + l) {
                val t = (s - from) / l
                val b = Math.toDegrees(if (toward) atan2(x0 - x1, y0 - y1) else atan2(x1 - x0, y1 - y0))
                out += Point(x0 + t * (x1 - x0), y0 + t * (y1 - y0), (b + 360) % 360, s)
                s += 25
            }
        }
        return out
    }

    private fun roadAt(data: SpeedData, p: Point) = data.near(p.e, p.n, 25.0).filter {
        val d = SpeedData.angleDiff(p.course, it.bearing)
        when (it.direction) { 1 -> d < 90; 2 -> d > 90; else -> true }
    }.minByOrNull { val d = SpeedData.angleDiff(p.course, it.bearing); it.distance + minOf(d, 180 - d) / 3 }

    @Test fun lasListan() {
        assertEquals(listOf(Camera(1.0, 2.0, 140.0)), Cameras.parse("DKFK1;1\n1;2;140\n"))
        assertNull(Cameras.parse("DKFK1;2\n1;2;140\n"))     // halv fil
        assertNull(Cameras.parse("<html>fel</html>"))
        assertNull(Cameras.parse("DKFK1;1\n1;2;x\n"))
        assertNull(Cameras.parse(""))
    }

    @Test fun kameranILundNorrgaende() {
        val data = data(); val all = cameras()
        val c = all.minByOrNull { hypot(it.e - 542888, it.n - 6704918) }!!
        assertEquals(140.0, c.facing, 0.0)
        // Söderifrån: varnar.
        val south = points(data, c, c.facing, toward = true).first { it.dist == 400.0 }
        val hit = Cameras.find(data, all, roadAt(data, south)!!, south.e, south.n, south.course)
        assertEquals(c, hit?.camera)
        assertEquals(400.0, hit!!.distance, 20.0)
        // Norrifrån: tyst.
        val north = points(data, c, (c.facing + 180) % 360, toward = true).first { it.dist == 300.0 }
        assertNull(Cameras.find(data, listOf(c), roadAt(data, north)!!, north.e, north.n, north.course))
    }

    @Test fun allaKamerorRattHall() {
        val data = data(); val all = cameras()
        var asked = 0; var found = 0; var wrongAsked = 0; var wrong = 0; var early = 0
        for (c in all) {
            for (p in points(data, c, c.facing, toward = true).filter { it.dist == 450.0 || it.dist == 200.0 }) {
                val r = roadAt(data, p) ?: continue
                asked++; if (Cameras.find(data, listOf(c), r, p.e, p.n, p.course) != null) found++
            }
            // Från andra hållet, och efter att den passerats.
            for (p in points(data, c, (c.facing + 180) % 360, toward = true).filter { it.dist == 200.0 }) {
                val r = roadAt(data, p) ?: continue
                wrongAsked++; if (Cameras.find(data, listOf(c), r, p.e, p.n, p.course) != null) wrong++
            }
            for (p in points(data, c, (c.facing + 180) % 360, toward = false).filter { it.dist == 50.0 }) {
                val r = roadAt(data, p) ?: continue
                if (Cameras.find(data, listOf(c), r, p.e, p.n, p.course) != null) early++
            }
        }
        println("rätt håll: $found av $asked, fel håll: $wrong av $wrongAsked, efter passering: $early")
        assertTrue("rätt håll: $found av $asked", asked > 4000 && found > asked * 0.97)
        assertTrue("fel håll: $wrong av $wrongAsked", wrongAsked > 2000 && wrong < wrongAsked * 0.01)
        assertTrue("efter passering: $early", early < all.size * 0.01)
    }

    @Test fun piperEnGangOchSlocknar() {
        val data = data(); val all = cameras()
        val c = all.minByOrNull { hypot(it.e - 542888, it.n - 6704918) }!!
        val w = CameraWatch()
        var beeps = 0; var now = 0L; var shownAt = 0.0
        fun go(p: Point, course: Double? = p.course) {
            now += 1000
            if (w.update(data, listOf(c), roadAt(data, p)!!, p.e, p.n, course, now)) { beeps++; shownAt = p.dist }
        }
        val before = points(data, c, c.facing, toward = true).sortedByDescending { it.dist }
        before.filter { it.dist > 100 }.forEach { go(it) }
        assertEquals(1, beeps); assertTrue("$shownAt", shownAt in 450.0..500.0)
        repeat(100) { go(before.last { it.dist > 100 }, null) }   // kö i drygt en och en halv minut
        assertNotNull(w.current)
        before.filter { it.dist in 1.0..100.0 }.forEach { go(it) }
        assertNotNull(w.current)
        points(data, c, (c.facing + 180) % 360, toward = false).first { it.dist == 25.0 }.let { go(it) }
        assertNull(w.current)
        assertEquals(1, beeps)
        // Parkerad före kameran: symbolen släcks efter två minuter.
        now += 600_000
        go(before.first { it.dist == 300.0 })
        assertNotNull(w.current)
        repeat(130) { go(before.first { it.dist == 300.0 }, null) }
        assertNull(w.current)
    }

    @Test fun pipOchVibrationLastaPa() {
        val s = Settings(beep = false, vibrate = false, sound = SoundMode.SILENT)
        assertEquals(s, s.checked())
        val on = s.copy(cameras = true).checked()
        assertTrue(on.beep && on.vibrate); assertFalse(on.silentOn)
    }
}
