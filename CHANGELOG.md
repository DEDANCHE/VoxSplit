# Changelog

## [1.0.9] - 2026-12-26
### Fixed & Hardened
- Enforced 16 KB ELF page alignment (`-Wl,-z,max-page-size=16384`) on `libvocal_engine.so` and added automated `readelf` verification in CI.
- Removed obsolete `third_party/onnxruntime-android` CMake block (ORT 1.32.0 comes from Maven Central).
- Expanded WAV header bit-depth probe from 256 B to 8 KB to handle Broadcast Wave (`bext`, `JUNK`, `LIST/INFO`) headers.
- Added `NativeEngine.resetCancel()` and `gCancelled` guards across STFT, iSTFT and WAV export JNI calls.
- Preserved previous stem output metadata (`PREVIEW` / `SHARE WAV`) in `ServiceStatusBus.setError(...)`.
- Streamlined `release-apk.yml` to bundle the verified `.onnx` model directly (optimized on-device by ORT 1.32.0 + XNNPACK).

## [1.0.8] - 2026-12-26
### Fixed
- Exact MDX-Net tail chunk anchoring and overlap-add fade lengths (prevents end-of-track volume drop).
- Model-aware `MdxParams.forModelPath(...)` presets (`Kim_Vocal_2` `n_fft=7680`, `Voc_FT`/`Inst_HQ` `6144`, `MDXNET_Main` `6144/dimF=2048`).
- Upgraded `AudioDecoder` input resampling to 4-point cubic Hermite (Catmull-Rom).
- Race-free session handling encapsulated inside `AudioPreviewPlayer`.
- Refreshed `startForeground` on duplicate service starts and queried actual SAF created display name.

## [1.0.7] - 2026-12-26
### Fixed
- Added explicit `ENCODING_PCM_24BIT_PACKED` and `ENCODING_PCM_32BIT` decoding (API 31+) and freed chunk lists after concatenation.
- Replaced dead `CHUNK (6S/8S/10S)` selector with real `OVERLAP / QUALITÉ (FAST / BAL / HIGH)` control (`4096 / 8192 / 16384`).
- Upgraded `key_detector.hpp` to Hann-windowed Goertzel across C2–B5 with `NaN` resilience and L2 normalization (tested with `Am` triad in CI).
- Added thread-safe FFT/Hann plan cache in `mdx_stft.hpp` and 64 KB buffered writer in `wav_export.hpp`.
- Added `WAKE_LOCK`, `android:largeHeap="true"`, `BackHandler` on `ABOUT`, `openFd` asset integrity check, SAF write permission check, and cleaned dead JNI stubs.

## [1.0.6] - 2026-12-20
### Fixed
- Upgraded `bpm_detector.hpp` to 2-band percussive onset (kick 180 Hz + snare/hat 2.5 kHz) with harmonic comb, Ellis (2007) prior, and parabolic interpolation.

## [1.0.5] - 2026-12-20
### Added
- Direct `Uri` preview of the exported WAV in its original format without conversion.

## [1.0.4] - 2026-12-20
### Added
- Exact source-format WAV export, SAF output folder picker (`OpenDocumentTree`), and removed forced 24-bit toggle.

## [1.0.3] - 2026-12-20
### Added
- Automatic source sample rate & bit-depth detection (WAV/FLAC headers + `MediaFormat`) and C++20 cubic Hermite resampling.

## [1.0.2] - 2026-12-20
### Added
- Iterative Stockham mixed-radix (2-3-5) FFT (`mdx_stft.hpp`), XNNPACK ARM64 NEON EP, direct `floatBuffer` read, Tensor G3 `5/9C` detection, live ETA, and full-mix BPM/Key badge.

## [1.0.1] - 2026-12-20
### Added
- Integrated `Kim_Vocal_2` AI model, ONNX Runtime Android 1.32.0, `MediaCodec` decoder, `ABOUT // CREDITS` screen, and GNU GPL-3.0 licensing.
