package io.github.thibautmn.anomie.bench

import io.github.thibautmn.anomie.bench.modeles.Appel
import io.github.thibautmn.anomie.bench.modeles.CasBanc
import io.github.thibautmn.anomie.bench.modeles.Condition
import io.github.thibautmn.anomie.bench.modeles.JeuDeCas
import io.github.thibautmn.anomie.bench.modeles.ModeleBanc
import io.github.thibautmn.anomie.bench.modeles.OptionsBanc
import io.github.thibautmn.anomie.bench.modeles.RapportBanc
import io.github.thibautmn.anomie.core.prediction.Candidat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BancTest {

    private val racine = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
    private val jeu = JeuDeCas.lire(File(racine, "bench/cas/cas_v1.jsonl"), File(racine, "bench/cas/profil.json"))

    @Test
    fun `les cas du banc se lisent et respectent le format`() {
        assertTrue(jeu.cas.size in 30..50, "30 à 50 cas attendus, ${jeu.cas.size} trouvés")
        // Chaque cas produit une demande complète, comme celle de la machine de conversation.
        for (c in jeu.cas) {
            val d = jeu.demande(c)
            assertEquals(c.phrase, d.phrase)
            assertTrue(d.externe.proches.isNotEmpty())
        }
    }

    @Test
    fun `les faits propres au cas passent avant ceux du profil, et la memoire peut etre retiree`() {
        val kine = jeu.cas.first { it.id == "kine" }
        assertEquals("Le kiné passe le mardi matin", jeu.demande(kine).externe.faits.first())
        val sans = jeu.demande(kine, avecMemoire = false)
        assertTrue(sans.externe.faits.isEmpty() && sans.externe.motsMemoire.isEmpty())
        assertTrue(sans.externe.proches.isNotEmpty(), "les proches restent : ce n'est pas la mémoire apprise")
    }

    @Test
    fun `le rang compte le mot seul, sans accents, majuscules ni pluriel`() {
        val r = JeuDeCas.Correction
        assertEquals(0, r.rang(listOf("Sécateur", "ciseaux"), listOf("sécateur")))
        assertEquals(1, r.rang(listOf("ciseaux", "secateurs"), listOf("sécateur")))
        assertEquals(0, r.rang(listOf("mots fléchés"), listOf("mots fléchés", "mots croisés")))
        assertEquals(0, r.rang(listOf("clefs"), listOf("clé", "clef")))
        // « Marie » n'est pas « mari », même si elles se prononcent pareil.
        assertNull(r.rang(listOf("Marie"), listOf("Henri", "mari")))
        assertNull(r.rang(emptyList(), listOf("eau")))
    }

    @Test
    fun `les modeles se lisent avec leur reglage du raisonnement`() {
        assertEquals(ModeleBanc("glm-5.3-flash", "minimal"), ModeleBanc.lire("glm-5.3-flash:minimal"))
        assertEquals(ModeleBanc("gpt-6-luna", "none"), ModeleBanc.lire("gpt-6-luna"))
        assertEquals(ModeleBanc("mistral-small-2603", null), ModeleBanc.lire("mistral-small-2603:"))
    }

    @Test
    fun `centiles par interpolation lineaire`() {
        val v = (1..10).map { it.toDouble() }
        assertEquals(5.5, Statistiques.centile(v, 50.0))
        assertEquals(9.55, Statistiques.centile(v, 95.0)!!, 1e-9)
        assertEquals(1.0, Statistiques.centile(v, 0.0))
        assertNull(Statistiques.centile(emptyList(), 50.0))
        assertEquals("37/40 (93 %)", Statistiques.part(37, 40))
    }

    @Test
    fun `le rapport s'ecrit sans appel reseau`() {
        val cas: CasBanc = jeu.cas.first { it.id == "secateur" }
        val modele = ModeleBanc("faux", "none")
        val candidats = listOf(Candidat("sécateur", "sé", "C'est pour couper ?", emptyList()), Candidat("ciseaux", "ci", "?", emptyList()))
        val appels = listOf(
            Appel(cas, modele, Condition.CHAUD, 1, "ok", 250, 500, 400, 450, 600, "sé", 900, true, null, candidats, 0),
            Appel(cas, modele, Condition.FROID, 1, "HTTP 500", null, 500, raison = "panne"),
        )
        val options = OptionsBanc(listOf(modele))
        val rapport = RapportBanc(appels, JeuDeCas(jeu.profil, listOf(cas)), options)
        val resume = rapport.resume()
        assertTrue("| faux | chaud | 1/1 (100 %) | 1/1 (100 %) | 1/1 (100 %)" in resume, resume)
        assertTrue("panne" in resume)
        assertEquals(3, rapport.csv().lines().filter { it.isNotBlank() }.size)
    }
}
