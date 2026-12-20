package com.dedanche.acapella

import android.os.StatFs
import java.io.File

object DiskSpaceGuard {
    fun hasEnoughBytes(
        dir: File,
        requiredBytes: Long,
        marginBytes: Long = 128L * 1024 * 1024
    ): Boolean {
        var target: File? = dir
        while (target != null && !target.exists()) {
            target = target.parentFile
        }
        val existing = target ?: return true
        val stat = runCatching { StatFs(existing.absolutePath) }.getOrNull() ?: return true
        val available = stat.availableBlocksLong * stat.blockSizeLong
        return available >= (requiredBytes + marginBytes)
    }
}
