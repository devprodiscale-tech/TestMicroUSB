<p align="center"><img src="site/logo.svg" width="96" alt="Logo Test Micro USB"></p>

# Test Micro USB

Application Android gratuite pour **faire fonctionner un micro externe USB-C** : elle teste le micro, trouve ce qui
bloque et ouvre directement le bon réglage du téléphone.

**[⬇ Télécharger l'APK](../../releases/latest/download/TestMicroUSB.apk)** · Android 10 ou plus récent

## Fonctions

- **Test en direct** : choix du micro, niveau sonore, enregistrement en WAV et réécoute.
- **Identification** : le micro est-il reconnu en USB (UAC1/UAC2) ? Quel micro recevront l'appareil photo,
  le dictaphone et les appels ?
- **Assistant de diagnostic** hors ligne : permissions, port USB-C, accès au micro, routage audio USB, permissions
  Micro des applications (TikTok, Instagram, WhatsApp…), avec un bouton vers le bon écran de réglages.
- **IA hors ligne** (MediaPipe + Qwen 2.5, téléchargée une fois) qui connaît le résultat du diagnostic.
- **IA en ligne gratuite** : ChatGPT, Copilot ou Perplexity, sans compte ni clé.

## Compiler

1. Ouvrir le dossier dans **Android Studio** (ou lancer `gradlew assembleDebug`, JDK 17 requis).
2. L'APK se trouve dans `app/build/outputs/apk/debug/`.

Le détail complet (fonctionnement, limites, installation sur Xiaomi) est dans [LISEZ-MOI.md](LISEZ-MOI.md).

## Page de téléchargement

Le dossier [`site/`](site) est une page statique (déployée sur Vercel). Le nom du dépôt se règle dans
[`site/config.js`](site/config.js).

## Confidentialité

Aucun compte, aucune publicité, aucune donnée collectée. Voir [site/confidentialite.html](site/confidentialite.html).
