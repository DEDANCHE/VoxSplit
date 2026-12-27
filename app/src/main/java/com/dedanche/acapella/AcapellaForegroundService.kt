package com.dedanche.acapella

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.roundToInt

class AcapellaForegroundService : Service() {
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.Default)
    private val cancelRequested = AtomicBoolean(false)
    @Volatile
    private var activeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            if (activeJob?.isActive == true) {
                cancelRequested.set(true)
                ServiceStatusBus.setCancelling()
                updateNotification("ANNULATION…", 0, indeterminate = true)
                runCatching { NativeEngine.cancel() }
            } else {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        if (activeJob?.isActive == true) {
            val cur = ServiceStatusBus.state.value
            startForegroundWithType(buildNotification(cur.statusText, cur.progressPct, indeterminate = false))
            return START_NOT_STICKY
        }

        cancelRequested.set(false)
        if (NativeEngine.isLibraryLoaded) {
            runCatching { NativeEngine.resetCancel() }
        }
        val topo = CpuTopologyProfiler.detect(minThreads = 4, maxThreads = 9)
        val thermal = ThermalMonitor.snapshot(this)
        val intraThreads = AppPrefs.normalizeThreads(
            intent?.getIntExtra(EXTRA_INTRA_THREADS, topo.recommendedIntraThreads)
                ?: topo.recommendedIntraThreads
        )
        val turbo2x = intent?.getBooleanExtra(EXTRA_TURBO_2X, true) ?: true
        val overlapMode = intent?.getIntExtra(EXTRA_OVERLAP_MODE, 1)?.coerceIn(0, 2) ?: 1
        val overlapMargin = when (overlapMode) {
            0 -> 4096
            2 -> 16384
            else -> 8192
        }
        val overlapLabel = when (overlapMode) {
            0 -> "FAST"
            2 -> "HIGH"
            else -> "BAL"
        }
        val hp80Hz = intent?.getBooleanExtra(EXTRA_HP_80HZ, true) ?: true
        val useNnapi = intent?.getBooleanExtra(EXTRA_USE_NNAPI, false) ?: false
        val softLimit = intent?.getBooleanExtra(EXTRA_SOFT_LIMIT, true) ?: true
        val vocalGate = intent?.getBooleanExtra(EXTRA_VOCAL_GATE, false) ?: false
        val normalizePeak = intent?.getBooleanExtra(EXTRA_NORMALIZE_PEAK, false) ?: false
        val includeTagsInName = intent?.getBooleanExtra(EXTRA_INCLUDE_TAGS, true) ?: true
        val modelPathExtra = intent?.getStringExtra(EXTRA_MODEL_PATH).orEmpty()
        val inputUriStr = intent?.getStringExtra(EXTRA_INPUT_URI).orEmpty()
        val audioName = intent?.getStringExtra(EXTRA_AUDIO_NAME)
        val inputUrisExtra = intent?.getStringArrayListExtra(EXTRA_INPUT_URIS)
        val audioNamesExtra = intent?.getStringArrayListExtra(EXTRA_AUDIO_NAMES)
        val inputQueue: List<Pair<String, String?>> = when {
            !inputUrisExtra.isNullOrEmpty() -> inputUrisExtra.mapIndexed { idx, u ->
                u to audioNamesExtra?.getOrNull(idx)
            }
            inputUriStr.isNotBlank() -> listOf(inputUriStr to audioName)
            else -> emptyList()
        }
        val batchTotal = inputQueue.size.coerceAtLeast(1)
        val initialDurationSec = intent?.getIntExtra(EXTRA_AUDIO_DURATION_SEC, -1)?.takeIf { it > 0 }
        val outputTreeUriStr = intent?.getStringExtra(EXTRA_OUTPUT_TREE_URI).orEmpty()
        val outputTreeLabel = intent?.getStringExtra(EXTRA_OUTPUT_TREE_LABEL).orEmpty()

        val accelLabel = buildString {
            append("${intraThreads}T")
            if (useNnapi) append(" NNAPI")
            else if (turbo2x) append(" 2×")
        }
        val startMsg = "DÉMARRAGE ($accelLabel / $overlapLabel / ${thermal.label})…"
        startForegroundWithType(buildNotification(startMsg, 0, indeterminate = true))
        ServiceStatusBus.setStarting(
            startMsg,
            audioName = inputQueue.firstOrNull()?.second ?: audioName,
            thermalLabel = thermal.label,
            tempC = thermal.tempC,
            batchIndex = 0,
            batchTotal = batchTotal,
            sourceDurationSec = initialDurationSec
        )

        val wakeLock = runCatching {
            val pm = getSystemService(PowerManager::class.java)
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoxSplitP8P:Separation")?.apply {
                setReferenceCounted(false)
                acquire(30L * 60L * 1000L)
            }
        }.getOrNull()

        val jobStartMs = SystemClock.elapsedRealtime()
        fun totalElapsedSec(): Int =
            ((SystemClock.elapsedRealtime() - jobStartMs) / 1000L).toInt().coerceAtLeast(0)

        activeJob = serviceScope.launch {
            val workDir = File(cacheDir, "voxsplit_tmp").apply { mkdirs() }
            cleanupOrphanTemps(workDir)
            val tempFiles = mutableListOf<File>()

            try {
                // Enough space for both vocals + instrumental WAVs
                val estimatedBytes = 280L * 1024 * 1024
                if (!DiskSpaceGuard.hasEnoughBytes(workDir, estimatedBytes)) {
                    ServiceStatusBus.setError("ESPACE DISQUE INSUFFISANT")
                    return@launch
                }

                if (inputQueue.isEmpty()) {
                    ServiceStatusBus.setError("AUCUN FICHIER AUDIO SÉLECTIONNÉ")
                    return@launch
                }

                val resolvedModelPath = if (modelPathExtra.isNotBlank() && File(modelPathExtra).exists()) {
                    modelPathExtra
                } else {
                    ModelAssetManager.ensureBundledModel(this@AcapellaForegroundService)?.path.orEmpty()
                }

                if (resolvedModelPath.isBlank() || !File(resolvedModelPath).exists()) {
                    ServiceStatusBus.setError("MODÈLE .ORT/.ONNX NON CONFIGURÉ")
                    return@launch
                }

                if (!NativeEngine.isLibraryLoaded) {
                    ServiceStatusBus.setError("LIBRAIRIE NATIVE ABSENTE")
                    return@launch
                }

                var lastSavedVocalsUri: Uri? = null
                var lastSavedInstUri: Uri? = null
                var lastVocalsName = ""
                var lastInstName: String? = null
                var lastSavedLabel = outputTreeLabel.ifBlank { "Music/VoxSplit" }
                var lastBpm = 0f
                var lastKey = "N/A"
                var completedCount = 0

                for ((batchIdx, item) in inputQueue.withIndex()) {
                    if (cancelRequested.get()) {
                        ServiceStatusBus.setCancelled()
                        return@launch
                    }
                    val itemUriStr = item.first
                    val itemName = item.second
                    val batchPrefix = if (batchTotal > 1) "[${batchIdx + 1}/$batchTotal] " else ""
                    fun mapBatchPct(itemPct: Int): Int =
                        (((batchIdx * 100) + itemPct.coerceIn(0, 100)) / batchTotal).coerceIn(0, 100)

                    ServiceStatusBus.setProgress(
                        pct = mapBatchPct(2),
                        status = "${batchPrefix}DÉCODAGE AUDIO…",
                        batchIndex = batchIdx,
                        batchTotal = batchTotal,
                        elapsedSec = totalElapsedSec()
                    )
                    updateNotification("${batchPrefix}DÉCODAGE AUDIO…", mapBatchPct(2), indeterminate = false)

                    val decoded = AudioDecoder.decodeToStereo44k(
                        context = this@AcapellaForegroundService,
                        uri = Uri.parse(itemUriStr),
                        isCancelled = { cancelRequested.get() },
                        onProgress = { decodePct ->
                            val mapped = mapBatchPct(2 + (decodePct * 8) / 100)
                            ServiceStatusBus.setProgress(
                                pct = mapped,
                                status = "${batchPrefix}DÉCODAGE $decodePct%",
                                batchIndex = batchIdx,
                                batchTotal = batchTotal,
                                elapsedSec = totalElapsedSec()
                            )
                        }
                    )
                    if (cancelRequested.get()) {
                        ServiceStatusBus.setCancelled()
                        return@launch
                    }
                    if (decoded == null) {
                        ServiceStatusBus.setError("${batchPrefix}DÉCODAGE AUDIO ÉCHOUÉ")
                        return@launch
                    }

                    // Analyze BPM & Key on central 60 s of the full decoded mix
                    val totalDecoded = min(decoded.left.size, decoded.right.size)
                    val windowLen = min(totalDecoded, decoded.sampleRate * 60)
                    val startOffset = ((totalDecoded - windowLen) / 2).coerceAtLeast(0)
                    val monoMix = FloatArray(windowLen) { i ->
                        0.5f * (decoded.left[startOffset + i] + decoded.right[startOffset + i])
                    }
                    val detectedBpm = runCatching {
                        NativeEngine.analyzeBpm(monoMix, decoded.sampleRate)
                    }.getOrDefault(0f)
                    val detectedKey = runCatching {
                        NativeEngine.analyzeKey(monoMix, decoded.sampleRate)
                    }.getOrDefault("N/A")
                    val decodedDurationSec = decoded.durationSec.takeIf { it > 0 }
                        ?: if (batchIdx == 0) initialDurationSec else null
                    ServiceStatusBus.setAnalysis(
                        detectedBpm,
                        detectedKey,
                        decoded.sourceFormatLabel,
                        decodedDurationSec
                    )
                    lastBpm = detectedBpm
                    lastKey = detectedKey

                    val separated = MdxVocalSeparator.separate(
                        context = this@AcapellaForegroundService,
                        modelPath = resolvedModelPath,
                        audio = decoded,
                        intraThreads = intraThreads,
                        overlapMargin = overlapMargin,
                        turbo2x = turbo2x,
                        useNnapi = useNnapi,
                        params = MdxParams.forModelPath(resolvedModelPath),
                        isCancelled = { cancelRequested.get() },
                        onProgress = { pct, status, liveThermal, liveTempC, speedRt, _, remSec ->
                            val overallPct = mapBatchPct(pct)
                            val overallRem = if (batchTotal > 1) {
                                val doneFraction = ((batchIdx * 100) + pct).coerceAtLeast(1)
                                val elapsed = totalElapsedSec()
                                ((elapsed.toDouble() * ((batchTotal * 100) - doneFraction)) / doneFraction.toDouble())
                                    .toInt().coerceAtLeast(remSec)
                            } else {
                                remSec
                            }
                            ServiceStatusBus.setProgress(
                                pct = overallPct,
                                status = "$batchPrefix$status",
                                thermalLabel = liveThermal,
                                tempC = liveTempC,
                                speedRt = speedRt,
                                batchIndex = batchIdx,
                                batchTotal = batchTotal,
                                elapsedSec = totalElapsedSec(),
                                remainingSec = overallRem
                            )
                            updateNotification("$batchPrefix$status", overallPct, indeterminate = false)
                        }
                    )
                    if (cancelRequested.get()) {
                        ServiceStatusBus.setCancelled()
                        return@launch
                    }
                    if (separated == null) {
                        ServiceStatusBus.setError("${batchPrefix}INFÉRENCE MDX-NET ÉCHOUÉE")
                        return@launch
                    }

                    // Export both Vocals and Instrumental at the EXACT original format
                    val targetSampleRate = decoded.sourceSampleRate.coerceIn(8000, 192000)
                    val primaryBits = if (decoded.sourceBitDepth >= 24) 24 else 16
                    val khzTag = if (targetSampleRate % 1000 == 0) {
                        "${targetSampleRate / 1000}k"
                    } else {
                        String.format(Locale.US, "%.1fk", targetSampleRate / 1000.0)
                    }

                    val safeBase = sanitizeBaseName(itemName)
                    val bpmTag = if (includeTagsInName && detectedBpm > 0f) "_${detectedBpm.roundToInt()}bpm" else ""
                    val keyTag = if (includeTagsInName && detectedKey.isNotBlank() && detectedKey != "N/A") {
                        val camelot = CamelotWheel.codeFor(detectedKey)?.let { "_$it" }.orEmpty()
                        "_" + detectedKey.replace("#", "s") + camelot
                    } else {
                        ""
                    }

                    val vocalsName = "${safeBase}${bpmTag}${keyTag}_vocals_${primaryBits}b${khzTag}.wav"
                    val instName = "${safeBase}${bpmTag}${keyTag}_instrumental_${primaryBits}b${khzTag}.wav"

                    val tmpVocals = File(workDir, "$vocalsName.tmp")
                    val stagedVocals = File(workDir, vocalsName)
                    val tmpInst = File(workDir, "$instName.tmp")
                    val stagedInst = File(workDir, instName)
                    tempFiles += listOf(tmpVocals, stagedVocals, tmpInst, stagedInst)

                    ServiceStatusBus.setProgress(
                        pct = mapBatchPct(93),
                        status = "${batchPrefix}EXPORT VOIX ${decoded.sourceFormatLabel}…",
                        batchIndex = batchIdx,
                        batchTotal = batchTotal,
                        elapsedSec = totalElapsedSec(),
                        remainingSec = 2
                    )
                    updateNotification("${batchPrefix}EXPORT VOIX ${decoded.sourceFormatLabel}…", mapBatchPct(93), indeterminate = true)

                    val vocalsOk = NativeEngine.postProcessAndExportWav(
                        left = separated.left,
                        right = separated.right,
                        inputSampleRate = separated.sampleRate,
                        targetSampleRate = targetSampleRate,
                        primaryBits = primaryBits,
                        hp80Hz = hp80Hz,
                        softLimit = softLimit,
                        vocalGate = vocalGate,
                        normalizePeak = normalizePeak,
                        outPathPrimary = tmpVocals.absolutePath,
                        outPathSecondary24 = null
                    )
                    if (cancelRequested.get()) {
                        ServiceStatusBus.setCancelled()
                        return@launch
                    }
                    if (!vocalsOk || tmpVocals.length() <= 44L) {
                        ServiceStatusBus.setError("${batchPrefix}ÉCHEC EXPORT VOIX")
                        return@launch
                    }
                    if (stagedVocals.exists()) stagedVocals.delete()
                    if (!tmpVocals.renameTo(stagedVocals)) {
                        tmpVocals.copyTo(stagedVocals, overwrite = true)
                        tmpVocals.delete()
                    }

                    ServiceStatusBus.setProgress(
                        pct = mapBatchPct(96),
                        status = "${batchPrefix}EXPORT INSTRUMENTAL ${decoded.sourceFormatLabel}…",
                        batchIndex = batchIdx,
                        batchTotal = batchTotal,
                        elapsedSec = totalElapsedSec(),
                        remainingSec = 1
                    )
                    updateNotification("${batchPrefix}EXPORT INSTRUMENTAL…", mapBatchPct(96), indeterminate = true)

                    // Preserve low-end/kick on the instrumental stem (hp80Hz = false)
                    val instOk = NativeEngine.postProcessAndExportWav(
                        left = separated.instLeft,
                        right = separated.instRight,
                        inputSampleRate = separated.sampleRate,
                        targetSampleRate = targetSampleRate,
                        primaryBits = primaryBits,
                        hp80Hz = false,
                        softLimit = softLimit,
                        vocalGate = false,
                        normalizePeak = normalizePeak,
                        outPathPrimary = tmpInst.absolutePath,
                        outPathSecondary24 = null
                    )
                    if (cancelRequested.get()) {
                        ServiceStatusBus.setCancelled()
                        return@launch
                    }
                    val hasInst = instOk && tmpInst.length() > 44L
                    if (hasInst) {
                        if (stagedInst.exists()) stagedInst.delete()
                        if (!tmpInst.renameTo(stagedInst)) {
                            tmpInst.copyTo(stagedInst, overwrite = true)
                            tmpInst.delete()
                        }
                    }

                    val savedVocalsUri: Uri?
                    val savedInstUri: Uri?
                    val savedLabel: String
                    if (outputTreeUriStr.isNotBlank()) {
                        val treeUri = Uri.parse(outputTreeUriStr)
                        savedVocalsUri = MediaStoreExporter.publishWavToTree(
                            context = this@AcapellaForegroundService,
                            treeUri = treeUri,
                            sourceWav = stagedVocals
                        )
                        savedInstUri = if (hasInst) {
                            MediaStoreExporter.publishWavToTree(
                                context = this@AcapellaForegroundService,
                                treeUri = treeUri,
                                sourceWav = stagedInst
                            )
                        } else {
                            null
                        }
                        savedLabel = outputTreeLabel.ifBlank { "DOSSIER CHOISI" }
                    } else {
                        savedVocalsUri = MediaStoreExporter.publishWav(this@AcapellaForegroundService, stagedVocals)
                        savedInstUri = if (hasInst) {
                            MediaStoreExporter.publishWav(this@AcapellaForegroundService, stagedInst)
                        } else {
                            null
                        }
                        savedLabel = "Music/VoxSplit"
                    }

                    if (savedVocalsUri == null) {
                        ServiceStatusBus.setError("${batchPrefix}SAUVEGARDE IMPOSSIBLE")
                        return@launch
                    }

                    lastSavedVocalsUri = savedVocalsUri
                    lastSavedInstUri = savedInstUri
                    lastVocalsName = queryCreatedDisplayName(savedVocalsUri) ?: vocalsName
                    lastInstName = savedInstUri?.let { queryCreatedDisplayName(it) ?: instName }
                    lastSavedLabel = savedLabel
                    completedCount++

                    // Free per-item staged WAVs immediately during batch processing
                    listOf(tmpVocals, stagedVocals, tmpInst, stagedInst).forEach {
                        runCatching { if (it.exists()) it.delete() }
                    }
                }

                val summaryName = if (completedCount > 1) {
                    "$completedCount FICHIERS ($lastVocalsName)"
                } else {
                    lastVocalsName
                }
                ServiceStatusBus.setCompleted(
                    outputName = summaryName,
                    outputUri = lastSavedVocalsUri,
                    instName = lastInstName,
                    instUri = lastSavedInstUri,
                    savedLocationLabel = lastSavedLabel,
                    elapsedSec = totalElapsedSec(),
                    bpm = lastBpm,
                    key = lastKey
                )
            } catch (_: OutOfMemoryError) {
                ServiceStatusBus.setError("MÉMOIRE INSUFFISANTE (FICHIER TROP LONG)")
            } catch (_: CancellationException) {
                ServiceStatusBus.setCancelled()
            } catch (_: UnsatisfiedLinkError) {
                ServiceStatusBus.setError("MOTEUR NATIF ABSENT")
            } catch (e: Throwable) {
                ServiceStatusBus.setError(e.message ?: "ERREUR INCONNUE")
            } finally {
                activeJob = null
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                tempFiles.forEach { runCatching { if (it.exists()) it.delete() } }
                cleanupOrphanTemps(workDir)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cancelRequested.set(true)
        serviceJob.cancel()
        super.onDestroy()
    }

    private fun queryCreatedDisplayName(uri: Uri): String? = runCatching {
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

    private fun sanitizeBaseName(rawName: String?): String {
        val noExt = rawName?.substringBeforeLast('.')?.trim().orEmpty()
        val cleaned = noExt.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_')
        return if (cleaned.isNotBlank()) cleaned.take(48) else "voxsplit_${System.currentTimeMillis()}"
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Traitement audio VoxSplit",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Progression de la séparation voix / instrumental hors ligne"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String, progressPct: Int, indeterminate: Boolean): Notification {
        val stopIntent = Intent(this, AcapellaForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            1,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("VoxSplitP8P")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progressPct.coerceIn(0, 100), indeterminate)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "STOP",
                    stopPendingIntent
                ).build()
            )
            .build()
    }

    private fun updateNotification(text: String, progressPct: Int, indeterminate: Boolean) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(text, progressPct, indeterminate))
    }

    private fun cleanupOrphanTemps(dir: File) {
        if (!dir.isDirectory) return
        dir.listFiles { file -> file.isFile && (file.name.endsWith(".tmp") || file.name.endsWith(".wav")) }
            ?.forEach { file -> runCatching { file.delete() } }
    }

    companion object {
        private const val CHANNEL_ID = "voxsplit_processing"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_STOP = "com.dedanche.acapella.ACTION_STOP"
        const val EXTRA_INTRA_THREADS = "intra_threads"
        const val EXTRA_OVERLAP_MODE = "overlap_mode"
        const val EXTRA_TURBO_2X = "turbo_2x"
        const val EXTRA_USE_NNAPI = "use_nnapi"
        const val EXTRA_SOFT_LIMIT = "soft_limit"
        const val EXTRA_VOCAL_GATE = "vocal_gate"
        const val EXTRA_NORMALIZE_PEAK = "normalize_peak"
        const val EXTRA_INCLUDE_TAGS = "include_tags"
        const val EXTRA_HP_80HZ = "hp_80hz"
        const val EXTRA_MODEL_PATH = "model_path"
        const val EXTRA_INPUT_URI = "input_uri"
        const val EXTRA_AUDIO_NAME = "audio_name"
        const val EXTRA_INPUT_URIS = "input_uris"
        const val EXTRA_AUDIO_NAMES = "audio_names"
        const val EXTRA_AUDIO_DURATION_SEC = "audio_duration_sec"
        const val EXTRA_OUTPUT_TREE_URI = "output_tree_uri"
        const val EXTRA_OUTPUT_TREE_LABEL = "output_tree_label"
    }
}
