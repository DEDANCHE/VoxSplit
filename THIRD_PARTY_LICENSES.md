# Third-Party Licenses & Credits — VoxSplitP8P

**VoxSplitP8P** is licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](./LICENSE).

This project uses and credits the following third-party open-source software, architectures, and AI model weights (all compatible with GPL-3.0):

## 1. AI Models & Vocal Separation
- **Kim_Vocal_2 (MDX-Net)** — Kimberley Jensen
- **Ultimate Vocal Remover (UVR5)** — `Anjok07`, `aufr33`, `TRvlvr` (`UVR-MDX-NET-Voc_FT`, `UVR_MDXNET_Main`)
  - Upstream: https://github.com/Anjok07/ultimatevocalremovergui / https://github.com/TRvlvr/model_repo
  - License: **MIT**
- **KUIELab MDX-Net** — architecture reference
  - Upstream: https://github.com/kuielab/mdx-net
  - License: **MIT**
- **Hugging Face ONNX mirrors** used by GitHub Actions workflows:
  - `aaatmy/uvr-mdx-net-onnx`
  - `notabilia/uvr5-models`

> Note: Check upstream checkpoint terms and redistribution rights before commercial distribution.

## 2. Runtimes & Libraries
- **Microsoft ONNX Runtime Mobile (`onnxruntime-android` 1.32.0)** — **MIT License**
  - https://github.com/microsoft/onnxruntime
- **Android Jetpack Compose & AndroidX** (Google / AOSP) — **Apache License 2.0**
  - https://source.android.com/
- **Kotlin & Kotlinx Coroutines** (JetBrains) — **Apache License 2.0**
  - https://github.com/JetBrains/kotlin / https://github.com/Kotlin/kotlinx.coroutines
- **Android NDK / MediaCodec / MediaStore** — AOSP

## 3. DSP Algorithms & References
- **Krumhansl-Schmuckler key-finding profiles** (`key_detector.hpp`) — Carol L. Krumhansl & Mark A. Schmuckler
- **Cooley-Tukey mixed-radix FFT/iFFT** (`mdx_stft.hpp`)
- **Energy onset autocorrelation BPM estimation** (`bpm_detector.hpp`)
- **First-order RC 80 Hz high-pass filter** (`vocal_hp_filter.hpp`)

## 4. Credits
- Author: **André (`DEDANCHE`)** — https://github.com/DEDANCHE/VoxSplit
- **VIBECODED WITH GEMINI** (Google Gemini / Antigravity)
