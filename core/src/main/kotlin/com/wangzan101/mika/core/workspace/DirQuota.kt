// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.workspace

import java.io.File

/**
 * Byte quota for a set of per-run directories (one per run): measure each directory's size and, when over, delete starting from the oldest until the needed space is freed.
 * Detailed traces (TraceDisk) and run records (RunStore) share this.
 */
object DirQuota {
    fun sizeOf(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Deletes in the order of [oldestFirst] until [need] bytes are freed; [sizes] holds each directory's size. Returns the number of bytes actually freed. */
    fun evict(oldestFirst: List<File>, sizes: Map<File, Long>, need: Long): Long {
        var freed = 0L
        for (dir in oldestFirst) {
            if (freed >= need) break
            if (dir.deleteRecursively()) freed += sizes[dir] ?: 0L
        }
        return freed
    }
}
