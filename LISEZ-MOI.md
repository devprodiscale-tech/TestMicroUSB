# Test Micro USB

Petite application Android pour savoir si votre micro USB-C fonctionne sur le téléphone
(testée pour un Xiaomi Mi 10S sous MIUI 14 / Android 13, compatible Android 10 et plus).

## Ce qu'elle fait

1. **Liste les micros** qu'Android détecte (interne, USB, jack, Bluetooth). Le micro externe est sélectionné automatiquement.
2. **Force l'utilisation du micro choisi** et affiche celui qu'Android utilise **réellement** (en vert si c'est le bon, en rouge sinon).
3. Affiche un **niveau en direct** avec un diagnostic :
   - ✅ « Le micro envoie du son »
   - ❌ « Silence total » : le micro est éteint, en sourdine ou mal appairé
   - ⚠ son trop faible ou saturé
4. Permet de **changer la source audio** Android (Micro, Caméscope, Non traité…) : sur MIUI, une source peut marcher là où une autre échoue.
5. **Enregistre** un fichier WAV dans `Musique/TestMicro`, et permet de le réécouter.
6. **Identifie le micro externe** (bouton « Identifier le micro externe ») :
   - ce que le port USB-C voit : nom, identifiant USB (VID:PID), norme USB Audio 1.0/2.0, présence d'une entrée micro ;
   - un verdict : micro reconnu, micro vu mais pas activé, appareil sans entrée micro, ou rien de détecté (micro analogique) ;
   - **un test de compatibilité** : pour chaque type d'application (appareil photo, dictaphone, appels WhatsApp/Meet,
     dictée, apps pro), il indique si Android lui donnera **le micro externe ou le micro interne**.

7. **Assistant de diagnostic** (carte « Assistant de diagnostic », bouton « Lancer ») : il fonctionne hors ligne
   et toutes les données restent sur le téléphone. Il vérifie :
   - la permission Micro de l'application, et si le micro du téléphone est en sourdine ;
   - si une autre application occupe déjà le micro ;
   - le port USB-C (micro reconnu, vu mais pas activé, sans entrée micro, rien de détecté) ;
   - si l'**accès au micro est bloqué** par la tuile de confidentialité d'Android ;
   - si le micro externe **envoie vraiment du son** ;
   - le réglage caché « Désactiver le routage audio USB » (lu si Android le permet, sinon guidé) ;
   - la **permission Micro** de l'appareil photo, de TikTok, Instagram, WhatsApp, Messenger, Snapchat, Telegram,
     Meet, Zoom, YouTube…, uniquement pour les applications installées ;
   - le micro que recevront l'appareil photo, le dictaphone et les appels ;
   - la présence d'un casque Bluetooth qui pourrait prendre la place du micro USB.

   Il annonce ensuite **la cause la plus probable** et classe les problèmes du plus bloquant au moins grave.
   Chaque problème est accompagné d'étapes et d'un bouton **« Ouvrir … »** qui mène directement au bon écran
   de réglages : autorisations d'une application (écran MIUI, sinon écran Android), options pour les développeurs,
   confidentialité, son, Bluetooth, ou Play Store pour installer Open Camera.

8. **Assistant IA en ligne** (carte « Assistant IA en ligne ») : il est **gratuit**, ne demande **aucune clé API**
   et **aucun compte**.
   - Écrivez votre problème (facultatif), puis touchez **ChatGPT**, **Copilot** ou **Perplexity**.
   - Le site du service s'ouvre **dans l'application**, avec votre question, le modèle du téléphone, la liste
     des micros et les résultats du diagnostic. La version complète est aussi copiée dans le presse-papiers.
     Si la question n'apparaît pas toute seule : appui long dans la zone de saisie → Coller.
   - **« Envoyer à une autre appli IA »** partage le même texte avec une application installée (Gemini, Claude,
     ChatGPT, Copilot…).
   - « Voir ce qui sera envoyé » affiche le texte exact avant l'envoi. Aucune donnée personnelle n'est incluse.
   - Il faut une connexion Internet. Les services gratuits limitent parfois le nombre de questions, et leurs
     sites peuvent changer sans prévenir.

