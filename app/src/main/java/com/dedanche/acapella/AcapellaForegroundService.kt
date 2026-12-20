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
import android.os.Environment
import android.os.IBinder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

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
            return START_NOT_STICKY
        }

        cancelRequested.set(false)
        val topo = CpuTopologyProfiler.detect(minThreads = 2, maxThreads = 6)
        val thermal = ThermalMonitor.snapshot(this)
        val intraThreads = intent?.getIntExtra(EXTRA_INTRA_THREADS, topo.recommendedIntraThreads)
            ?.coerceIn(2, 6) ?: topo.recommendedIntraThreads
        val chunkSec = intent?.getIntExtra(EXTRA_CHUNK_SEC, 8)?.coerceIn(6, 10) ?: 8
        val export24b = intent?.getBooleanExtra(EXTRA_EXPORT_24B, false) ?: false
        val hp80Hz = intent?.getBooleanExtra(EXTRA_HP_80HZ, true) ?: true
        val modelPathExtra = intent?.getStringExtra(EXTRA_MODEL_PATH).orEmpty()
        val inputUriStr = intent?.getStringExtra(EXTRA_INPUT_URI).orEmpty()
        val audioName = intent?.getStringExtra(EXTRA_AUDIO_NAME)

        val startMsg = "DÉMARRAGE (${intraThreads}T / ${chunkSec}S / ${thermal.label})…"
        startForegroundWithType(buildNotification(startMsg, 0, indeterminate = true))
        ServiceStatusBus.setStarting(startMsg, audioName = audioName, thermalLabel = thermal.label)

        activeJob = serviceScope.launch {
            val outputDir = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "VoxSplit").apply { mkdirs() }
            cleanupOrphanTemps(outputDir)
            val pendingTemps = mutableListOf<File>()
            var promotedOut16: File? = null
            var publishedUri16: Uri? = null

            try {
                val safeBaseName = "voxsplit_${System.currentTimeMillis()}"
                val estimatedBytes = if (export24b) 250L * 1024 * 1024 else 140L * 1024 * 1024
                if (!DiskSpaceGuard.hasEnoughBytes(outputDir, estimatedBytes)) {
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
                    ServiceStatusBus.setCancelled(promotedOut16, publishedUri16)
                    return@launch
                }
                if (decoded == null) {
                    ServiceStatusBus.setError("DÉCODAGE AUDIO ÉCHOUÉ")
                    return@launch
                }

                // Analyze BPM & Key on the central 30 s of the full decoded mix (much more accurate than vocals alone)
                val totalDecoded = kotlin.math.min(decoded.left.size, decoded.right.size)
                val windowLen = kotlin.math.min(totalDecoded, decoded.sampleRate * 30)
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
                    isCancelled = { cancelRequested.get() },
                    onProgress = { pct, status, liveThermal ->
                        ServiceStatusBus.setProgress(pct, status, liveThermal)
                        updateNotification(status, pct, indeterminate = false)
                    }
                )
                if (cancelRequested.get()) {
                    ServiceStatusBus.setCancelled(promotedOut16, publishedUri16)
                    return@launch
                }
                if (separated == null) {
                    ServiceStatusBus.setError("INFÉRENCE MDX-NET ÉCHOUÉE")
                    return@launch
                }

                val targetSampleRate = decoded.sourceSampleRate.coerceIn(8000, 192000)
                val primaryBits = if (decoded.sourceBitDepth >= 24) 24 else 16
                val exportExtra24 = export24b && primaryBits == 16
                val khzTag = if (targetSampleRate % 1000 == 0) {
                    "${targetSampleRate / 1000}k"
                } else {
                    String.format(java.util.Locale.US, "%.1fk", targetSampleRate / 1000.0)
                }

                val bpmTag = if (detectedBpm > 0f) "_${kotlin.math.round(detectedBpm).toInt()}bpm" else ""
                val keyTag = if (detectedKey.isNotBlank() && detectedKey != "N/A") {
                    "_" + detectedKey.replace("#", "s")
                } else {
                    ""
                }
                val filePrefix = "${safeBaseName}${bpmTag}${keyTag}"
                val tmpPrimary = File(outputDir, "${filePrefix}_vocals_${primaryBits}b${khzTag}.wav.tmp")
                val outPrimary = File(outputDir, "${filePrefix}_vocals_${primaryBits}b${khzTag}.wav")
                pendingTemps += tmpPrimary

                val tmp24 = if (exportExtra24) File(outputDir, "${filePrefix}_vocals_24b${khzTag}.wav.tmp") else null
                val target24 = if (exportExtra24) File(outputDir, "${filePrefix}_vocals_24b${khzTag}.wav") else null
                if (tmp24 != null) pendingTemps += tmp24

                ServiceStatusBus.setProgress(95, "EXPORT ${decoded.sourceFormatLabel}…")
                updateNotification("EXPORT ${decoded.sourceFormatLabel}…", 95, indeterminate = true)

                val exported = NativeEngine.postProcessAndExportWav(
                    left = separated.left,
                    right = separated.right,
                    inputSampleRate = separated.sampleRate,
                    targetSampleRate = targetSampleRate,
                    primaryBits = primaryBits,
                    hp80Hz = hp80Hz,
                    outPathPrimary = tmpPrimary.absolutePath,
                    outPathSecondary24 = tmp24?.absolutePath
                )
                if (!exported) {
                    ServiceStatusBus.setError("ÉCHEC EXPORT WAV")
                    return@launch
                }

                if (promoteAtomic(tmpPrimary, outPrimary)) {
                    pendingTemps.remove(tmpPrimary)
                    promotedOut16 = outPrimary
                    publishedUri16 = MediaStoreExporter.publishWav(this@AcapellaForegroundService, outPrimary)
                }

                var out24: File? = null
                var uri24: Uri? = null
                if (tmp24 != null && target24 != null && promoteAtomic(tmp24, target24)) {
                    pendingTemps.remove(tmp24)
                    out24 = target24
                    uri24 = MediaStoreExporter.publishWav(this@AcapellaForegroundService, target24)
                }

                if (promotedOut16 != null) {
                    ServiceStatusBus.setCompleted(
                        outputFile = promotedOut16,
                        uri16 = publishedUri16,
                        master24File = out24,
                        uri24 = uri24,
                        bpm = detectedBpm,
                        key = detectedKey
                    )
                } else {
                    ServiceStatusBus.setError("EXPORT 16-BIT VIDE")
                }
            } catch (_: CancellationException) {
                ServiceStatusBus.setCancelled(promotedOut16, publishedUri16)
            } catch (_: UnsatisfiedLinkError) {
                ServiceStatusBus.setError("MOTEUR NATIF ABSENT")
            } catch (e: Throwable) {
                ServiceStatusBus.setError(e.message ?: "ERREUR INCONNUE")
            } finally {
                activeJob = null
                pendingTemps.forEach { runCatching { if (it.exists()) it.delete() } }
                cleanupOrphanTemps(outputDir)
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
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("VoxSplitP8P")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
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

    private fun promoteAtomic(tmp: File, dest: File): Boolean {
        if (!tmp.exists() || tmp.length() <= 44L) {
            tmp.delete()
            return false
        }
        if (dest.exists()) dest.delete()
        return tmp.renameTo(dest) || runCatching {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
            true
        }.getOrDefault(false)
    }

    private fun cleanupOrphanTemps(dir: File) {
        if (!dir.isDirectory) return
        dir.listFiles { file -> file.isFile && file.name.endsWith(".wav.tmp") }
            ?.forEach { file -> runCatching { file.delete() } }
    }

    companion object {
        private const val CHANNEL_ID = "voxsplit_processing"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_STOP = "com.dedanche.acapella.ACTION_STOP"
        const val EXTRA_INTRA_THREADS = "intra_threads"
        const val EXTRA_CHUNK_SEC = "chunk_sec"
        const val EXTRA_EXPORT_24B = "export_24b"
        const val EXTRA_HP_80HZ = "hp_80hz"
        const val EXTRA_MODEL_PATH = "model_path"
        const val EXTRA_INPUT_URI = "input_uri"
        const val EXTRA_AUDIO_NAME = "audio_name"
    }
}
