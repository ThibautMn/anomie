package io.github.thibautmn.anomie.app.accueil

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.thibautmn.anomie.app.ecoute.ServiceEcoute
import io.github.thibautmn.anomie.core.conversation.TypeBouton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private val JAUNE = Color(0xFFFFEB3B)
private val VERT = Color(0xFF2E7D32)
private val ROUGE = Color(0xFFC62828)
private val ORANGE = Color(0xFFE65100)
private val BLEU = Color(0xFF1565C0)
private val GRIS_BLEU = Color(0xFF455A64)

@Composable
fun Racine(
    mode: AccueilActivity.Mode,
    changerMode: (AccueilActivity.Mode) -> Unit,
    codeAttendu: () -> String,
    garderAllume: (Boolean) -> Unit,
) {
    when (mode) {
        AccueilActivity.Mode.ACCUEIL -> Accueil(garderAllume) { changerMode(AccueilActivity.Mode.CODE) }
        AccueilActivity.Mode.CODE -> PaveCode(
            codeAttendu = codeAttendu,
            ouvrir = { changerMode(AccueilActivity.Mode.ATELIER) },
            annuler = { changerMode(AccueilActivity.Mode.ACCUEIL) },
        )
        AccueilActivity.Mode.ATELIER -> {
            // Jamais laissé ouvert par oubli : elle doit retrouver ses boutons.
            LaunchedEffect(Unit) {
                delay(5 * 60_000L)
                changerMode(AccueilActivity.Mode.ACCUEIL)
            }
            Atelier { changerMode(AccueilActivity.Mode.ACCUEIL) }
        }
    }
}

@Composable
private fun Accueil(garderAllume: (Boolean) -> Unit, ouvrirPorte: () -> Unit) {
    val affichage by ServiceEcoute.affichage.collectAsStateWithLifecycle()
    val etat by ServiceEcoute.etat.collectAsStateWithLifecycle()
    LaunchedEffect(affichage.mot) { garderAllume(affichage.mot != null) }

    Box(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            // En haut à droite, loin de sa main gauche : arrêter l'écoute, ou la reprendre.
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, end = 12.dp), horizontalArrangement = Arrangement.End) {
                BoutonEcoute(etat.actif)
            }

            // Le mot, avec la photo d'un proche, au-dessus des boutons (jamais dessous).
            val mot = affichage.mot
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                if (mot != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        val photo = photo(affichage.photo)
                        if (photo != null) {
                            Image(
                                photo.asImageBitmap(), contentDescription = mot,
                                modifier = Modifier.weight(1f, fill = false).fillMaxWidth().clip(RoundedCornerShape(24.dp)),
                                contentScale = ContentScale.Fit,
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        MotEnGrand(mot, if (photo != null) 96 else 132)
                    }
                }
            }

            // Les trois boutons, en bas à gauche, à portée du pouce gauche. Toujours vifs : ils
            // répondent toujours (vibration), même sans indice en cours.
            Column(
                Modifier.fillMaxWidth(0.68f).padding(start = 12.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                GrosBouton("✓  Oui", VERT) { ServiceEcoute.bouton(TypeBouton.OUI) }
                GrosBouton("✗  Non", ROUGE) { ServiceEcoute.bouton(TypeBouton.NON) }
                GrosBouton("■  Stop", ORANGE) { ServiceEcoute.bouton(TypeBouton.STOP) }
            }
        }

        // Témoin discret : vert quand l'écoute tourne, rouge en cas de problème (pour les proches).
        val couleur = when {
            etat.erreur != null || !etat.actif -> ROUGE
            etat.pret -> VERT
            else -> Color.DarkGray
        }
        Box(Modifier.align(Alignment.TopStart).padding(12.dp).size(14.dp).clip(CircleShape).background(couleur.copy(alpha = 0.6f)))

        // La porte de l'atelier : 5 appuis en 3 s dans le coin en haut à gauche (sur le témoin).
        CoinSecret(Modifier.align(Alignment.TopStart), ouvrirPorte)
    }
}

/**
 * Le mot, aussi grand que possible : chaque mot de l'expression tient sur une ligne (jamais
 * « sécateu / r »), et l'ensemble dans la hauteur disponible.
 */
@Composable
private fun MotEnGrand(mot: String, tailleMaxSp: Int) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val mesureur = rememberTextMeasurer()
        val base = LocalTextStyle.current // celui du Text : espacement des lettres compris
        val largeur = constraints.maxWidth
        val hauteur = constraints.maxHeight
        fun style(sp: Int) = base.merge(TextStyle(color = JAUNE, fontSize = sp.sp, lineHeight = (sp * 1.05f).sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center))
        val taille = remember(mot, largeur, hauteur, tailleMaxSp, base) {
            val mots = mot.split(' ').filter { it.isNotBlank() }
            fun tient(sp: Int): Boolean {
                val chaqueMot = mots.all { m -> mesureur.measure(m, style(sp), softWrap = false, maxLines = 1).size.width <= largeur }
                val ensemble = hauteur == Constraints.Infinity ||
                    mesureur.measure(mot, style(sp), constraints = Constraints(maxWidth = largeur)).size.height <= hauteur
                return chaqueMot && ensemble
            }
            var sp = tailleMaxSp
            while (sp > 28 && !tient(sp)) sp -= 4
            sp
        }
        Text(mot, style = style(taille))
    }
}

/**
 * Pause quand l'écoute tourne, Écouter sinon (arrêtée exprès, ou en panne : il la relance).
 * L'arrêt tient jusqu'à « Écouter » ou au prochain démarrage du téléphone.
 */
