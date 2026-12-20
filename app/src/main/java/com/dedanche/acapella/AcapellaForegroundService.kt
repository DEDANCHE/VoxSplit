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

class AcapellaForegroundService : Service() {
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.Default)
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

        val topo = CpuTopologyProfiler.detect(minThreads = 2, maxThreads = 6)
        val thermal = ThermalMonitor.snapshot(this)
        val intraThreads = intent?.getIntExtra(EXTRA_INTRA_THREADS, topo.recommendedIntraThreads)
            ?.coerceIn(2, 6) ?: topo.recommendedIntraThreads
        val chunkSec = intent?.getIntExtra(EXTRA_CHUNK_SEC, 8)?.coerceIn(6, 10) ?: 8
        val export24b = intent?.getBooleanExtra(EXTRA_EXPORT_24B, false) ?: false
        val hp80Hz = intent?.getBooleanExtra(EXTRA_HP_80HZ, true) ?: true
        val modelPath = intent?.getStringExtra(EXTRA_MODEL_PATH).orEmpty()
        val inputUriStr = intent?.getStringExtra(EXTRA_INPUT_URI).orEmpty()

        val startMsg = "DÉMARRAGE (${intraThreads}T / ${chunkSec}S / ${thermal.label})…"
        startForegroundWithType(buildNotification(startMsg, 0, indeterminate = true))
        ServiceStatusBus.setStarting(startMsg)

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

                if (modelPath.isBlank() || !File(modelPath).exists()) {
                    ServiceStatusBus.setError("MODÈLE .ORT NON CONFIGURÉ")
                    return@launch
                }

                if (!NativeEngine.isLibraryLoaded) {
                    ServiceStatusBus.setError("LIBRAIRIE NATIVE ABSENTE")
                    return@launch
                }

                val tmp16 = File(outputDir, "${safeBaseName}_vocals_16b48k.wav.tmp")
                val out16 = File(outputDir, "${safeBaseName}_vocals_16b48k.wav")
                pendingTemps += tmp16

                val tmp24 = if (export24b) File(outputDir, "${safeBaseName}_vocals_24b48k.wav.tmp") else null
                val target24 = if (export24b) File(outputDir, "${safeBaseName}_vocals_24b48k.wav") else null
                if (tmp24 != null) pendingTemps += tmp24

                val code = NativeEngine.extractVocalsPlanar(
                    modelPath = modelPath,
                    outputPath16 = tmp16.absolutePath,
                    outputPath24 = tmp24?.absolutePath,
                    chunkSec = chunkSec,
                    intraThreads = intraThreads,
                    hp80Hz = hp80Hz,
                    moderatePauseMs = thermal.moderatePauseMs,
                    severePauseMs = thermal.severePauseMs,
                    listener = object : ProgressListener {
                        override fun onProgress(pct: Int, status: String) {
                            ServiceStatusBus.setProgress(pct, status)
                            updateNotification(status, pct, indeterminate = false)
                        }
                    }
                )

                if (code == 1) {
                    ServiceStatusBus.setCancelled(promotedOut16, publishedUri16)
                    return@launch
                }
                if (code != 0) {
                    ServiceStatusBus.setError("ÉCHEC MOTEUR NATIF ($code)")
                    return@launch
                }

                ServiceStatusBus.setProgress(100, "EXPORT…")
                updateNotification("EXPORT…", 100, indeterminate = true)

                if (promoteAtomic(tmp16, out16)) {
                    pendingTemps.remove(tmp16)
                    promotedOut16 = out16
                    publishedUri16 = MediaStoreExporter.publishWav(this@AcapellaForegroundService, out16)
                }

                var out24: File? = null
                var uri24: Uri? = null
                if (tmp24 != null && target24 != null && promoteAtomic(tmp24, target24)) {
                    pendingTemps.remove(tmp24)
                    out24 = target24
                    uri24 = MediaStoreExporter.publishWav(this@AcapellaForegroundService, target24)
                }

                if (promotedOut16 != null) {
                    ServiceStatusBus.setCompleted(promotedOut16, publishedUri16, out24, uri24)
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
    }
}
