package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ProgressTest {
    private fun stats(points: Int = 0, workouts: Int = 0, bestWake: Int = 0, focusMin: Int = 0) =
        Stats(points, workouts, 0, bestWake, 0, 0, 0, 0, focusMin, 0, 0)

    @Test fun levels() {
        assertEquals(1, Levels.of(0).level)
        assertEquals(1, Levels.of(499).level)
        assertEquals(2, Levels.of(500).level)          // 500 para o nível 2
        assertEquals(3, Levels.of(500 + 750).level)    // +750 para o nível 3
        val i = Levels.of(600)
        assertEquals(100, i.into)
        assertEquals(650, i.left)
        assertEquals("Desperto", i.name)
        assertEquals("Mito", Levels.of(1_000_000).name) // não rebenta depois do último nome
        assertEquals(1, Levels.of(-50).level)
    }

    @Test fun medals() {
        val s = stats(points = 1200, workouts = 1, bestWake = 7)
        val won = Medals.newlyWon(s, emptySet()).map { it.id }.toSet()
        assertTrue("treino1" in won && "acordar3" in won && "acordar7" in won && "pts1000" in won)
        assertTrue("acordar30" !in won && "pts10000" !in won)
        assertTrue(Medals.newlyWon(s, won).isEmpty())   // não ganha duas vezes
        assertEquals(Medals.ALL.size, Medals.ALL.map { it.id }.toSet().size)
    }

    @Test fun focusPoints() {
        assertEquals(75, Focus.points(25))
        assertEquals(270, Focus.points(90))
    }

    @Test fun mindfulPutsTodoFirst() {
        val p = Mindful.phrases(trainedToday = false, missionsLeft = 2, duolingoLeft = 5)
        assertTrue(p[0].contains("treinaste"))
        assertTrue(p[1].contains("2 missões"))
        assertTrue(p[2].contains("Duolingo"))
        val done = Mindful.phrases(true, 0, 0)
        assertTrue(done.none { it.contains("treinaste") || it.contains("Duolingo") })
        assertTrue(Mindful.phrases(true, 1, 0)[0].contains("1 missão "))
    }

    @Test fun insights() {
        val d0 = LocalDate.of(2026, 12, 1)
        val energy = (0L until 8).associate { d0.plusDays(it) to if (it % 2 == 1L) 5L else 2L }
        // treinou nos dias pares → manhãs ímpares com energia 5
        val trained = (0L until 8 step 2).map { d0.plusDays(it) }.toSet()
        val f = Insights.findings(energy, mapOf("Treinar" to trained)).single()
        assertEquals(5.0, f.with, 0.01)
        assertEquals(2.0, f.without, 0.01)
        assertTrue(Insights.findings(energy, mapOf("Pouco" to setOf(d0))).isEmpty())
        assertEquals("3,3", Insights.fmt(10 / 3.0))

        val sleep = (0L until 8).associate { d0.plusDays(it) to if (it % 2 == 1L) 480L else 360L }
        val s = Insights.sleepFinding(energy, sleep)!!
        assertEquals(5.0, s.with, 0.01)
        assertNull(Insights.sleepFinding(energy, emptyMap()))
    }

    @Test fun focusAndPassRules() {
        val blocked = setOf("com.instagram.android")
        val v = { pkg: String, h: Int, allowed: Set<String>, pass: Long ->
            BlockRules.decide(pkg, blocked, h, 0, 0L, focus = allowed.isNotEmpty() || pkg == "x", focusAllowed = allowed, passMs = pass)
        }
        // foco: tudo fechado menos as permitidas
        assertEquals(BlockRules.Verdict.FOCUS, v("com.whatsapp", 15, setOf("com.spotify.music"), 0L))
        assertEquals(BlockRules.Verdict.ALLOWED, v("com.spotify.music", 15, setOf("com.spotify.music"), 0L))
        // uma app bloqueada permitida no foco continua fechada à noite
        assertEquals(BlockRules.Verdict.NIGHT, v("com.instagram.android", 23, setOf("com.instagram.android"), 0L))
        // o telefone e o LOCK Down nunca fecham
        assertEquals(BlockRules.Verdict.ALLOWED, v("pt.lockdown.app", 15, setOf("com.spotify.music"), 0L))
        // passe da loja: abre de dia sem minutos, nunca à noite
        assertEquals(BlockRules.Verdict.PASS, BlockRules.decide("com.instagram.android", blocked, 15, 0, 0L, passMs = 60_000L))
        assertEquals(BlockRules.Verdict.NIGHT, BlockRules.decide("com.instagram.android", blocked, 23, 0, 0L, passMs = 60_000L))
        // hora em manual: as bloqueadas ficam fechadas mesmo de dia e com minutos; as outras abrem
        assertEquals(BlockRules.Verdict.CLOCK, BlockRules.decide("com.instagram.android", blocked, 15, 0, 60_000L, clockOk = false))
        assertEquals(BlockRules.Verdict.ALLOWED, BlockRules.decide("com.whatsapp", blocked, 15, 0, 0L, clockOk = false))
    }

    @Test fun levelDiscount() {
        val today = LocalDate.of(2026, 12, 17)
        // pouco histórico: ritmo mínimo de 300/dia
        assertEquals(LevelDiscount.MIN_RATE, LevelDiscount.rate(emptyMap(), today))
        assertEquals(600, LevelDiscount.rate((1L..14L).associate { today.minusDays(it) to 600L }, today))
        // nível 3 pede 750 pontos; a 300/dia espera-se 2,5 dias
        val day = 86_400_000L
        assertEquals(10, LevelDiscount.of(3, 0L, (2.5 * day).toLong(), 300).percent)
        assertEquals(25, LevelDiscount.of(3, 0L, day, 300).percent)
        assertEquals(15, LevelDiscount.of(3, 0L, (1.8 * day).toLong(), 300).percent)
        assertEquals(5, LevelDiscount.of(3, 0L, 3 * day, 300).percent)
        assertEquals(2, LevelDiscount.of(3, 0L, 10 * day, 300).percent)
        assertEquals(270, LevelDiscount.price(300, 10))
        assertEquals(1, LevelDiscount.price(1, 10))
        assertEquals(300, LevelDiscount.price(300, 0))
    }

    @Test fun aiIdeas() {
        val got = Ideas.parse("```json\n[{\"nome\":\"Ir à praia\",\"pontos\":900},{\"nome\":\"\",\"pontos\":5}," +
            "{\"nome\":\"ir à praia\",\"pontos\":100},{\"nome\":\"Gelado\",\"pontos\":-3}]\n```")
        assertEquals(listOf("Ir à praia" to 900), got)
        assertTrue(Ideas.parse("não sei").isEmpty())
    }
}
