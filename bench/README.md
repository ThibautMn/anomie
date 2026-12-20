# Banc et labo (Phase 2)

Deux outils pour choisir les moteurs avant d'écrire l'application :

- `:bench` (PC) : banc des modèles Mammouth, et essai audio sur des enregistrements ;
- `:app`, version « labo » (téléphone) : enregistrement du protocole, vitesse des moteurs,
  synthèse vocale, `SpeechRecognizer` et écoute continue.

Les résultats vont dans `bench/resultats/` (exclu de git). Les enregistrements de voix vont
dans `donnees-privees/` (exclu de git), et les modèles téléchargés dans `modeles/` (exclu de git).

## Modèles

```
./gradlew telechargerModeles                      # tous les groupes de gradle/modeles.tsv
./gradlew telechargerModeles -Pgroupes=vad,stt    # seulement certains groupes
```

Chaque fichier est vérifié par sa somme SHA-256 (`gradle/modeles.tsv`).

## Banc des modèles (payant, environ 0,05 $ le passage complet)

```
./gradlew :bench:run --args="modeles --limite 3"        # essai rapide
./gradlew :bench:run --args="modeles"                   # 48 cas × 4 modèles × chaud/froid
```

Le gabarit réel du prompt est lu dans `core/src/main/resources/prompts/`, exclu de git.
La clé est lue dans `local.properties`. Les cas et le profil, fictifs, sont dans `bench/cas/`.

## Essai audio sur PC

```
./gradlew :bench:installDist
bench/build/install/bench/bin/bench audio enregistrer            # protocole lu au micro du PC
./gradlew :bench:run --args="audio analyser --dossier donnees-privees/enregistrements/pc-AAAA-MM-JJ"
./gradlew :bench:run --args="audio analyser --dossier … --gain-db 12 --reglages seuils.json --suffixe essai"
./gradlew :bench:run --args="audio transcrire --wav modeles/fr.wav --moteurs vosk,kroko"
```

L'enregistreur doit être lancé hors de Gradle, qui ne transmet pas le clavier. Pour `analyser` :
- `--gain-db` applique un gain numérique avant la chaîne ;
- `--reglages` lit des réglages partiels en JSON, par exemple `{"voix":{"seuilElle":0.45}}`.

## Labo sur le téléphone

Il faut le SDK Android (`sdk.dir` dans `local.properties`). Sans lui, `:app` n'est pas inclus
et `./gradlew test` tourne quand même.

```
./gradlew :app:installDebug
ADB=~/Android/Sdk/platform-tools/adb
D=/sdcard/Android/data/io.github.thibautmn.anomie/files
P=io.github.thibautmn.anomie

# lancer l'application une fois pour qu'elle crée ses dossiers, puis y pousser les modèles
$ADB shell am start -n $P/$P.app.labo.LaboActivity
$ADB push modeles/silero_vad.onnx modeles/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx $D/modeles/
$ADB push modeles/vosk-model-small-fr-0.22 modeles/sherpa-onnx-streaming-zipformer-fr-kroko-2025-08-06 $D/modeles/
$ADB shell chmod -R a+rwX $D/modeles     # un dossier créé par adb n'est pas lisible par l'application sans cela
```

Pendant la Phase 2, les modèles sont poussés par adb au lieu d'être embarqués dans l'APK.

Essais automatiques, lancés depuis le PC (suivi : `$ADB logcat -s anomie`) :

```
L="$ADB shell am start -n $P/$P.app.labo.LaboActivity --es tache"
$L vitesse [--es moteurs vosk,kroko] [--es dossier $D/enregistrements/<séance>]   # WAV de files/essais/ par défaut
$L synthese                 # latence, liste de contrôle des débuts (files/debuts.tsv), SSML
$L speechrecognizer         # SpeechRecognizer sur notre flux (Android 13 ou plus)
$L empreinte                # empreinte du développeur depuis la dernière séance (empreinte-pres-*)
$L ecoute --es moteur kroko # écoute continue au premier plan ; $L ecoute-arret pour l'arrêter
$ADB pull $D/resultats bench/resultats/telephone
```

Enregistrement du protocole sur le téléphone : onglet « Enregistrer » (choix du micro et de la
source). Les fichiers sont dans `$D/enregistrements/telephone-<date>-<micro>-<source>/`. Les
rapatrier dans `donnees-privees/enregistrements/`, puis lancer `audio analyser` sur le PC.

La liste des débuts à vérifier est le `debuts.tsv` d'un passage du banc des modèles, poussé en
`$D/debuts.tsv`.
