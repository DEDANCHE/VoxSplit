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
        val topo = CpuTopologyProfiler.detect(minThreads = 2, maxThreads = 6)
        val thermal = ThermalMonitor.snapshot(this)
        val intraThreads = intent?.getIntExtra(EXTRA_INTRA_THREADS, topo.recommendedIntraThreads)
            ?.coerceIn(2, 6) ?: topo.recommendedIntraThreads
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
        val modelPathExtra = intent?.getStringExtra(EXTRA_MODEL_PATH).orEmpty()
        val inputUriStr = intent?.getStringExtra(EXTRA_INPUT_URI).orEmpty()
        val audioName = intent?.getStringExtra(EXTRA_AUDIO_NAME)
        val outputTreeUriStr = intent?.getStringExtra(EXTRA_OUTPUT_TREE_URI).orEmpty()
        val outputTreeLabel = intent?.getStringExtra(EXTRA_OUTPUT_TREE_LABEL).orEmpty()

        val startMsg = "DÉMARRAGE (${intraThreads}T / $overlapLabel / ${thermal.label})…"
        startForegroundWithType(buildNotification(startMsg, 0, indeterminate = true))
        ServiceStatusBus.setStarting(startMsg, audioName = audioName, thermalLabel = thermal.label)

        val wakeLock = runCatching {
            val pm = getSystemService(PowerManager::class.java)
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoxSplitP8P:Separation")?.apply {
                setReferenceCounted(false)
                acquire(30L * 60L * 1000L)
            }
        }.getOrNull()

        activeJob = serviceScope.launch {
            val workDir = File(cacheDir, "voxsplit_tmp").apply { mkdirs() }
            cleanupOrphanTemps(workDir)
            var tempWav: File? = null

            try {
                val estimatedBytes = 160L * 1024 * 1024
                if (!DiskSpaceGuard.hasEnoughBytes(workDir, estimatedBytes)) {
                    ServiceStatusBus.setError("ESPACE DISQUE INSUFFISANT")
                    return@launch
                }

                if (inputUriStr.isBlank()) {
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

                ServiceStatusBus.setProgress(2, "DÉCODAGE AUDIO…")
                updateNotification("DÉCODAGE AUDIO…", 2, indeterminate = false)

                val decoded = AudioDecoder.decodeToStereo44k(
                    context = this@AcapellaForegroundService,
                    uri = Uri.parse(inputUriStr),
                    isCancelled = { cancelRequested.get() },
                    onProgress = { decodePct ->
                        val mapped = 2 + (decodePct * 8) / 100
                        ServiceStatusBus.setProgress(mapped, "DÉCODAGE $decodePct%")
                    }
                )
                if (cancelRequested.get()) {
                    ServiceStatusBus.setCancelled()
                    return@launch
                }
                if (decoded == null) {
                    ServiceStatusBus.setError("DÉCODAGE AUDIO ÉCHOUÉ")
                    return@launch
                }

                // Analyze BPM & Key on central 30 s of the full decoded mix
                val totalDecoded = min(decoded.left.size, decoded.right.size)
                val windowLen = min(totalDecoded, decoded.sampleRate * 30)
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
                ServiceStatusBus.setAnalysis(detectedBpm, detectedKey, decoded.sourceFormatLabel)

                val separated = MdxVocalSeparator.separate(
                    context = this@AcapellaForegroundService,
                    modelPath = resolvedModelPath,
                    audio = decoded,
                    intraThreads = intraThreads,
                    overlapMargin = overlapMargin,
                    params = MdxParams.forModelPath(resolvedModelPath),
                    isCancelled = { cancelRequested.get() },
                    onProgress = { pct, status, liveThermal ->
                        ServiceStatusBus.setProgress(pct, status, liveThermal)
                        updateNotification(status, pct, indeterminate = false)
                    }
                )
                if (cancelRequested.get()) {
                    ServiceStatusBus.setCancelled()
                    return@launch
                }
                if (separated == null) {
                    ServiceStatusBus.setError("INFÉRENCE MDX-NET ÉCHOUÉE")
                    return@launch
                }

                // Always export at the EXACT original format (sample rate & bit depth), no conversion
                val targetSampleRate = decoded.sourceSampleRate.coerceIn(8000, 192000)
                val primaryBits = if (decoded.sourceBitDepth >= 24) 24 else 16
                val khzTag = if (targetSampleRate % 1000 == 0) {
                    "${targetSampleRate / 1000}k"
                } else {
                    String.format(Locale.US, "%.1fk", targetSampleRate / 1000.0)
                }

                val safeBase = sanitizeBaseName(audioName)
                val bpmTag = if (detectedBpm > 0f) "_${detectedBpm.roundToInt()}bpm" else ""
                val keyTag = if (detectedKey.isNotBlank() && detectedKey != "N/A") {
                    "_" + detectedKey.replace("#", "s")
                } else {
                    ""
                }
                val finalName = "${safeBase}${bpmTag}${keyTag}_vocals_${primaryBits}b${khzTag}.wav"
                val tmpFile = File(workDir, "$finalName.tmp")
                val stagedFile = File(workDir, finalName)
                tempWav = tmpFile

                ServiceStatusBus.setProgress(95, "EXPORT ${decoded.sourceFormatLabel}…")
                updateNotification("EXPORT ${decoded.sourceFormatLabel}…", 95, indeterminate = true)

                val exported = NativeEngine.postProcessAndExportWav(
                    left = separated.left,
                    right = separated.right,
                    inputSampleRate = separated.sampleRate,
                    targetSampleRate = targetSampleRate,
                    primaryBits = primaryBits,
                    hp80Hz = hp80Hz,
                    outPathPrimary = tmpFile.absolutePath,
                    outPathSecondary24 = null
                )
                if (!exported || tmpFile.length() <= 44L) {
                    ServiceStatusBus.setError("ÉCHEC EXPORT WAV")
                    return@launch
                }

                if (stagedFile.exists()) stagedFile.delete()
                if (!tmpFile.renameTo(stagedFile)) {
                    tmpFile.copyTo(stagedFile, overwrite = true)
                    tmpFile.delete()
                }
                tempWav = stagedFile

                val savedUri: Uri?
                val savedLabel: String
                if (outputTreeUriStr.isNotBlank()) {
                    savedUri = MediaStoreExporter.publishWavToTree(
                        context = this@AcapellaForegroundService,
                        treeUri = Uri.parse(outputTreeUriStr),
                        sourceWav = stagedFile
                    )
                    savedLabel = outputTreeLabel.ifBlank { "DOSSIER CHOISI" }
                } else {
                    savedUri = MediaStoreExporter.publishWav(this@AcapellaForegroundService, stagedFile)
                    savedLabel = "Music/VoxSplit"
                }

                if (savedUri == null) {
                    ServiceStatusBus.setError("SAUVEGARDE IMPOSSIBLE")
                    return@launch
                }

                val actualName = queryCreatedDisplayName(savedUri) ?: finalName
                ServiceStatusBus.setCompleted(
                    outputName = actualName,
                    outputUri = savedUri,
                    savedLocationLabel = savedLabel,
                    bpm = detectedBpm,
                    key = detectedKey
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
                runCatching { tempWav?.delete() }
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
            description = "Progression de la séparation vocale hors ligne"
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
        const val EXTRA_HP_80HZ = "hp_80hz"
        const val EXTRA_MODEL_PATH = "model_path"
        const val EXTRA_INPUT_URI = "input_uri"
        const val EXTRA_AUDIO_NAME = "audio_name"
        const val EXTRA_OUTPUT_TREE_URI = "output_tree_uri"
        const val EXTRA_OUTPUT_TREE_LABEL = "output_tree_label"
    }
}
