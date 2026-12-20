package io.github.thibautmn.anomie.core.voix

import io.github.thibautmn.anomie.core.Fixtures.morceau
import io.github.thibautmn.anomie.core.audio.IdMicro
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TriVoixTest {
    private val elle = floatArrayOf(1f, 0f, 0f)
    private val tri = TriVoix(ReglagesVoix(), ReferencesVoix("m", mapOf(IdMicro.TELEPHONE to elle)))

    @Test
    fun `elle, autre, indécis selon la ressemblance`() {
        assertEquals(Voix.ELLE, tri.decider(floatArrayOf(1f, 0.2f, 0f), 0, 2000, IdMicro.TELEPHONE).voix)
        assertEquals(Voix.AUTRE, tri.decider(floatArrayOf(0f, 1f, 0f), 3000, 5000, IdMicro.TELEPHONE).voix)
        // cos ≈ 0,41 : entre les deux seuils (0,40 et 0,45).
        assertEquals(Voix.INDECIS, tri.decider(floatArrayOf(1f, 2.2f, 0f), 6000, 8000, IdMicro.TELEPHONE).voix)
    }

    @Test
    fun `un morceau court demande des seuils plus stricts`() {
        // cos ≈ 0,707 : « elle » sur 2 s, indécis sur 0,5 s.
        val v = floatArrayOf(1f, 1f, 0f)
        val reglages = ReglagesVoix(seuilElle = 0.7f, seuilElleCourt = 0.75f)
        val t = TriVoix(reglages, ReferencesVoix("m", mapOf(IdMicro.TELEPHONE to elle)))
        assertEquals(Voix.ELLE, t.decider(v, 0, 2000, IdMicro.TELEPHONE).voix)
        assertEquals(Voix.INDECIS, t.decider(v, 3000, 3500, IdMicro.TELEPHONE).voix)
    }

    @Test
    fun `sans empreinte pour ce micro, voix inconnue, mais ressemblance au morceau précédent`() {
        val d1 = tri.decider(floatArrayOf(0f, 0f, 1f), 0, 1000, IdMicro.JACK)
        assertEquals(Voix.INCONNUE, d1.voix)
        assertNull(d1.ressemblancePrecedent)
        val d2 = tri.decider(floatArrayOf(0f, 1f, 0f), 1500, 2500, IdMicro.JACK)
        assertEquals(0f, d2.ressemblancePrecedent)
        assertEquals(Voix.INCONNUE, tri.decider(null, 3000, 4000, IdMicro.TELEPHONE).voix)
    }

    @Test
    fun `empreinte commune utilisée quand le micro n'a pas la sienne`() {
        val t = TriVoix(ReglagesVoix(), ReferencesVoix("m", commune = elle))
        assertEquals(Voix.ELLE, t.decider(elle, 0, 2000, IdMicro.JACK).voix)
    }
}

class ChronologieVoixTest {
    @Test
    fun `les morceaux proches d'une même voix forment un tour, un indécis court s'y rattache`() {
        val c = ChronologieVoix()
        c.ajouter(morceau(0, 1500, "je voudrais aller", Voix.ELLE))
        c.ajouter(morceau(2000, 2400, "chez le", Voix.INDECIS))
        c.ajouter(morceau(3000, 4000, "chez qui", Voix.AUTRE))
        val tours = c.tours()
        assertEquals(2, tours.size)
        assertEquals(Voix.ELLE, tours[0].voix)
        assertEquals("je voudrais aller chez le", tours[0].texte)
        assertEquals(Voix.AUTRE, tours[1].voix)
        assertEquals(true, tours[1].changementAuDebut)
    }

    @Test
    fun `un changement de locuteur repéré par l'empreinte coupe le tour, même sans sa référence`() {
        val c = ChronologieVoix()
        c.ajouter(morceau(0, 1000, "bonjour", Voix.INCONNUE))
        c.ajouter(morceau(1300, 2000, "ça va", Voix.INCONNUE, ressemblancePrecedent = 0.2f))
        c.ajouter(morceau(2300, 3000, "oui très bien", Voix.INCONNUE, ressemblancePrecedent = 0.9f))
        val tours = c.tours()
        assertEquals(listOf("bonjour", "ça va oui très bien"), tours.map { it.texte })
        assertEquals(true, tours[1].changementAuDebut)
    }

