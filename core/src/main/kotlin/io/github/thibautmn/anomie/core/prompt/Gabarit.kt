package io.github.thibautmn.anomie.core.prompt

/**
 * Gabarit de prompt lu dans `core/src/main/resources/prompts/` (exclu de git) :
 * le code ne contient aucun texte de prompt, il remplit seulement des champs `{{nom}}`.
 *
 * Format du fichier : des sections introduites par une ligne `=== nom ===`.
 * Chaque section a une liste fermée de champs autorisés, vérifiée au chargement
 * pour qu'une faute de frappe dans le gabarit soit vue tout de suite.
 */
class Gabarit private constructor(val nom: String, private val sections: Map<String, String>) {

    fun contient(section: String): Boolean = section in sections

    fun section(nom: String): String = sections[nom] ?: throw IllegalArgumentException("Section absente du gabarit ${this.nom} : $nom")

    fun remplir(section: String, champs: Map<String, String>): String =
        champ.replace(section(section)) { m ->
            val cle = m.groupValues[1]
            champs[cle] ?: throw IllegalArgumentException("Champ non fourni : {{$cle}} (section $section du gabarit $nom)")
        }

    companion object {
        // Accolades fermantes échappées : le moteur ICU d'Android refuse « }} » nu (la JVM l'accepte).
        private val champ = Regex("\\{\\{(\\w+)\\}\\}")
        private val entete = Regex("^===\\s*(\\w+)\\s*===\\s*$")

        /**
         * @param schema sections attendues et, pour chacune, les champs autorisés
         * @param obligatoires champs qui doivent figurer dans une section (par exemple la phrase)
         */
        fun lire(
            nom: String,
            texte: String,
            schema: Map<String, Set<String>>,
            obligatoires: Map<String, Set<String>> = emptyMap(),
        ): Gabarit {
            val sections = linkedMapOf<String, String>()
            var courante: String? = null
            val contenu = StringBuilder()
            fun clore() {
                courante?.let { sections[it] = contenu.toString().trim('\n', '\r') }
                contenu.clear()
            }
            for (ligne in texte.lines()) {
                val m = entete.matchEntire(ligne)
                if (m != null) {
                    clore()
                    courante = m.groupValues[1]
                    require(courante !in sections) { "Section en double dans le gabarit $nom : $courante" }
                } else if (courante != null) {
                    contenu.append(ligne).append('\n')
                } else {
                    require(ligne.isBlank()) { "Texte avant la première section du gabarit $nom" }
                }
            }
            clore()

            for ((section, autorises) in schema) {
                val corps = sections[section] ?: throw IllegalArgumentException("Section absente du gabarit $nom : $section")
                val utilises = champ.findAll(corps).map { it.groupValues[1] }.toSet()
                val inconnus = utilises - autorises
                require(inconnus.isEmpty()) { "Champs inconnus dans la section $section du gabarit $nom : $inconnus" }
                val manquants = obligatoires[section].orEmpty() - utilises
                require(manquants.isEmpty()) { "Champs obligatoires absents de la section $section du gabarit $nom : $manquants" }
            }
            val superflues = sections.keys - schema.keys
            require(superflues.isEmpty()) { "Sections inconnues dans le gabarit $nom : $superflues" }
            return Gabarit(nom, sections)
        }

        /**
         * Lit `prompts/<nom>.txt` dans les ressources de `:core`. Le dossier n'est pas dans git :
         * sur une copie neuve du dépôt, il faut le recréer (voir CLAUDE.md).
         */
        fun texteRessource(nom: String): String {
            val chemin = "/prompts/$nom.txt"
            val flux = Gabarit::class.java.getResourceAsStream(chemin)
                ?: throw IllegalStateException("Gabarit introuvable : core/src/main/resources$chemin (exclu de git, à créer localement)")
            return flux.use { it.readBytes().toString(Charsets.UTF_8) }
        }
    }
}
