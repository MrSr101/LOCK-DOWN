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
        // 15 000 × nível^1,5 (arredondado a 1000): 15 000, 42 000, 78 000…
        assertEquals(15_000, Levels.need(1))
        assertEquals(42_000, Levels.need(2))
        assertEquals(78_000, Levels.need(3))
        assertEquals(1, Levels.of(0).level)
        assertEquals(1, Levels.of(14_999).level)
        assertEquals(1, Levels.of(8500).level)          // 2 dias de pontos já não chegam ao nível 2
        assertEquals(2, Levels.of(15_000).level)
        assertEquals(3, Levels.of(15_000 + 42_000).level)
        val i = Levels.of(15_100)
        assertEquals(100, i.into)
        assertEquals(41_900, i.left)
        assertEquals("Desperto", i.name)
        assertEquals(9, Levels.of(1_664_999).level)
        assertEquals(10, Levels.of(1_665_000).level)     // nível 10 ≈ 1,7 milhões
        assertEquals("Imortal", Levels.of(100_000_000).name) // não rebenta depois do último nome
        assertEquals(1, Levels.of(-50).level)
    }

    @Test fun medals() {
        val s = stats(points = 6000, workouts = 5, bestWake = 14)
        val up = Medals.upgrades(s, emptyMap()).associate { (m, t) -> m.id to t }
        assertEquals(0, up["treinos"])     // 5 treinos = Plástico
        assertEquals(2, up["acordar"])     // 14 dias = Bronze
        assertEquals(0, up["pontos"])
        assertTrue("nivel" !in up && "fogo" !in up)
        assertTrue(Medals.upgrades(stats(points = 1200, workouts = 1, bestWake = 2), emptyMap()).isEmpty()) // 1.º dia: nada
        assertTrue(Medals.upgrades(s, up).isEmpty())   // não ganha duas vezes
        assertEquals(1, Medals.upgrades(stats(points = 6000, workouts = 15, bestWake = 14), up).size) // 15 treinos: Madeira
        assertEquals(12, Medals.TIERS.size)
        assertEquals("Godlike", Medals.TIERS.last())
        assertEquals(Medals.ALL.size, Medals.ALL.map { it.id }.toSet().size)
        for (m in Medals.ALL) {
            assertEquals(m.id, 12, m.goals.size)
            assertTrue(m.id, m.goals.zipWithNext().all { (a, b) -> b > a })
        }
        assertEquals(1 to 3, Medals.progress(Medals.ALL.first { it.id == "acordar" }, stats(bestWake = 1)))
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

    @Test fun holidayRules() {
        val V = BlockRules.Verdict.values().associateBy { it.name }
        // de dia: livre
        assertEquals(V["ALLOWED"], BlockRules.holiday(V["NO_TIME"]!!, 0L, 0L, night = false, accepted = false))
        assertEquals(V["ALLOWED"], BlockRules.holiday(V["SPENDING"]!!, 60_000L, 0L, night = false, accepted = false))
        // à noite: aviso primeiro, depois gasta minutos; sem minutos não abre
        assertEquals(V["HOLIDAY"], BlockRules.holiday(V["NIGHT"]!!, 60_000L, 0L, night = true, accepted = false))
        assertEquals(V["SPENDING"], BlockRules.holiday(V["NIGHT"]!!, 60_000L, 0L, night = true, accepted = true))
        assertEquals(V["NO_TIME"], BlockRules.holiday(V["NIGHT"]!!, 0L, 0L, night = true, accepted = true))
        assertEquals(V["PASS"], BlockRules.holiday(V["NIGHT"]!!, 0L, 60_000L, night = true, accepted = true))
        // o resto (foco, missão em atraso…) não muda
        assertEquals(V["FOCUS"], BlockRules.holiday(V["FOCUS"]!!, 60_000L, 0L, night = true, accepted = true))
    }

    @Test fun levelDiscount() {
        val today = LocalDate.of(2026, 12, 17)
        // pouco histórico: ritmo mínimo de 1000/dia (um dia com as missões todas)
        assertEquals(LevelDiscount.MIN_RATE, LevelDiscount.rate(emptyMap(), today))
        assertEquals(1000, LevelDiscount.rate((1L..14L).associate { today.minusDays(it) to 600L }, today))
        assertEquals(2000, LevelDiscount.rate((1L..14L).associate { today.minusDays(it) to 2000L }, today))
        // os dias antes de ter a app não contam como zero: 2 dias com 3000 e 5000 = 4000 por dia
        assertEquals(4000, LevelDiscount.rate(mapOf(today.minusDays(2) to 3000L, today.minusDays(1) to 5000L, today to 9000L), today))
        // dias esperados para o nível 3 = pontos do nível 2 ÷ ritmo
        val day = 86_400_000L
        val e = LevelDiscount.expectedDays(3, 300)
        assertEquals(42_000 / 300.0, e, 0.01)
        assertEquals(10, LevelDiscount.of(3, 0L, (0.9 * e * day).toLong(), 300).percent)
        assertEquals(25, LevelDiscount.of(3, 0L, (0.4 * e * day).toLong(), 300).percent)
        assertEquals(15, LevelDiscount.of(3, 0L, (0.7 * e * day).toLong(), 300).percent)
        assertEquals(5, LevelDiscount.of(3, 0L, (1.2 * e * day).toLong(), 300).percent)
        assertEquals(2, LevelDiscount.of(3, 0L, (3 * e * day).toLong(), 300).percent)
        assertEquals(0, LevelDiscount.price(300, 100))   // cupão Godlike: de graça
        assertEquals(50, Medals.luckCoupon(9)); assertEquals(75, Medals.luckCoupon(10)); assertEquals(100, Medals.luckCoupon(11))
        assertEquals(null, Medals.luckCoupon(8))
        // Passar de 1 em 5 para 1 em 100: quem tinha 12 surpresas (Bronze) continua em Bronze.
        val luck = Medals.ALL.first { it.id == Medals.LUCK }
        for ((old, tier) in listOf(0 to -1, 1 to -1, 2 to 0, 12 to 2, 149 to 8, 150 to 9, 999 to 11))
            assertEquals(tier, luck.goals.indexOfLast { Medals.luckFromOld(old) >= it })
        assertEquals(270, LevelDiscount.price(300, 10))
        assertEquals(1, LevelDiscount.price(1, 10))
        assertEquals(300, LevelDiscount.price(300, 0))
    }
}
