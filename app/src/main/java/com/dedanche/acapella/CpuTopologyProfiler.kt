package com.dedanche.acapella

import java.io.File

data class CpuTopologyInfo(
    val totalCores: Int,
    val fastCores: Int,
    val maxFreqKhz: Long,
    val recommendedIntraThreads: Int
)

object CpuTopologyProfiler {
    fun detect(minThreads: Int = 4, maxThreads: Int = 9): CpuTopologyInfo {
        val cpuRoot = File("/sys/devices/system/cpu")
        val coreFreqs = mutableListOf<Long>()

        val cpuDirs = cpuRoot.listFiles { file ->
            file.isDirectory && file.name.matches(Regex("cpu\\d+"))
        }?.sortedBy { it.name.removePrefix("cpu").toIntOrNull() ?: Int.MAX_VALUE }
            .orEmpty()

        for (dir in cpuDirs) {
            val freq = readMaxFreqKhz(dir)
            if (freq > 0L) coreFreqs.add(freq)
        }

        val totalCores = coreFreqs.size.coerceAtLeast(Runtime.getRuntime().availableProcessors())
        if (coreFreqs.isEmpty()) {
            val fallback = totalCores.coerceIn(minThreads, maxThreads)
            return CpuTopologyInfo(totalCores, fallback, 0L, fallback)
        }

        val maxFreq = coreFreqs.maxOrNull() ?: 0L
        val minFreq = coreFreqs.minOrNull() ?: 0L
        // Detects prime + performance cores on tri-cluster SoCs (e.g. Tensor G3: 1xX3 + 4xA715 = 5/9C)
        val threshold = if (maxFreq > minFreq) {
            minFreq + ((maxFreq - minFreq) * 0.40).toLong()
        } else {
            (maxFreq * 0.92).toLong()
        }
        val fastCores = coreFreqs.count { it >= threshold }.coerceAtLeast(1)

        val recommended = when {
            totalCores >= 8 && fastCores >= 5 -> 8.coerceIn(minThreads, maxThreads)
            fastCores >= 6 -> maxThreads.coerceAtMost(6)
            fastCores >= 4 -> fastCores.coerceIn(minThreads, maxThreads)
            fastCores == 3 -> 4.coerceIn(minThreads, maxThreads)
            else -> fastCores.coerceIn(minThreads, maxThreads)
        }

        return CpuTopologyInfo(
            totalCores = totalCores,
            fastCores = fastCores,
            maxFreqKhz = maxFreq,
            recommendedIntraThreads = recommended
        )
    }

    private fun readMaxFreqKhz(cpuDir: File): Long {
        val candidates = listOf(
            File(cpuDir, "cpufreq/cpuinfo_max_freq"),
            File(cpuDir, "cpufreq/scaling_max_freq")
        )
        for (file in candidates) {
            val text = runCatching {
                if (file.exists() && file.canRead()) file.readText().trim() else null
            }.getOrNull() ?: continue
            val value = text.toLongOrNull()
            if (value != null && value > 0L) return value
        }
        return 0L
    }
}
