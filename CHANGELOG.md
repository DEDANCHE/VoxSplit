# Changelog

## [1.0.0] - 2026-12-20
### Added
- Offline vocal separation and BPM/Key analysis pipeline (`Kotlin/Compose` + `C++20/JNI` + `ONNX Runtime Mobile`).
- Play Asset Delivery (`on-demand`) model loading with SAF fallback and SHA-256 verification.
- Pixel (Tensor G2+) thermal profiling and `sysfs` multi-core `fastCores` detection (`CpuTopologyProfiler`).
- JNI thermal pause propagation (`moderatePauseMs`, `severePauseMs`) and UI quick selectors (`2/4/6T`, `6/8/10S`).
- Persistent settings (`AppPrefs`), `MediaStore` export to `Music/VoxSplit/`, and session-guarded A/B preview (`16B` vs `24B` with `prepareAsync()`).
- Atomic `.wav` promotion with orphan `.wav.tmp` cleanup on `STOP`/crash, `StatFs` space guard, and `SHARE` intent.
- GitHub Actions CI for C++20 DSP header checks and conditional Android debug builds.
