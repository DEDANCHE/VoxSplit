# Changelog

## [1.0.13] - 2026-12-27
### Fixed
- Restored pristine **FP32 `Kim_Vocal_2.onnx` (64 MB)** in `release-apk.yml` (removed FP16 conversion that overflowed unnormalized MDX-Net STFT magnitudes and caused severe audio distortion).
- Enforced bit-exact **`batch_size = 1` inference** in `MdxVocalSeparator.kt` while keeping the `TURBO 2×` dual-worker pipeline, FP32 4-thread STFT, `NNAPI`, live °C temperature, and `× RT` speed.
- Auto-refreshed cached bundled `(INTÉGRÉ)` models on startup in `MainActivity.kt` so upgrading from `v1.0.12` immediately replaces the 32 MB FP16 file with the clean 64 MB FP32 model.

## [1.0.12] - 2026-12-27
### Added
- **FP32 4-thread STFT/iSTFT** (`mdx_stft.hpp`) & NEON-friendly compiler flags (`CMakeLists.txt`).
- **`TURBO 2×` dual-worker ORT pipeline** + dynamic **`batch_size = 2` (`[B2]`)** inference, `ExecutionMode.PARALLEL`, `set_denormal_as_zero=1`, and performance-core priority.
- **Optional `NNAPI` acceleration toggle** (with automatic fallback to XNNPACK NEON) and thread chips expanded to **`4T / 6T / 8T / 9T`** (`8T` default on Tensor G3).
- **Automatic FP16 ONNX model conversion** (`keep_io_types=True`) in `release-apk.yml` with safe fallback to FP32.
- **Live °C battery temperature** and real-time **`× RT` separation speed** indicators.
- **Multi-file batch queue** (`OpenMultipleDocuments`) with `[1/N]` progress & immediate temp cleanup.
- **Instant `ANALYSER BPM / KEY`** button (fast 60 s mono decode without running AI separation).
- **Camelot Wheel notation** (`Am / 8A`) in badge and optional filename tags (`TAGS NOM`).
- **Studio DSP post-processing**: smooth **`-0.3 dBFS` soft-limiter**, **`-45 dBFS` vocal noise gate** (vocals only), and **`-1 dBFS` peak normalization**.
- **A/B synced preview** with seek bar (`Slider` + `mm:ss / mm:ss`).
- **Android incoming share** (`ACTION_SEND` / `ACTION_SEND_MULTIPLE` for `audio/*`).

## [1.0.11] - 2026-12-26
### Added
- Display input audio track duration immediately upon selection (`MediaMetadataRetriever` with `MediaExtractor` fallback) and refine with exact decoded duration.
- Added non-truncated `trailingTag` duration on the `AUDIO:` picker row and `DUR:` entry in the status info badge.

## [1.0.10] - 2026-12-26
### Added
- Export dual vocals + phase-coherent instrumental (`mix - vocals`, without `hp80Hz` on instrumental) in exact original input format.
- Live 1-second ticking elapsed (`ÉCOULÉ`) and remaining (`RESTANT`) duration timers during processing.
- Direct button to open the chosen SAF destination folder (`OUVRIR DOSSIER DE DESTINATION`) with multi-intent fallbacks.
- Side-by-side `PREVIEW VOX` / `PREVIEW INST` and `SHARE VOX` / `SHARE INST` controls.
- Removed `PRISM` theme (pure monochrome black/white UI) and enlarged primary `EXTRACT ACAPELLA` / `STOP` button (`64.dp`).
- Exploited thermal headroom (`4T/5T/6T/8T`, `allow_spinning=1`, pauses only on `SEVERE`/`CRITICAL`).
- 3-pass DSP refinement for `bpm_detector.hpp` (3-band percussive onset, silence trimming, crest-weighted Pearson ACF, 4/4 comb, Ellis prior, phase-locked beat-grid verification) and `key_detector.hpp` (4x anti-aliased decimation, adaptive tuning, sidelobe suppression, `clarity^2` weighting, bass tonic boost, Sha'ath/Temperley profiles).

### Fixed
- Reused `audio.left`/`audio.right` in-place for the instrumental stem in `MdxVocalSeparator.kt` (~100 MB peak RAM saved on long tracks).
- Fixed missing `G#` bass pitch class in `key_detector.hpp` (`midi <= 56` for full `A2..G#3` octave).
- Enforced concave-down guard (`denom < -1e-9f`) in parabolic BPM interpolation and local `combScores` peak snapping for harmonic ratios.
- Normalized saved/detected thread counts to `4/5/6/8T` in `AppPrefs.kt`, `CpuTopologyProfiler.kt`, `MainActivity.kt`, and `AcapellaForegroundService.kt`.
- Added `cancelRequested` guards right after vocals and instrumental WAV exports to prevent false error states on user stop.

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
