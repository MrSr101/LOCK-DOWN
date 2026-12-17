package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class LinksTest {
    private val zone = ZoneId.of("Europe/Lisbon")
    private fun at(h: Int, m: Int = 0, day: Int = 16) = LocalDateTime.of(2026, 12, day, h, m).atZone(zone).toInstant().toEpochMilli()
    private val now = at(20)
    private fun ride(id: String, from: Long, to: Long, min: Int, km: Double? = null, pkg: String = "pt.rotacurva.app") =
        LinkReport(pkg, id, "mota", from, to, min, km)

    @Test fun oneHourOfRidingIs300Points() {
        val r = ride("t1", at(10), at(11, 10), 60, 55.0)
        assertNull(Links.problem(r, now))
        val c = Links.credit(r, emptyList(), zone)
        assertEquals(Links.ACCEPTED, c.status)
        assertEquals(300, c.points)
    }

    @Test fun rejectsNonsense() {
        assertNotNull(Links.problem(ride("a", at(10), at(9), 10), now))                 // fim antes do início
        assertNotNull(Links.problem(ride("a", at(21), at(22), 30), now))                // no futuro
        assertNotNull(Links.problem(ride("a", at(10, day = 1), at(11, day = 1), 30), now)) // mais de 7 dias
        assertNotNull(Links.problem(ride("a", at(1), at(15), 300), now))               // mais de 12 h
        assertNotNull(Links.problem(ride("a", at(10), at(11), 90), now))               // mais minutos do que o tempo
        assertNotNull(Links.problem(ride("a", at(10), at(11), 60, 2.0), now))          // 2 km/h: a pé
        assertNotNull(Links.problem(ride("a", at(10), at(11), 60, 400.0), now))        // 400 km/h
        assertNotNull(Links.problem(ride("", at(10), at(11), 60), now))                // sem id
        assertNotNull(Links.problem(LinkReport("x", "a", "voar", at(10), at(11), 60, null), now))
    }

    @Test fun sameRideNeverCountsTwice() {
        val r = ride("t1", at(10), at(11), 60)
        val done = listOf(LinkDone(r.key, "mota", r.start, r.end, 60, 300))
        assertEquals(Links.REPEATED, Links.credit(r, done, zone).status)
        // a mesma viagem com outro id (ou de outra app) também não
        assertEquals(Links.REPEATED, Links.credit(ride("outro", at(10), at(11), 60, pkg = "x"), done, zone).status)
        // meia sobreposta: só conta a outra metade
        val half = Links.credit(ride("t2", at(10, 30), at(11, 30), 60), done, zone)
        assertEquals(30, half.minutes)
        assertEquals(150, half.points)
    }

    @Test fun dailyMaximum() {
        val done = listOf(LinkDone("a/1", "mota", at(6), at(11), 300, 1500))
        val c = Links.credit(ride("t3", at(12), at(14), 120), done, zone)
        assertEquals(60, c.minutes)  // 6 h por dia: faltava 1 h
        assertEquals(Links.LIMIT, Links.credit(ride("t4", at(15), at(16), 60),
            done + LinkDone("a/2", "mota", at(12), at(13), 60, 300), zone).status)
        // no dia seguinte volta a contar
        assertEquals(Links.ACCEPTED, Links.credit(ride("t5", at(10, day = 17), at(11, day = 17), 60), done, zone).status)
    }

    @Test fun encodeDecode() {
        val r = ride("t|1;x", at(10), at(11), 60, 42.5)
        val back = Links.decodeReport(Links.encode(r))!!
        assertEquals(42.5, back.km!!, 0.001)
        assertEquals(60, back.minutes)
        assertEquals(null, Links.decodeReport(Links.encode(ride("t", at(10), at(11), 60)))!!.km)
        val d = LinkDone("p/t", "mota", 1L, 2L, 3, 4)
        assertEquals(d, Links.decodeDone(Links.encode(d)))
        val a = LinkApp("pt.rotacurva.app", "Rota|Curva", LinkApp.WAITING, 10, 5L, setOf("mota"))
        val a2 = LinkApp.decode(a.encode())!!
        assertEquals("Rota Curva", a2.name)
        assertEquals(setOf("mota"), a2.types)
        assertEquals(true, a2.waiting)
    }
}
