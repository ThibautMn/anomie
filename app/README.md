# Application Android (Phase 3)

Application minimale : écran d'accueil du téléphone, écoute permanente, indices vocaux,
journal exportable. Le labo de la Phase 2 reste disponible pour le diagnostic.

```
ADB=~/Android/Sdk/platform-tools/adb          # celui de /usr/bin est trop ancien
P=io.github.thibautmn.anomie
D=/sdcard/Android/data/$P/files
```

## Installation sur un téléphone

1. **Application** :
   ```
   ./gradlew :app:installDebug                       # mise au point : modèles poussés par adb (étape 2)
   ./gradlew :app:installDebug -PembarquerModeles    # son téléphone : Silero, campplus et Vosk dans l'APK
   ```
   Lancer l'application une fois, pour qu'elle crée ses dossiers : `$ADB shell am start -n $P/.app.accueil.AccueilActivity`.

2. **Modèles**, sans `-PembarquerModeles` (`./gradlew telechargerModeles` les met dans `modeles/`) :
   ```
   $ADB push modeles/silero_vad.onnx modeles/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx $D/modeles/
   $ADB push modeles/vosk-model-small-fr-0.22 $D/modeles/
   $ADB shell chmod -R a+rwX $D/modeles     # un dossier créé par adb n'est pas lisible sans cela
   ```
   Avec `-PembarquerModeles`, ils sont copiés dans `files/modeles/` au premier démarrage de l'écoute.

