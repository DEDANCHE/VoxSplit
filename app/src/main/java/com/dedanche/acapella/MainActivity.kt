package com.dedanche.acapella

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class PreviewSlot { NONE, STEM_16B, MASTER_24B }

class MainActivity : ComponentActivity() {
    private val previewPlayer = AudioPreviewPlayer()
    private var activePreviewSlot by mutableStateOf(PreviewSlot.NONE)
    private var activePreviewSessionId by mutableStateOf(0L)
    private var isPreviewPreparing by mutableStateOf(false)

    private var selectedAudioUri by mutableStateOf<Uri?>(null)
    private var selectedAudioName by mutableStateOf<String?>(null)
    private var selectedModelPath by mutableStateOf<String?>(null)
    private var selectedModelName by mutableStateOf<String?>(null)
    private var showAbout by mutableStateOf(false)
    private var uiState by mutableStateOf(AcapellaUiState())

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* no-op */ }

    private val audioPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            selectedAudioUri = uri
            selectedAudioName = queryDisplayName(uri) ?: uri.lastPathSegment ?: "audio"
        }

    private val modelPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            importModelFromUri(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()

        val topo = CpuTopologyProfiler.detect(minThreads = 2, maxThreads = 6)
        val thermal = ThermalMonitor.snapshot(this)
        val saved = AppPrefs.load(this, topo.recommendedIntraThreads, 8)
        selectedModelPath = saved.modelPath?.takeIf { File(it).exists() }
        selectedModelName = if (selectedModelPath != null) saved.modelDisplayName else null

        if (selectedModelPath == null) {
            lifecycleScope.launch {
                val bundled = withContext(Dispatchers.IO) {
                    ModelAssetManager.ensureBundledModel(this@MainActivity)
                }
                if (bundled != null && selectedModelPath == null) {
                    selectedModelPath = bundled.path
                    selectedModelName = bundled.displayName
                    persistState(uiState)
                }
            }
        }

        uiState = AcapellaUiState(
            prismMode = saved.prismMode,
            hp80Hz = saved.hp80Hz,
            export24b = saved.export24b,
            intraThreads = saved.intraThreads,
            chunkSec = saved.chunkSec,
            cpuSummary = "${topo.fastCores}/${topo.totalCores}C",
            thermalLabel = thermal.label,
            statusText = "PRET (${saved.intraThreads}T / ${saved.chunkSec}S / FP16)"
        )

        setContent {
            val runState by ServiceStatusBus.state.collectAsState()
            val showServiceStatus = runState.isRunning ||
                runState.isCancelling ||
                runState.isError ||
                runState.isCancelled ||
                runState.lastOutputName != null

            val merged = uiState.copy(
                isRunning = runState.isRunning,
                isCancelling = runState.isCancelling,
                isError = runState.isError,
                progressPct = runState.progressPct,
                thermalLabel = runState.liveThermalLabel ?: uiState.thermalLabel,
                selectedAudioName = selectedAudioName ?: runState.activeAudioName,
                selectedModelName = selectedModelName,
                detectedBpm = runState.detectedBpm,
                detectedKey = runState.detectedKey,
                sourceFormatLabel = runState.sourceFormatLabel,
                lastOutputPath = runState.lastOutputPath,
                lastMaster24Path = runState.lastMaster24Path,
                activePreviewSlot = activePreviewSlot,
                isPreviewPreparing = isPreviewPreparing,
                statusText = if (showServiceStatus) {
                    runState.statusText
                } else {
                    "PRET (${uiState.intraThreads}T / ${uiState.chunkSec}S / XNNPACK)"
                }
            )
            if (showAbout) {
                AboutScreen(
                    prismMode = uiState.prismMode,
                    onBack = { showAbout = false }
                )
            } else {
                AcapellaScreen(
                    state = merged,
                    onOpenAbout = { showAbout = true },
                    onPickAudio = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                onPickModel = { modelPickerLauncher.launch(arrayOf("*/*")) },
                onSelectThreads = { threads ->
                    persistState(uiState.copy(intraThreads = threads.coerceIn(2, 6)))
                },
                onSelectChunkSec = { sec ->
                    persistState(uiState.copy(chunkSec = sec.coerceIn(6, 10)))
                },
                onToggleHp80Hz = {
                    persistState(uiState.copy(hp80Hz = !uiState.hp80Hz))
                },
                onToggleExport24b = {
                    persistState(uiState.copy(export24b = !uiState.export24b))
                },
                onTogglePrismMode = {
                    persistState(uiState.copy(prismMode = !uiState.prismMode))
                },
                onTogglePreview16b = { togglePreviewSlot(PreviewSlot.STEM_16B, runState.lastOutputPath) },
                onTogglePreview24b = { togglePreviewSlot(PreviewSlot.MASTER_24B, runState.lastMaster24Path) },
                onShare = {
                    val share24 = activePreviewSlot == PreviewSlot.MASTER_24B && runState.lastMaster24Path != null
                    if (share24) {
                        shareWav(runState.lastUri24, runState.lastMaster24Path)
                    } else {
                        shareWav(runState.lastUri16, runState.lastOutputPath)
                    }
                },
                onStopSplit = {
                    val stopIntent = Intent(this, AcapellaForegroundService::class.java).apply {
                        action = AcapellaForegroundService.ACTION_STOP
                    }
                    startService(stopIntent)
                },
                onStartSplit = {
                    if (runState.isRunning || runState.isCancelling) return@AcapellaScreen
                    previewPlayer.stop()
                    activePreviewSlot = PreviewSlot.NONE
                    isPreviewPreparing = false
                    val intent = Intent(this, AcapellaForegroundService::class.java).apply {
                        putExtra(AcapellaForegroundService.EXTRA_INTRA_THREADS, uiState.intraThreads)
                        putExtra(AcapellaForegroundService.EXTRA_CHUNK_SEC, uiState.chunkSec)
                        putExtra(AcapellaForegroundService.EXTRA_EXPORT_24B, uiState.export24b)
                        putExtra(AcapellaForegroundService.EXTRA_HP_80HZ, uiState.hp80Hz)
                        selectedModelPath?.let { putExtra(AcapellaForegroundService.EXTRA_MODEL_PATH, it) }
                        selectedAudioUri?.let { putExtra(AcapellaForegroundService.EXTRA_INPUT_URI, it.toString()) }
                        selectedAudioName?.let { putExtra(AcapellaForegroundService.EXTRA_AUDIO_NAME, it) }
                    }
                    ContextCompat.startForegroundService(this, intent)
                }
            )
            }
        }
    }

    private fun persistState(next: AcapellaUiState) {
        uiState = next
        AppPrefs.save(
            context = this,
            prismMode = next.prismMode,
            hp80Hz = next.hp80Hz,
            export24b = next.export24b,
            intraThreads = next.intraThreads,
            chunkSec = next.chunkSec,
            modelPath = selectedModelPath,
            modelDisplayName = selectedModelName
        )
    }

    private fun importModelFromUri(uri: Uri) {
        val displayName = queryDisplayName(uri) ?: "model.ort"
        if (!displayName.endsWith(".ort", ignoreCase = true) &&
            !displayName.endsWith(".onnx", ignoreCase = true)
        ) {
            ServiceStatusBus.setError("FORMAT MODÈLE INVALIDE (.ORT/.ONNX REQUIS)")
            return
        }
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) {
                runCatching {
                    val modelsDir = File(filesDir, "models").apply { mkdirs() }
                    val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val dest = File(modelsDir, safeName)
                    val tmp = File(modelsDir, "$safeName.tmp")
                    contentResolver.openInputStream(uri)?.use { input ->
                        tmp.outputStream().buffered(64 * 1024).use { output -> input.copyTo(output) }
                    } ?: return@runCatching null
                    if (tmp.length() <= 0L) {
                        tmp.delete()
                        return@runCatching null
                    }
                    if (dest.exists()) dest.delete()
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                    dest
                }.getOrNull()
            }
            if (imported != null) {
                selectedModelPath = imported.absolutePath
                selectedModelName = displayName
                persistState(uiState)
            } else {
                ServiceStatusBus.setError("IMPORT MODÈLE ÉCHOUÉ")
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
    }.getOrNull()

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun togglePreviewSlot(slot: PreviewSlot, path: String?) {
        if (path.isNullOrBlank() || isPreviewPreparing) return
        if (activePreviewSlot == slot && previewPlayer.isPlaying(activePreviewSessionId)) {
            previewPlayer.stop()
            activePreviewSlot = PreviewSlot.NONE
            activePreviewSessionId = 0L
            return
        }
        isPreviewPreparing = true
        previewPlayer.stop()
        activePreviewSlot = slot
        activePreviewSessionId = 0L
        val startedId = previewPlayer.playAsync(
            path = path,
            onPrepared = { sid ->
                runOnUiThread { if (sid == activePreviewSessionId) isPreviewPreparing = false }
            },
            onStateChange = { sid, playing ->
                runOnUiThread {
                    if (sid == activePreviewSessionId && !playing) {
                        isPreviewPreparing = false
                        activePreviewSlot = PreviewSlot.NONE
                        activePreviewSessionId = 0L
                    }
                }
            }
        )
        activePreviewSessionId = startedId
        if (startedId == 0L) {
            isPreviewPreparing = false
            activePreviewSlot = PreviewSlot.NONE
        }
    }

    private fun shareWav(uri: Uri?, fallbackPath: String?) {
        lifecycleScope.launch {
            val targetUri = uri ?: withContext(Dispatchers.IO) {
                fallbackPath
                    ?.let { File(it) }
                    ?.takeIf { it.exists() }
                    ?.let { MediaStoreExporter.publishWav(this@MainActivity, it) }
            } ?: return@launch

            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, targetUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                startActivity(Intent.createChooser(shareIntent, "Partager l'acapella"))
            }.onFailure {
                ServiceStatusBus.setError("PARTAGE INDISPONIBLE")
            }
        }
    }

    override fun onPause() {
        previewPlayer.stop()
        activePreviewSlot = PreviewSlot.NONE
        isPreviewPreparing = false
        super.onPause()
    }

    override fun onDestroy() {
        previewPlayer.stop()
        activePreviewSlot = PreviewSlot.NONE
        isPreviewPreparing = false
        super.onDestroy()
    }
}
