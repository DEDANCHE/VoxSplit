# VoxSplitP8P

Application Android hors ligne de séparation vocale et d'analyse audio (BPM / tonalité) optimisée pour `arm64-v8a` (Google Pixel Tensor G2+, Snapdragon, MediaTek).

## Fonctionnalités
- Séparation vocale hors ligne via **ONNX Runtime Android 1.32.0** (aligné 16 KB) + modèle **`Kim_Vocal_2` (MDX-Net)**.
- Décodage audio **MediaCodec** (`mp3`, `wav`, `flac`, `m4a`, `aac`, `ogg`) en PCM float stéréo 44,1 kHz.
- STFT/iSTFT mixte-radix **C++20** (`n_fft = 7680`, `hop = 1024`), filtre passe-haut 80 Hz, détection BPM et tonalité.
- Export WAV 16/24-bit dans `Music/VoxSplit/` via `MediaStore`, préécoute A/B et profilage thermique Android 29+.

## Licence & Crédits
- Distribué sous licence **GNU GPL-3.0** — voir [LICENSE](./LICENSE).
- Détails des bibliothèques, modèles IA et crédits complets : [THIRD_PARTY_LICENSES.md](./THIRD_PARTY_LICENSES.md) (et page **`ABOUT`** dans l'app).
- **VIBECODED WITH GEMINI**
