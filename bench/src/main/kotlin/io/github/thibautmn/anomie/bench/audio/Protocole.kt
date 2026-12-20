package io.github.thibautmn.anomie.bench.audio

import io.github.thibautmn.anomie.core.protocole.ElementProtocole
import io.github.thibautmn.anomie.core.protocole.Etiquettes
import java.io.File

/* Le protocole lui-même est dans :core (partagé avec l'application) ; ici, les fichiers. */

fun lireProtocole(fichier: File): List<ElementProtocole> = ElementProtocole.lire(fichier.readText())

fun lireEtiquettes(fichier: File): Etiquettes? = if (fichier.isFile) Etiquettes.decoder(fichier.readText()) else null

fun ecrireEtiquettes(fichier: File, e: Etiquettes) = fichier.writeText(e.encoder())