    @Test
    fun `volume de référence, médiane de ses morceaux, par micro`() {
        val c = ChronologieVoix()
        listOf(-20f, -30f, -22f).forEachIndexed { i, v -> c.ajouter(morceau(i * 5000L, i * 5000L + 1000, "a", Voix.ELLE, v)) }
        c.ajouter(morceau(20000, 21000, "b", Voix.AUTRE, -5f))
        assertEquals(-22f, c.volumeReferenceElle(IdMicro.TELEPHONE))
        assertNull(c.volumeReferenceElle(IdMicro.JACK))
    }

    @Test
    fun `l'historique oublie les morceaux trop anciens`() {
        val c = ChronologieVoix(ReglagesChronologie(dureeHistoriqueMs = 10_000))
        c.ajouter(morceau(0, 1000, "ancien"))
        c.ajouter(morceau(20_000, 21_000, "récent"))
        assertEquals(listOf("récent"), c.morceaux().map { it.texte })
    }
}

class ScoreAdresseTest {
    private val reglages = ReglagesAdresse()

    private fun tours(vararg m: MorceauEntendu): List<Tour> = ChronologieVoix().apply { m.forEach { ajouter(it) } }.tours()

    @Test
    fun `une voix qui alterne avec elle, à son volume, lui est adressée`() {
        val t = tours(morceau(0, 2000, "tu veux du thé", Voix.AUTRE, -20f), morceau(3000, 4000, "oui", Voix.ELLE, -20f))
        assertEquals(1.0, ScoreAdresse.calculer(t[0], t, -20f, reglages), 1e-9)
        assertEquals(1.0, ScoreAdresse.calculer(t[1], t, -20f, reglages), 1e-9)
    }

    @Test
    fun `une voix lointaine qui alterne garde le poids de l'alternance seulement`() {
        val t = tours(morceau(0, 2000, "télé", Voix.AUTRE, -40f), morceau(3000, 4000, "oui", Voix.ELLE, -20f))
        assertEquals(reglages.poidsAlternance, ScoreAdresse.calculer(t[0], t, -20f, reglages), 1e-9)
    }

    @Test
    fun `une voix qui parle longtemps sans elle est un bruit de fond`() {
        val t = tours(
            morceau(0, 10_000, "un", Voix.AUTRE, -20f),
            morceau(12_000, 22_000, "deux", Voix.AUTRE, -20f),
            morceau(24_000, 35_000, "trois", Voix.AUTRE, -20f),
            morceau(36_000, 37_000, "hein", Voix.ELLE, -20f),
        )
        assertEquals(0.0, ScoreAdresse.calculer(t[2], t, -20f, reglages), 1e-9)
    }

    @Test
    fun `sans son volume de référence, le volume compte pour moitié`() {
        val t = tours(morceau(0, 2000, "seul", Voix.AUTRE, -20f))
        assertEquals(reglages.poidsVolume * 0.5, ScoreAdresse.calculer(t[0], t, null, reglages), 1e-9)
    }

    @Test
    fun `mode prudent, l'alternance se lit sur les changements de locuteur`() {
        val t = tours(
            morceau(0, 2000, "tu viens", Voix.INCONNUE, -20f),
            morceau(2500, 3500, "oui", Voix.INCONNUE, -20f, ressemblancePrecedent = 0.1f),
        )
        assertEquals(2, t.size)
        assertTrue(ScoreAdresse.calculer(t[0], t, null, reglages) >= 0.7)
    }

    @Test
    fun `volume relatif`() {
        assertEquals(1.0, ScoreAdresse.volumeRelatif(-15f, -20f, reglages))
        assertEquals(0.0, ScoreAdresse.volumeRelatif(-40f, -20f, reglages))
        assertNull(ScoreAdresse.volumeRelatif(null, -20f, reglages))
    }
}
