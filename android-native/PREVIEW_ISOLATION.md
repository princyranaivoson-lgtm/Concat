# Aperçus isolés Android

## Packages visuels

Dans l’onglet de catalogue, toucher un effet, un filtre ou une transition ouvre maintenant un aperçu distinct. La commande **Appliquer** reste séparée et n’est activée que lorsqu’une cible valide est sélectionnée. Le rendu natif passe par `concat_host::cards::render_preview`, réutilise `Card::of`, `Painter` et le compositeur réel, puis renvoie une image RGBA de 360 × 360 à Compose. Il n’ouvre pas de session, ne lit pas le document de montage et n’envoie aucun `edit.apply`.

L’aperçu utilise l’image de démonstration intégrée au catalogue et les paramètres par défaut du package (ainsi que ses réglages `[card]` éventuels). Les packages visuels — effets, filtres et transitions — sont rendus par leur pipeline réel; les effets de texte utilisent l’exemple de titre du moteur. L’image n’est donc pas la vidéo actuellement sélectionnée et ne reflète pas des paramètres personnalisés saisis dans la chaîne. Si aucun renderer GPU/logiciel ne peut s’initialiser, l’interface affiche une erreur au lieu d’une vignette de substitution.

Les packages audio ne produisent pas d’image via `Card::of`. L’interface explique cette limite; elle ne prétend ni auditionner ni prévisualiser leur traitement audio.

## Mouvements de clip

Le panneau Animation garde localement les choix et la durée jusqu’à la coche de confirmation. Le bouton de fermeture annule ces choix. Pour son exemple animé, Compose demande des poses à `concat_core::motion::Move` ou `Cycle` via `EditorApi.motion_pose`; le calcul ne consulte ni ne change le projet. Le rectangle « Concat » est un support graphique de démonstration de la pose, pas une vidéo de démonstration. Si le moteur natif est absent (pont factice de développement), le panneau indique que l’aperçu du moteur n’est pas disponible.

## Compilation

Sur une machine avec les prérequis Android du dépôt, générer le moteur et les bindings, puis assembler l’application :

```sh
cd android-native
./build-rust.sh release
./gradlew :app:assembleRelease
```

Pour l’émulateur x86_64 et le smoke test documenté, voir `README.md`. L’APK doit être produit et vérifié sur un environnement équipé du SDK/NDK Android, des cibles Rust Android et des dépendances natives décrites dans ce dépôt.
