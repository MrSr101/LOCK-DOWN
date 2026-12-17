package pt.lockdown.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTest {
    private val about = "O Principezinho, de Antoine de Saint-Exupéry. Um piloto cai com o avião no deserto do Sara e " +
        "conhece um pequeno príncipe que veio de um asteroide muito pequeno. O príncipe conta-lhe as viagens que fez " +
        "por outros planetas, onde conheceu um rei, um vaidoso, um bêbado e um homem de negócios, e fala da rosa " +
        "que deixou no seu planeta. Uma história sobre a amizade e o que é essencial."

    private val good = "O piloto conta que em criança desenhou uma jibóia a comer um elefante, mas os adultos achavam " +
        "que era um chapéu. Anos depois o avião avariou no deserto e ele ficou sozinho com pouca água. De manhã " +
        "apareceu um rapaz pequeno que lhe pediu para desenhar uma ovelha. O piloto fez vários desenhos e no fim " +
        "desenhou só uma caixa, e o principezinho ficou contente porque a ovelha estava lá dentro."

    @Test fun acceptsARealSummary() {
        assertNull(Reading.problem(good, 10, about, emptyList()))
    }

    @Test fun rejectsShortRandomAndOffTopicText() {
        assertNotNull(Reading.problem("Gostei muito do livro.", 10, about, emptyList()))
        // teclado ao calhas
        val mash = (1..60).joinToString(" ") { listOf("asdfg", "qwrtzx", "lkjhgf", "zxcvbn", "pppqqq")[it % 5] }
        assertNotNull(Reading.problem(mash, 10, about, emptyList()))
        // palavras soltas sem frases
        val loose = (1..60).joinToString(" ") { listOf("carro", "azul", "banana", "telefone", "janela", "cadeira")[it % 6] }
        assertNotNull(Reading.problem(loose, 10, about, emptyList()))
        // português a sério mas de outra coisa
        val other = "Hoje de manhã fui ao ginásio com o meu amigo e fizemos treino de pernas durante uma hora. Depois " +
            "fomos comer uma pizza ao centro comercial e vimos umas sapatilhas novas que eram muito caras. À tarde " +
            "joguei futebol no telemóvel e ainda fui levar o lixo, como estava combinado com a minha mãe ontem."
        assertNotNull(Reading.problem(other, 10, about, emptyList()))
        // a mesma frase repetida
        val rep = (1..6).joinToString(". ") { "O piloto ficou no deserto com o principezinho e a ovelha" }
        assertNotNull(Reading.problem(rep, 5, about, emptyList()))
    }

    @Test fun rejectsCopiedBlurbAndRepeatedSummary() {
        assertNotNull(Reading.problem(about + " " + about.take(80), 5, about, emptyList()))
        assertNotNull(Reading.problem(good, 10, about, listOf(good)))
    }

    @Test fun usesNamesFromEarlierSummaries() {
        val prev = listOf("A Rita mudou-se para Lisboa com o irmão Tomás e começou numa escola nova onde não conhecia ninguém.")
        val next = "Na escola a Rita fez amizade com uma rapariga que também tinha chegado há pouco tempo e as duas " +
            "começaram a estudar juntas. O Tomás teve problemas com uns rapazes mais velhos e a Rita foi falar com a " +
            "professora para o ajudar, mas ele ficou zangado com ela."
        assertNull(Reading.problem(next, 8, "", prev))
    }

    @Test fun pageLimits() {
        assertEquals(30, Reading.minWords(3) + 1)
        assertEquals(100, Reading.minWords(80))
        assertEquals(20, Reading.allowedPages(20, 0, null))
        assertEquals(10, Reading.allowedPages(20, 90, null))
        assertEquals(6, Reading.allowedPages(20, 0, 3))
        assertEquals(200, Reading.points(10))
        assertTrue(Reading.looksWrong("qwrtzx"))
        assertTrue(!Reading.looksWrong("construção") && !Reading.looksWrong("instrumentos"))
    }
}
