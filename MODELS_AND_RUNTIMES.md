# Poids et runtimes nécessaires — VoxSplitP8P

Ce document récapitule les runtimes natifs, les modèles de séparation vocale (`.onnx` -> `.ort`) et les modes de distribution pour **VoxSplitP8P v1.0.0**.

## 1. Runtime natif (non commité dans Git)
- **Moteur** : ONNX Runtime Mobile (`arm64-v8a`, C++20/JNI)
- **Emplacement attendu** :
  - `app/third_party/onnxruntime-android/headers/`
  - `app/third_party/onnxruntime-android/jni/arm64-v8a/libonnxruntime.so`
- **Alignement mémoire** : vérifier `2**14` (16 KB) minimum via `llvm-objdump -p libonnxruntime.so | grep LOAD` et `zipalign -c -P 16 -v 4`.

## 2. Poids de modèles (`.onnx` -> `.ort`)
- **Stratégie v1.0.0** : privilégier **un modèle principal par défaut** (ex. **MDX-Net** pour la prévisibilité en `arm64-v8a`), et garder **Mel-Band / BS-RoFormer** ou **HTDemucs** en profil optionnel (SAF / pack séparé) plutôt que tout empiler dans le bundle.
- **Conversion locale** :
  ```bash
  pip install onnxruntime onnx
  python -m onnxruntime.tools.convert_onnx_models_to_ort ./models/vocal_model.onnx \
    --optimization_style Fixed \
    --target_platform arm64
  ```
- **Sorties** : `vocal_model.ort` (exclu du dépôt Git) et `vocal_model.required_operators.config`.

## 3. Distribution & chargement
- **Play Asset Delivery (PAD `on-demand`)** : pack d'assets séparé (ex. `vocal_model_pack`) téléchargé à la demande avec consentement Wi-Fi/données.
- **Repli SAF (hors Play / tests locaux)** : sélection d'un fichier `.ort` local via le sélecteur Android.
- **Licences** : vérifier les droits de redistribution de chaque checkpoint avant toute publication Play Store.
