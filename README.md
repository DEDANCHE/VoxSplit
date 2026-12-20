# VoxSplitP8P

Application Android hors ligne de séparation vocale et d'analyse audio (BPM / tonalité) optimisée pour `arm64-v8a` (Google Pixel Tensor G2+, Snapdragon, MediaTek).

## Prérequis
- Android Studio / JDK 17
- SDK ONNX Runtime Mobile placé dans `app/third_party/onnxruntime-android/`
- Modèle `.ort` fourni via Play Asset Delivery (`on-demand`) ou sélectionné localement via SAF (voir `MODELS_AND_RUNTIMES.md`).
