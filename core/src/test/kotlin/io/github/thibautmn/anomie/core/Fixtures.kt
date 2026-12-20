package io.github.thibautmn.anomie.core

import io.github.thibautmn.anomie.core.audio.IdMicro
import io.github.thibautmn.anomie.core.conversation.Entree
import io.github.thibautmn.anomie.core.conversation.MachineConversation
import io.github.thibautmn.anomie.core.conversation.Reglages
import io.github.thibautmn.anomie.core.prediction.Candidat
import io.github.thibautmn.anomie.core.prediction.ReglagesPrediction
import io.github.thibautmn.anomie.core.prompt.ConstructeurPrompt
import io.github.thibautmn.anomie.core.prompt.ContexteExterne
import io.github.thibautmn.anomie.core.prompt.Gabarit
import io.github.thibautmn.anomie.core.prompt.SourceContexte
import io.github.thibautmn.anomie.core.voix.MorceauEntendu
import io.github.thibautmn.anomie.core.voix.Voix
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Données communes des tests. Le gabarit est fictif : aucun texte de prompt réel
 * ne figure dans le code (les vrais gabarits sont exclus de git).
 */
object Fixtures {

    val GABARIT_FICTIF = """
        === systeme ===
        SYS {{candidats_min}}-{{candidats_max}}
        === contexte ===
        P={{phrase_bloquee}}
        E={{echanges}}
        R={{proches}}
        M={{memoire}}
        F={{faits}}
        H={{heure}} {{jour}}
        === echange_elle ===
        ELLE[{{poids}}] {{texte}}
        === echange_autre ===
        AUTRE[{{poids}}] {{texte}}
        === echange_inconnu ===
        INCONNU[{{poids}}] {{texte}}
        === proche ===
        {{prenom}}/{{lien}}
        === mot_memoire ===
        {{mot}}
        === fait ===
        {{texte}}
        === liste_vide ===
        -
        === phrase_inachevee ===
        {{phrase}}
        === phrase_remplacement ===
        {{avant}}[{{remplacant}}]{{apres}}
    """.trimIndent()

    /**
     * Réglages des tests du déroulement : sans minimum de contexte, pour pouvoir bloquer sur
     * une phrase isolée (« je vais chez »). Le minimum est testé à part, avec sa valeur réelle.
     */
    val REGLAGES = Reglages(prediction = ReglagesPrediction(contexteMotsMin = 0))

    fun gabarit(): Gabarit = Gabarit.lire("fictif", GABARIT_FICTIF, ConstructeurPrompt.SCHEMA, ConstructeurPrompt.OBLIGATOIRES)

    fun machine(
        reglages: Reglages = REGLAGES,
        source: SourceContexte = SourceContexte { ContexteExterne() },
    ) = MachineConversation(reglages, ConstructeurPrompt(gabarit(), reglages.prompt, reglages.prediction), source)

    fun morceau(
        debut: Long,
        fin: Long,
        texte: String,
        voix: Voix = Voix.ELLE,
        volume: Float? = -20f,
        ressemblancePrecedent: Float? = null,
        micro: IdMicro = IdMicro.TELEPHONE,
    ) = MorceauEntendu(debut, fin, micro, texte, voix, ressemblance = null, ressemblancePrecedent = ressemblancePrecedent, volumeDb = volume)

    /** Début de parole, puis morceau reconnu 200 ms après la fin (délai de la reconnaissance). */
    fun parole(
        debut: Long,
        fin: Long,
        texte: String,
        voix: Voix = Voix.ELLE,
        volume: Float? = -20f,
        ressemblancePrecedent: Float? = null,
    ): List<Entree> = listOf(
        Entree.ParoleCommencee(debut),
        Entree.MorceauTermine(fin + 200, morceau(debut, fin, texte, voix, volume, ressemblancePrecedent)),
    )

    val MARIE = Candidat("Marie", "Ma", "C'est quelqu'un de la famille ?", listOf("Mari"))
    val MARTINE = Candidat("Martine", "Ma", "Une amie ?", listOf("Martin"))
    val PIERRE = Candidat("Pierre", "Pi", "Votre fils ?", emptyList())
    val PHARMACIE = Candidat("la pharmacie", "far", "Pour les médicaments ?", listOf("pharmacie"))
    val PAUL = Candidat("Paul", "Po", "Votre voisin ?", emptyList())

    fun json(vararg candidats: Candidat): String = buildJsonObject {
        put("candidats", JsonArray(candidats.map { c ->
            buildJsonObject {
                put("mot", c.mot)
                put("debut", c.debut)
                put("indice_sens", c.indiceSens)
                put("variantes", buildJsonArray { c.variantes.forEach { add(JsonPrimitive(it)) } })
            }
        }))
    }.toString()
}
