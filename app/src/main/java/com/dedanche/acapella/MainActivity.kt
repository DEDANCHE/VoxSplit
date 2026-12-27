package com.dedanche.acapella

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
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

class MainActivity : ComponentActivity() {
    private val previewPlayer = AudioPreviewPlayer()
    private var activePreview by mutableStateOf(ActivePreview.NONE)
    private var isPreviewPreparing by mutableStateOf(false)

    private var selectedAudioUris by mutableStateOf<List<Uri>>(emptyList())
    private var selectedAudioNames by mutableStateOf<List<String>>(emptyList())
    private var selectedAudioDurationSec by mutableStateOf<Int?>(null)
    private var isQuickAnalyzing by mutableStateOf(false)
    private var selectedOutputTreeUri by mutableStateOf<String?>(null)
    private var selectedOutputLabel by mutableStateOf<String?>(null)
    private var selectedModelPath by mutableStateOf<String?>(null)
    private var selectedModelName by mutableStateOf<String?>(null)
    private var pendingStartAfterFolderPick = false
    private var showAbout by mutableStateOf(false)
    private var uiState by mutableStateOf(AcapellaUiState())

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* no-op */ }

    private val audioPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isEmpty()) return@registerForActivityResult
            uris.forEach { uri ->
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            selectedAudioUris = uris
            selectedAudioNames = uris.map { queryDisplayName(it) ?: it.lastPathSegment ?: "audio" }
            selectedAudioDurationSec = null
            ServiceStatusBus.resetIdle()
            if (uris.size == 1) {
                val firstUri = uris.first()
                lifecycleScope.launch {
                    val durationSec = withContext(Dispatchers.IO) {
                        AudioDecoder.probeDurationSec(this@MainActivity, firstUri)
                    }
                    if (selectedAudioUris.firstOrNull() == firstUri && selectedAudioUris.size == 1) {
                        selectedAudioDurationSec = durationSec
                    }
                }
            }
        }

    private val folderPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) {
                pendingStartAfterFolderPick = false
                return@registerForActivityResult
            }
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            selectedOutputTreeUri = uri.toString()
            selectedOutputLabel = formatTreeLabel(uri)
            persistState(uiState)

            if (pendingStartAfterFolderPick) {
                pendingStartAfterFolderPick = false
                launchExtractionService()
            }
        }

    private val modelPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            importModelFromUri(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()

        val topo = CpuTopologyProfiler.detect(minThreads = 4, maxThreads = 9)
        val thermal = ThermalMonitor.snapshot(this)
        val saved = AppPrefs.load(this, topo.recommendedIntraThreads, fallbackOverlap = 1)
        selectedModelPath = saved.modelPath?.takeIf { File(it).exists() }
        selectedModelName = if (selectedModelPath != null) saved.modelDisplayName else null
        selectedOutputTreeUri = saved.outputTreeUri
        selectedOutputLabel = saved.outputTreeLabel

        val needsBundledRefresh = selectedModelPath == null ||
            selectedModelName?.contains("(INTÉGRÉ)") == true
        if (needsBundledRefresh) {
            lifecycleScope.launch {
                val bundled = withContext(Dispatchers.IO) {
                    ModelAssetManager.ensureBundledModel(this@MainActivity)
                }
                if (bundled != null && needsBundledRefresh) {
                    selectedModelPath = bundled.path
                    selectedModelName = bundled.displayName
                    persistState(uiState)
                }
            }
        }

        val overlapLabel = overlapModeLabel(saved.overlapMode)
        uiState = AcapellaUiState(
            hp80Hz = saved.hp80Hz,
            intraThreads = saved.intraThreads,
            overlapMode = saved.overlapMode,
            turbo2x = saved.turbo2x,
            useNnapi = saved.useNnapi,
            softLimit = saved.softLimit,
            vocalGate = saved.vocalGate,
            normalizePeak = saved.normalizePeak,
            includeTagsInName = saved.includeTagsInName,
            cpuSummary = "${topo.fastCores}/${topo.totalCores}C",
            thermalLabel = thermal.label,
            tempC = thermal.tempC,
            statusText = "PRET (${formatAccelLabel(saved.intraThreads, saved.turbo2x, saved.useNnapi)} / $overlapLabel / XNNPACK)"
        )
        handleIncomingShareIntent(intent)

        setContent {
            val runState by ServiceStatusBus.state.collectAsState()
            val showServiceStatus = runState.isRunning ||
                runState.isCancelling ||
                runState.isError ||
                runState.isCancelled ||
                runState.lastOutputName != null ||
                runState.statusText == "ANALYSE TERMINÉE"

            val displayAudioName = when {
                selectedAudioNames.size > 1 -> "${selectedAudioNames.first()} (+${selectedAudioNames.size - 1})"
                selectedAudioNames.size == 1 -> selectedAudioNames.first()
                else -> runState.activeAudioName
            }

            val merged = uiState.copy(
                isRunning = runState.isRunning,
                isCancelling = runState.isCancelling,
                isError = runState.isError,
                progressPct = runState.progressPct,
                thermalLabel = runState.liveThermalLabel ?: uiState.thermalLabel,
                tempC = runState.liveTempC ?: uiState.tempC,
                speedRt = runState.speedRt,
                batchIndex = runState.batchIndex,
                batchTotal = runState.batchTotal,
                jobStartElapsedMs = runState.jobStartElapsedMs,
                remainingUpdatedAtMs = runState.remainingUpdatedAtMs,
                elapsedSec = runState.elapsedSec,
                remainingSec = runState.remainingSec,
                selectedAudioName = displayAudioName,
                selectedAudioCount = selectedAudioUris.size,
                isQuickAnalyzing = isQuickAnalyzing,
                selectedOutputLabel = selectedOutputLabel,
                hasOutputFolder = !selectedOutputTreeUri.isNullOrBlank(),
                selectedModelName = selectedModelName,
                detectedBpm = runState.detectedBpm,
                detectedKey = runState.detectedKey,
                sourceFormatLabel = runState.sourceFormatLabel,
                sourceDurationSec = runState.sourceDurationSec ?: selectedAudioDurationSec,
                lastOutputName = runState.lastOutputName,
                lastInstName = runState.lastInstName,
                activePreview = activePreview,
                isPreviewPreparing = isPreviewPreparing,
                statusText = if (showServiceStatus) {
                    runState.statusText
                } else {
                    "PRET (${formatAccelLabel(uiState.intraThreads, uiState.turbo2x, uiState.useNnapi)} / ${overlapModeLabel(uiState.overlapMode)} / XNNPACK)"
                }
            )
            BackHandler(enabled = showAbout) {
                showAbout = false
            }
            if (showAbout) {
                AboutScreen(onBack = { showAbout = false })
            } else {
                AcapellaScreen(
                    state = merged,
                    onOpenAbout = { showAbout = true },
                    onPickAudio = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                    onQuickAnalyze = { runQuickAnalysis() },
                    onPickOutputFolder = {
                        pendingStartAfterFolderPick = false
                        folderPickerLauncher.launch(null)
                    },
                    onOpenOutputFolder = { openOutputFolder(selectedOutputTreeUri) },
                    onPickModel = { modelPickerLauncher.launch(arrayOf("*/*")) },
                    onSelectThreads = { threads ->
                        persistState(uiState.copy(intraThreads = AppPrefs.normalizeThreads(threads)))
                    },
                    onSelectOverlap = { mode ->
                        persistState(uiState.copy(overlapMode = mode.coerceIn(0, 2)))
                    },
                    onToggleHp80Hz = {
                        persistState(uiState.copy(hp80Hz = !uiState.hp80Hz))
                    },
                    onToggleTurbo2x = {
                        persistState(uiState.copy(turbo2x = !uiState.turbo2x))
                    },
                    onToggleNnapi = {
                        persistState(uiState.copy(useNnapi = !uiState.useNnapi))
                    },
                    onToggleSoftLimit = {
                        persistState(uiState.copy(softLimit = !uiState.softLimit))
                    },
                    onToggleVocalGate = {
                        persistState(uiState.copy(vocalGate = !uiState.vocalGate))
                    },
                    onToggleNormalizePeak = {
                        persistState(uiState.copy(normalizePeak = !uiState.normalizePeak))
                    },
                    onToggleIncludeTags = {
                        persistState(uiState.copy(includeTagsInName = !uiState.includeTagsInName))
                    },
                    onTogglePreviewVox = { togglePreview(ActivePreview.VOCALS, runState.lastOutputUri) },
                    onTogglePreviewInst = { togglePreview(ActivePreview.INSTRUMENTAL, runState.lastInstUri) },
                    onSeekPreview = { posMs -> previewPlayer.seekTo(posMs) },
                    getPreviewProgress = { previewPlayer.currentPositionMs() to previewPlayer.durationMs() },
                    onShareVox = { shareWav(runState.lastOutputUri, "Partager les voix") },
                    onShareInst = { shareWav(runState.lastInstUri, "Partager l'instrumental") },
                    onStopSplit = {
                        val stopIntent = Intent(this, AcapellaForegroundService::class.java).apply {
                            action = AcapellaForegroundService.ACTION_STOP
                        }
                        startService(stopIntent)
                    },
                    onStartSplit = {
                        if (runState.isRunning || runState.isCancelling) return@AcapellaScreen
                        if (selectedAudioUris.isEmpty()) {
                            ServiceStatusBus.setError("CHOISIR UN FICHIER AUDIO D'ABORD")
                            return@AcapellaScreen
                        }
                        val treeStr = selectedOutputTreeUri
                        val hasWritePerm = !treeStr.isNullOrBlank() &&
                            hasPersistedWritePermission(Uri.parse(treeStr))
                        if (!hasWritePerm) {
                            selectedOutputTreeUri = null
                            selectedOutputLabel = null
                            pendingStartAfterFolderPick = true
                            folderPickerLauncher.launch(null)
                            return@AcapellaScreen
                        }
                        launchExtractionService()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        val uris: List<Uri> = when (action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) listOf(uri) else emptyList()
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                list.orEmpty().filterNotNull()
            }
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        selectedAudioUris = uris
        selectedAudioNames = uris.map { queryDisplayName(it) ?: it.lastPathSegment ?: "audio" }
        selectedAudioDurationSec = null
        ServiceStatusBus.resetIdle()
        if (uris.size == 1) {
            val firstUri = uris.first()
            lifecycleScope.launch {
                val durationSec = withContext(Dispatchers.IO) {
                    AudioDecoder.probeDurationSec(this@MainActivity, firstUri)
                }
                if (selectedAudioUris.firstOrNull() == firstUri && selectedAudioUris.size == 1) {
                    selectedAudioDurationSec = durationSec
                }
            }
        }
    }

    private fun formatAccelLabel(threads: Int, turbo2x: Boolean, useNnapi: Boolean): String =
        buildString {
            append("${threads}T")
            if (useNnapi) append(" NNAPI")
            else if (turbo2x) append(" 2×")
        }

    private fun runQuickAnalysis() {
        val targetUri = selectedAudioUris.firstOrNull() ?: return
        val targetName = selectedAudioNames.firstOrNull()
        if (isQuickAnalyzing || ServiceStatusBus.state.value.isRunning) return
        if (!NativeEngine.isLibraryLoaded) {
            ServiceStatusBus.setError("LIBRAIRIE NATIVE ABSENTE")
            return
        }
        isQuickAnalyzing = true
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    val decoded = AudioDecoder.decodeMonoForAnalysis(this@MainActivity, targetUri, maxSeconds = 60)
                        ?: return@withContext null
                    val bpm = runCatching {
                        NativeEngine.analyzeBpm(decoded.mono, decoded.sampleRate)
                    }.getOrDefault(0f)
                    val key = runCatching {
                        NativeEngine.analyzeKey(decoded.mono, decoded.sampleRate)
                    }.getOrDefault("N/A")
                    Triple(bpm, key, decoded)
                }
                if (result == null) {
                    ServiceStatusBus.setError("ANALYSE BPM/KEY ÉCHOUÉE")
                } else {
                    val (bpm, key, decoded) = result
                    ServiceStatusBus.setQuickAnalysis(
                        audioName = targetName,
                        bpm = bpm,
                        key = key,
                        sourceFormatLabel = decoded.sourceFormatLabel,
                        sourceDurationSec = decoded.durationSec ?: selectedAudioDurationSec
                    )
                }
            } finally {
                isQuickAnalyzing = false
            }
        }
    }

    private fun overlapModeLabel(mode: Int): String = when (mode) {
        0 -> "FAST"
        2 -> "HIGH"
        else -> "BAL"
    }

    private fun hasPersistedWritePermission(treeUri: Uri): Boolean = runCatching {
        contentResolver.persistedUriPermissions.any { it.uri == treeUri && it.isWritePermission }
    }.getOrDefault(false)

    private fun openOutputFolder(treeUriStr: String?) {
        if (treeUriStr.isNullOrBlank()) return
        val treeUri = Uri.parse(treeUriStr)
        val docUri = runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        }.getOrDefault(treeUri)

        val dirIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(docUri, DocumentsContract.Document.MIME_TYPE_DIR)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = runCatching { startActivity(dirIntent) }.isSuccess
        if (!opened) {
            val treeDirIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(treeUri, DocumentsContract.Document.MIME_TYPE_DIR)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val openedTreeDir = runCatching { startActivity(treeDirIntent) }.isSuccess
            if (!openedTreeDir) {
                val fallback = Intent(Intent.ACTION_VIEW, treeUri).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { startActivity(fallback) }.onFailure {
                    ServiceStatusBus.setError("AUCUN GESTIONNAIRE DE FICHIERS DISPONIBLE")
                }
            }
        }
    }

    private fun launchExtractionService() {
        stopPreview()
        val intent = Intent(this, AcapellaForegroundService::class.java).apply {
            putExtra(AcapellaForegroundService.EXTRA_INTRA_THREADS, uiState.intraThreads)
            putExtra(AcapellaForegroundService.EXTRA_OVERLAP_MODE, uiState.overlapMode)
            putExtra(AcapellaForegroundService.EXTRA_TURBO_2X, uiState.turbo2x)
            putExtra(AcapellaForegroundService.EXTRA_USE_NNAPI, uiState.useNnapi)
            putExtra(AcapellaForegroundService.EXTRA_SOFT_LIMIT, uiState.softLimit)
            putExtra(AcapellaForegroundService.EXTRA_VOCAL_GATE, uiState.vocalGate)
            putExtra(AcapellaForegroundService.EXTRA_NORMALIZE_PEAK, uiState.normalizePeak)
            putExtra(AcapellaForegroundService.EXTRA_INCLUDE_TAGS, uiState.includeTagsInName)
            putExtra(AcapellaForegroundService.EXTRA_HP_80HZ, uiState.hp80Hz)
            selectedModelPath?.let { putExtra(AcapellaForegroundService.EXTRA_MODEL_PATH, it) }
            selectedAudioUris.firstOrNull()?.let {
                putExtra(AcapellaForegroundService.EXTRA_INPUT_URI, it.toString())
            }
            selectedAudioNames.firstOrNull()?.let {
                putExtra(AcapellaForegroundService.EXTRA_AUDIO_NAME, it)
            }
            putStringArrayListExtra(
                AcapellaForegroundService.EXTRA_INPUT_URIS,
                ArrayList(selectedAudioUris.map { it.toString() })
            )
            putStringArrayListExtra(
                AcapellaForegroundService.EXTRA_AUDIO_NAMES,
                ArrayList(selectedAudioNames)
            )
            selectedAudioDurationSec?.let {
                putExtra(AcapellaForegroundService.EXTRA_AUDIO_DURATION_SEC, it)
            }
            selectedOutputTreeUri?.let { putExtra(AcapellaForegroundService.EXTRA_OUTPUT_TREE_URI, it) }
            selectedOutputLabel?.let { putExtra(AcapellaForegroundService.EXTRA_OUTPUT_TREE_LABEL, it) }
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun formatTreeLabel(uri: Uri): String = runCatching {
        val docId = DocumentsContract.getTreeDocumentId(uri)
        docId.substringAfter(':').ifBlank { docId }
    }.getOrDefault(uri.lastPathSegment ?: "DOSSIER CHOISI")

    private fun persistState(next: AcapellaUiState) {
        uiState = next
        AppPrefs.save(
            context = this,
            hp80Hz = next.hp80Hz,
            intraThreads = next.intraThreads,
            overlapMode = next.overlapMode,
            turbo2x = next.turbo2x,
            useNnapi = next.useNnapi,
            softLimit = next.softLimit,
            vocalGate = next.vocalGate,
            normalizePeak = next.normalizePeak,
            includeTagsInName = next.includeTagsInName,
            modelPath = selectedModelPath,
            modelDisplayName = selectedModelName,
            outputTreeUri = selectedOutputTreeUri,
            outputTreeLabel = selectedOutputLabel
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

    private fun togglePreview(slot: ActivePreview, uri: Uri?) {
        val targetUri = uri ?: return
        if (isPreviewPreparing) return
        if (activePreview == slot && previewPlayer.isPlaying()) {
            stopPreview()
            return
        }
        // Preserve timestamp when A/B switching between Vocals and Instrumental
        val syncPosMs = if (activePreview != ActivePreview.NONE && activePreview != slot) {
            previewPlayer.currentPositionMs()
        } else {
            0
        }
        stopPreview()
        activePreview = slot
        isPreviewPreparing = true
        val ok = previewPlayer.playUriAsync(
            context = this,
            uri = targetUri,
            seekToMs = syncPosMs,
            onPrepared = {
                runOnUiThread {
                    isPreviewPreparing = false
                }
            },
            onStopped = {
                runOnUiThread {
                    isPreviewPreparing = false
                    activePreview = ActivePreview.NONE
                }
            }
        )
        if (!ok) {
            isPreviewPreparing = false
            activePreview = ActivePreview.NONE
        }
    }

    private fun stopPreview() {
        previewPlayer.stop()
        isPreviewPreparing = false
        activePreview = ActivePreview.NONE
    }

    override fun onPause() {
        stopPreview()
        super.onPause()
    }

    override fun onDestroy() {
        stopPreview()
        super.onDestroy()
    }

    private fun shareWav(uri: Uri?, title: String) {
        val targetUri = uri ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, targetUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(shareIntent, title))
        }.onFailure {
            ServiceStatusBus.setError("PARTAGE INDISPONIBLE")
        }
    }
}