3. **Permissions**, données une fois pour toutes (ou par les fenêtres d'Android au premier lancement) :
   ```
   $ADB shell pm grant $P android.permission.RECORD_AUDIO
   $ADB shell pm grant $P android.permission.POST_NOTIFICATIONS
   $ADB shell appops set $P SYSTEM_ALERT_WINDOW allow        # reprise après un arrêt du processus
   $ADB shell dumpsys deviceidle whitelist +$P               # pas d'optimisation de la batterie
   ```

4. **Configuration du LLM** (URL, modèle, modèle de repli, clé, code de la porte) :
   ```
   ./gradlew :app:configurerTelephone
   ```
   Lue dans `local.properties` : `mammouth.baseUrl`, `mammouth.cle`, `appli.modele` (sinon
   `mammouth.modele`), `appli.repli`, `appli.codePorte` (sinon 3141). Le texte passe par l'entrée
   standard d'adb jusqu'au stockage privé de l'application. L'écoute redémarre, chiffre la clé
   avec Android Keystore, puis efface le fichier en clair. La clé n'est jamais affichée.

5. **Proches et réglages** : de simples fichiers, facultatifs (voir plus bas), puis `chmod a+rw`.

6. **Écran d'accueil par défaut** : la commande remplace le lanceur Samsung, à faire seulement sur son téléphone.
   ```
   $ADB shell cmd package set-home-activity $P/.app.accueil.AccueilActivity
   # retour au lanceur Samsung :
   $ADB shell cmd package set-home-activity com.sec.android.app.launcher/.activities.LauncherActivity
   ```

7. **Sur le téléphone** :
   - Écran de verrouillage « Aucun », sinon rien ne démarre avant le premier déverrouillage.
   - Samsung : Paramètres › Batterie › Limites d'utilisation en arrière-plan › **Applications jamais
     en veille** › Anomie. Dans Applications › Anomie › Batterie : **Non restreinte**.
   - Prévenir les proches : le téléphone écoute en permanence.

## Utilisation

- **Elle** : rien à faire. Quand elle bloque sur un mot, l'application prononce le début du mot,
  puis un indice de sens, puis le mot entier (affiché en très gros, avec la photo s'il s'agit
  d'un proche). Trois boutons en bas à gauche : **Oui**, **Non**, **Stop** (Stop arrête les
  indices, pas l'écoute). Chaque appui fait vibrer le téléphone ; en dehors d'une série
  d'indices, les boutons ne font rien d'autre.
  - **Oui** après le début ou le sens : le mot entier tout de suite, dit et affiché ; s'il n'y a
    ensuite ni « non » ni Non, il est validé. Oui après le mot entier : validé.
  - **Non** : candidat suivant. Redire sa phrase juste après la proposition vaut aussi « non ».
  - Un « oui » ou un « non » prononcé vaut un appui ; dire le mot proposé le valide.
  - Sans assez de contexte (3 mots pleins dans sa phrase et la conversation récente),
    l'application ne propose rien : « j'ai allumé le truc », dit seul, ne déclenche pas d'indice.
- Un petit point en haut à gauche : vert, l'écoute tourne ; rouge, elle est arrêtée ou en panne
  (voir l'atelier).
- **Pause / Écouter**, en haut à droite (pour les proches et le développeur) : arrête l'écoute, ou
  la reprend. L'arrêt tient jusqu'à « Écouter » ou au prochain démarrage du téléphone ; rallumer
  l'écran ne la relance pas. « Écouter » relance aussi une écoute en panne. Les boutons d'arrêt de
  l'atelier, du labo et la tâche `ecoute-arret` font de même ; `--ez relancer true` la reprend.
- **Atelier** (développeur) : 5 appuis en 3 s dans le coin en haut à gauche (sur le point), puis
  le code.
  État de l'écoute, dernier délai blocage → indice, relance, labo, autres applications,
  paramètres d'Android (écran d'accueil, « afficher par-dessus », batterie). Il se referme seul
  au bout de 5 minutes.

## Fichiers (dans `$D`, poussés par adb, tous facultatifs)

| Fichier | Contenu |
|---|---|
| `reglages.json` | seuils de `:core`, en JSON partiel (même format que `bench audio analyser --reglages`), par exemple `{"voix":{"seuilElle":0.5},"chaine":{"gainDbParMicro":{"telephone":12,"jack":6}}}` |
| `appli.json` | réglages de l'application (`ReglagesAppli`) : `moteur` (`vosk` ou `kroko`), `empreinte` (`elle` par défaut, `dev` pour les essais du développeur), `sourceMicro`, `debitSynthese`, `volumeMinPourcent`, `enregistrement` (désactivé), `silero`… |
| `proches/proches.json` | `[{"prenom":"Marie","lien":"fille","photo":"marie.jpg"}, …]`, photos dans le même dossier |
| `empreintes/<qui>-<micro>-<modèle>.json` | empreintes vocales (labo : `dev-telephone-…`) |

Les réglages sont lus au démarrage de l'écoute : après un changement, « Relancer l'écoute » dans
l'atelier, ou `$ADB shell am start -n $P/.app.accueil.AccueilActivity --ez relancer true`.

Version de débogage (`installDebug`) : Android 16 affiche au lancement un avertissement
« Compatibilité des applis Android » (pages de 16 Ko, à cause de `libvosk.so`). « OK » le ferme.
Son téléphone devra recevoir une version non déboguable.

## Journal

Un fichier par session d'écoute et par jour : `$D/journaux/journal-AAAA-MM-JJTHH-MM-SS.jsonl`,
plus `batterie-AAAA-MM-JJ.tsv` (relevé chaque minute). Données de santé, qui retranscrivent
aussi les voix de la pièce : export **par câble seulement** jusqu'à la Phase 5.

```
$ADB pull $D/journaux donnees-privees/journaux/telephone
```

Chaque fichier commence par une ligne `session` (réglages compris) et se rejoue seul dans
`:core` (`Rejeu.entreesDuJournal`). Le délai blocage → premier indice est le champ
`latence_blocage_ms` de `synthese_debut`.

Lignes utiles au diagnostic du micro (type `appli`) :
- `horloge_micro` : retard de la capture sur `startRecording()`, mesuré une fois à l'ouverture ;
- `retard_micro` : retards de lecture et de traitement des trames, durée de calcul d'une trame,
  et trames perdues. 10 s après
  l'ouverture, puis toutes les 10 min, ou dès qu'une trame est traitée plus d'une seconde après
  sa capture ;
- `volume_remonte` ou `volume_refuse`, avant un énoncé.

Sur `morceau`, `t - t_chaine` est le retard du calcul et `t_chaine - fin` l'attente de Silero.

## Essai de bout en bout, sans parler

Des WAV joués au rythme réel à la place du micro ; tout le reste est l'application réelle
(LLM sur le réseau du téléphone, synthèse à voix haute) :

```
$ADB shell am start -n $P/.app.labo.LaboActivity --es tache essai --es dossier $D/essais/blocages --el pause_ms 30000
$ADB shell am start -n $P/.app.labo.LaboActivity --es tache ecoute      # retour au micro
```

Pour passer par le vrai micro, un WAV est joué sur le haut-parleur pendant l'écoute, sans la
suspendre. Les WAV doivent être espacés d'au moins 60 s, sinon les indices les recouvrent. Le tout
début du son se perd parfois au réveil du haut-parleur. Les enregistrements du protocole sont trop
discrets pour ce montage : les amplifier d'environ 18 dB avant de les pousser.

```
$ADB shell am start -n $P/.app.labo.LaboActivity --es tache jouer --es dossier $D/essais/blocages/blocage-a-la.wav
```

## Labo

Ouvert depuis l'atelier, ou par adb (`--es tache vitesse|synthese|speechrecognizer|empreinte|…`,
voir `bench/README.md`). Il suspend l'écoute à son ouverture, pour garder le micro ; elle reprend
au retour à l'écran d'accueil.