@Composable
private fun BoutonEcoute(actif: Boolean) {
    val context = LocalContext.current
    GrosBouton(
        texte = if (actif) "Pause" else "Écouter",
        couleur = if (actif) GRIS_BLEU else BLEU,
        modifier = Modifier.height(84.dp),
        tailleTexte = 30.sp,
        icone = { IconeEcoute(pause = actif) },
    ) {
        if (actif) ServiceEcoute.arreter(context, voulu = true) else ServiceEcoute.demarrer(context, relancer = true)
    }
}

/** Dessinée, pour ne dépendre d'aucune police : deux barres (pause) ou un triangle (lecture). */
@Composable
private fun IconeEcoute(pause: Boolean) {
    Canvas(Modifier.size(30.dp)) {
        if (pause) {
            val barre = size.width * 0.3f
            drawRect(Color.White, topLeft = Offset(size.width * 0.12f, 0f), size = Size(barre, size.height))
            drawRect(Color.White, topLeft = Offset(size.width * 0.88f - barre, 0f), size = Size(barre, size.height))
        } else {
            drawPath(
                Path().apply {
                    moveTo(size.width * 0.12f, 0f)
                    lineTo(size.width, size.height / 2)
                    lineTo(size.width * 0.12f, size.height)
                    close()
                },
                Color.White,
            )
        }
    }
}

@Composable
private fun GrosBouton(
    texte: String,
    couleur: Color,
    modifier: Modifier = Modifier.fillMaxWidth().height(112.dp),
    tailleTexte: TextUnit = 40.sp,
    icone: (@Composable () -> Unit)? = null,
    action: () -> Unit,
) {
    // Réponse immédiate à chaque appui, qu'il serve ou non : vibration, bouton éclairci,
    // bordé de blanc et légèrement enfoncé tant que le doigt est dessus.
    val interactions = remember { MutableInteractionSource() }
    val appuye by interactions.collectIsPressedAsState()
    val context = LocalContext.current
    val forme = RoundedCornerShape(28.dp)
    Box(
        modifier
            .graphicsLayer {
                val echelle = if (appuye) 0.95f else 1f
                scaleX = echelle
                scaleY = echelle
            }
            .clip(forme)
            .background(if (appuye) lerp(couleur, Color.White, 0.35f) else couleur)
            .then(if (appuye) Modifier.border(5.dp, Color.White, forme) else Modifier) // 0 dp tracerait un trait d'un pixel
            .clickable(interactionSource = interactions, indication = null) {
                Vibration.courte(context)
                action()
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icone != null) {
                icone()
                Spacer(Modifier.width(14.dp))
            }
            Text(texte, color = Color.White, fontSize = tailleTexte, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun CoinSecret(modifier: Modifier, ouvrir: () -> Unit) {
    var appuis by remember { mutableIntStateOf(0) }
    var premier by remember { mutableLongStateOf(0L) }
    Box(
        modifier.size(80.dp).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
            val t = System.currentTimeMillis()
            if (t - premier > 3_000) {
                premier = t
                appuis = 0
            }
            appuis++
            if (appuis >= 5) {
                appuis = 0
                ouvrir()
            }
        },
    )
}

@Composable
private fun photo(f: File?): Bitmap? {
    val bitmap by produceState<Bitmap?>(null, f) {
        value = f?.let { withContext(Dispatchers.IO) { decoder(it, 1200) } }
    }
    return bitmap
}

/** Photo réduite à environ [cote] pixels de côté, pour ne pas charger une photo de 12 Mpx en mémoire. */
private fun decoder(f: File, cote: Int): Bitmap? {
    val bornes = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(f.path, bornes)
    var echelle = 1
    while (maxOf(bornes.outWidth, bornes.outHeight) / (echelle * 2) >= cote) echelle *= 2
    return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = echelle })
}

@Composable
private fun PaveCode(codeAttendu: () -> String, ouvrir: () -> Unit, annuler: () -> Unit) {
    var saisi by remember { mutableStateOf("") }
    var echecs by remember { mutableIntStateOf(0) }
    var bloqueJusqua by remember { mutableLongStateOf(0L) }
    LaunchedEffect(saisi) {
        delay(30_000) // sans saisie, retour à l'accueil
        annuler()
    }
    Column(
        Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("●".repeat(saisi.length).padEnd(4, '○'), color = Color.White, fontSize = 40.sp)
        val touches = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "✗", "0", "⌫")
        touches.chunked(3).forEach { ligne ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ligne.forEach { touche ->
                    Box(
                        Modifier.size(96.dp).clip(CircleShape).background(Color(0xFF263238)).clickable {
                            when (touche) {
                                "✗" -> annuler()
                                "⌫" -> saisi = saisi.dropLast(1)
                                else -> {
                                    if (System.currentTimeMillis() < bloqueJusqua) return@clickable
                                    saisi += touche
                                    val attendu = codeAttendu()
                                    if (saisi.length >= attendu.length) {
                                        if (saisi == attendu) {
                                            ouvrir()
                                        } else {
                                            echecs++
                                            if (echecs >= 3) {
                                                bloqueJusqua = System.currentTimeMillis() + 60_000
                                                echecs = 0
                                            }
                                        }
                                        saisi = ""
                                    }
                                }
                            }
                        },
                        contentAlignment = Alignment.Center,
                    ) { Text(touche, color = Color.White, fontSize = 36.sp) }
                }
            }
        }
    }
}
