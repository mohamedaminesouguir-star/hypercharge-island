# HyperCharge Island

Application Android légère qui affiche une **pilule flottante permanente** (style Xiaomi HyperOS / Dynamic Island) autour de la caméra frontale pendant la charge, avec la puissance (`90W MAX` ou palier détecté) et le **pourcentage exact à 2 décimales** (`44,24% ⚡`).

## Fonctionnalités

- **Pilule permanente pendant la charge** : s'affiche automatiquement dès le branchement du chargeur et disparaît au débranchement (aucune consommation CPU en veille).
- **Pourcentage précis à 0,01 %** : combine le compteur matériel `CHARGE_COUNTER` et l'intégration coulombmétrique en temps réel du courant (`CURRENT_NOW`) pour un incrément fluide et fidèle.
- **Paliers & Mode Max** :
  - Style exact `90W MAX` (ou profils `Auto`, `33W`, `45W`, `67W`, `90W MAX`, `120W MAX`).
  - Choix entre **Style exact**, **Watts réels en direct** ou **Alternance automatique**.
  - Option **Mode Max / Charge rapide uniquement** avec seuil en Watts réglable.
- **Panneau détaillé au toucher** : appuyez sur la pilule pour afficher la puissance réelle (W), le pic de session, le courant (mA), la tension (V), la température (°C) et le temps restant estimé.
- **Alignement caméra & calibration** : mode aperçu en direct pour régler la position verticale, la largeur et la hauteur autour du poinçon caméra, ainsi qu'un multiplicateur `1x / 2x` pour les batteries double cellule.

## Téléchargement & Installation (Android 8.0+)

1. Téléchargez directement l'APK signé : **[HyperCharge-v1.0.0.apk](https://github.com/mohamedaminesouguir-star/hypercharge-island/raw/main/releases/HyperCharge-v1.0.0.apk)** (ou depuis la page [Releases](https://github.com/mohamedaminesouguir-star/hypercharge-island/releases/tag/v1.0.0)).
2. Installez l'APK sur votre téléphone Android (autorisez l'installation depuis des sources inconnues si demandé).
3. Ouvrez **HyperCharge** et accordez :
   - **Superposition d'écran** *(obligatoire)*
   - **Notifications silencieuses** *(Android 13+)*
   - **Batterie sans restriction** *(recommandé sur Xiaomi HyperOS)*

## Compiler depuis les sources

Prérequis : JDK 17+, Android SDK (API 35), Gradle 8.8+.

```bash
gradle assembleDebug
```

Pour générer une version release signée :

```bash
export HYPERCHARGE_KEYSTORE_FILE=/chemin/vers/votre-keystore.jks
export HYPERCHARGE_STORE_PASSWORD=***
export HYPERCHARGE_KEY_ALIAS=***
export HYPERCHARGE_KEY_PASSWORD=***
gradle assembleRelease
```

## Licence

MIT
