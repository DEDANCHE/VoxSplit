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

    private var selectedAudioUri by mutableStateOf<Uri?>(null)
    private var selectedAudioName by mutableStateOf<String?>(null)
    private var selectedAudioDurationSec by mutableStateOf<Int?>(null)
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
            selectedAudioDurationSec = null
            ServiceStatusBus.resetIdle()
            lifecycleScope.launch {
                val durationSec = withContext(Dispatchers.IO) {
                    AudioDecoder.probeDurationSec(this@MainActivity, uri)
                }
                if (selectedAudioUri == uri) {
                    selectedAudioDurationSec = durationSec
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

        val topo = CpuTopologyProfiler.detect(minThreads = 4, maxThreads = 8)
        val thermal = ThermalMonitor.snapshot(this)
        val saved = AppPrefs.load(this, topo.recommendedIntraThreads, fallbackOverlap = 1)
        selectedModelPath = saved.modelPath?.takeIf { File(it).exists() }
        selectedModelName = if (selectedModelPath != null) saved.modelDisplayName else null
        selectedOutputTreeUri = saved.outputTreeUri
        selectedOutputLabel = saved.outputTreeLabel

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

        val overlapLabel = overlapModeLabel(saved.overlapMode)
        uiState = AcapellaUiState(
            hp80Hz = saved.hp80Hz,
            intraThreads = saved.intraThreads,
            overlapMode = saved.overlapMode,
            cpuSummary = "${topo.fastCores}/${topo.totalCores}C",
            thermalLabel = thermal.label,
            statusText = "PRET (${saved.intraThreads}T / $overlapLabel / XNNPACK)"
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
                jobStartElapsedMs = runState.jobStartElapsedMs,
                remainingUpdatedAtMs = runState.remainingUpdatedAtMs,
                elapsedSec = runState.elapsedSec,
                remainingSec = runState.remainingSec,
                selectedAudioName = selectedAudioName ?: runState.activeAudioName,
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
                    "PRET (${uiState.intraThreads}T / ${overlapModeLabel(uiState.overlapMode)} / XNNPACK)"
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
                    onTogglePreviewVox = { togglePreview(ActivePreview.VOCALS, runState.lastOutputUri) },
                    onTogglePreviewInst = { togglePreview(ActivePreview.INSTRUMENTAL, runState.lastInstUri) },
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
                        if (selectedAudioUri == null) {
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
            putExtra(AcapellaForegroundService.EXTRA_HP_80HZ, uiState.hp80Hz)
            selectedModelPath?.let { putExtra(AcapellaForegroundService.EXTRA_MODEL_PATH, it) }
            selectedAudioUri?.let { putExtra(AcapellaForegroundService.EXTRA_INPUT_URI, it.toString()) }
            selectedAudioName?.let { putExtra(AcapellaForegroundService.EXTRA_AUDIO_NAME, it) }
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
        stopPreview()
        activePreview = slot
        isPreviewPreparing = true
        val ok = previewPlayer.playUriAsync(
            context = this,
            uri = targetUri,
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