9. **IA du téléphone (hors ligne)** : bouton vert en haut de la carte « Assistant IA ». C'est une **vraie IA**
   qui tourne **dans le téléphone**. Elle est gratuite, ne demande ni compte ni clé, et n'envoie rien sur Internet.
   - **Premier lancement** : choisissez un modèle à télécharger une seule fois, de préférence en Wi-Fi :
     - **Qwen 2.5 · 1,5 milliard** (1,6 Go), recommandé, avec de meilleures réponses en français ;
     - **Qwen 2.5 · 0,5 milliard** (550 Mo), plus léger et plus rapide, mais moins précis.

     Les deux sont sous licence Apache 2.0 et viennent de Hugging Face (`litert-community`). Le
     téléchargement passe par le gestionnaire d'Android : il continue si vous quittez l'écran.
   - Autre solution : **« Importer un fichier .task »** si vous avez déjà téléchargé le modèle (sur un ordinateur,
     par exemple).
   - L'IA connaît votre téléphone, vos micros et le **résultat du dernier diagnostic**. Lancez donc
     l'assistant de diagnostic avant d'ouvrir la discussion.
   - Le menu ⋮ propose « Nouvelle conversation » et « Supprimer le modèle » (pour libérer la place).
   - Le moteur est **MediaPipe LLM Inference** de Google (`com.google.mediapipe:tasks-genai`). Il ajoute
     plusieurs dizaines de Mo à l'application, et Android Studio le télécharge tout seul.
   - À savoir : le modèle met 10 à 30 s à se charger, les réponses s'écrivent mot à mot, et une petite IA peut se
     tromper. En cas de doute, fiez-vous à l'assistant de diagnostic, qui mesure réellement le téléphone.

### Limite importante
Une application Android normale **ne peut pas obliger les autres applications** (appareil photo Xiaomi, TikTok,
WhatsApp…) à utiliser un micro : c'est Android qui décide, ou l'application elle-même. Test Micro USB indique
**ce que chaque type d'application recevra**. Elle ne peut pas changer ce choix à leur place.
Pour les applications en rouge, il faut une application qui permet de choisir le micro (Open Camera, Blackmagic Camera).

## Compiler et installer

### 1. Installer Android Studio
Téléchargez-le sur https://developer.android.com/studio, puis installez-le avec les options par défaut.

### 2. Ouvrir le projet
Android Studio → **Open** → choisissez le dossier `TestMicroUSB`.
Attendez la fin de la synchronisation Gradle (barre en bas ; la première fois, cela peut prendre plusieurs minutes).

### 3. Préparer le Mi 10S
1. Paramètres → À propos de l'appareil → touchez **7 fois** « Version MIUI ».
2. Paramètres → Paramètres supplémentaires → **Options pour les développeurs** :
   - activez **Débogage USB** ;
   - activez **Installer via USB** (Xiaomi demande d'être connecté à un compte Mi, avec une carte SIM).
3. **Débranchez le micro**, puis reliez le téléphone à l'ordinateur avec un câble USB. Acceptez l'autorisation qui s'affiche sur le téléphone.

### 4. Installer
Dans Android Studio, sélectionnez le Mi 10S en haut, puis cliquez sur ▶ **Run**.

**Autre méthode, sans câble de débogage :** Build → **Build App Bundle(s) / APK(s)** → **Build APK(s)**,
puis copiez le fichier `app/build/outputs/apk/debug/app-debug.apk` sur le téléphone et ouvrez-le
(autorisez l'installation d'applications inconnues si demandé).

## Utilisation

1. Débranchez le câble de l'ordinateur et **branchez le micro** sur le téléphone.
2. Ouvrez **Test Micro USB** et acceptez la permission Micro.
3. Parlez ou tapotez le micro externe, puis regardez la barre et le diagnostic.
4. Si le niveau reste à zéro, essayez les autres **sources audio**.
5. Appuyez sur **⏺ Enregistrer**, parlez, arrêtez, puis **▶ Écouter**.

## Lire le résultat

| Ce que vous voyez | Signification |
|---|---|
| Le micro USB n'est pas dans la liste | Le téléphone ne reconnaît pas le micro (micro analogique ou en panne) |
| Micro USB dans la liste, « Silence total » avec toutes les sources | Le micro est reconnu mais n'envoie rien : émetteur éteint, sourdine, mauvais appairage |
| « Android n'utilise PAS le micro choisi » | MIUI force un autre micro : essayez une autre source audio |
| ✅ « Le micro envoie du son » | Le micro fonctionne : le problème venait de l'application de caméra |
