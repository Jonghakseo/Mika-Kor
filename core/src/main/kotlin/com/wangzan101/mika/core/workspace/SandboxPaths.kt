// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.workspace

import java.io.File
import java.nio.file.Files

/** The model only sees paths inside the sandbox; this normalizes them and decides whether they go out of bounds. */
object SandboxPaths {
    const val WORKSPACE = "/workspace"
    const val SKILLS = "/opt/mika/skills"
    /** MCP package cache shared by all workspaces and writable by the sandbox (written by commands only through a bind mount, not shared over the bridge by normalize/isWritable). */
    const val MCP_CACHE = "/opt/mika/mcp-cache"
    /** User home directory: on the host it lives outside the root filesystem and is kept when the runtime environment is replaced (see SandboxDirs.home in app). */
    const val HOME = "/root"

    /** A single file name: no path separators, control characters, format characters (direction overrides, zero-width and the like, which can make the displayed name differ from the real one) or line/paragraph separators. */
    fun plainName(n: String): Boolean =
        n.isNotEmpty() && '/' !in n && '\\' !in n && n != "." && n != ".." &&
            n.codePoints().noneMatch(::hiddenChar)

    /** Control characters, format characters (Cf) and U+2028/U+2029. */
    fun hiddenChar(cp: Int): Boolean =
        Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT.toInt() || cp == 0x2028 || cp == 0x2029

    /** Relative paths are based on [cwd]; returns null when the normalized path is not under [WORKSPACE] or [SKILLS]. */
    fun normalize(path: String, cwd: String = WORKSPACE): String? {
        if (path.isEmpty() || '\u0000' in path) return null
        val parts = ArrayDeque<String>()
        for (seg in (if (path.startsWith("/")) path else "$cwd/$path").split('/')) when (seg) {
            "", "." -> Unit
            ".." -> parts.removeLastOrNull() ?: return null
            else -> parts.addLast(seg)
        }
        val n = "/" + parts.joinToString("/")
        return n.takeIf { under(it, WORKSPACE) || under(it, SKILLS) }
    }

    /** Only the workspace is writable; the skills directory is read-only. */
    fun isWritable(normalized: String): Boolean = under(normalized, WORKSPACE)

    /**
     * [sandboxRel] under [root]; symbolic links are checked segment by segment: any pointing outside [root] or whose target doesn't exist (no telling where a write would land) gives null,
     * and the final canonicalFile must also still be under [root].
     */
    fun resolveHost(root: File, sandboxRel: String): File? {
        val base = root.canonicalFile
        var cur = base
        for (seg in sandboxRel.split('/')) {
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") return null
            cur = File(cur, seg)
            val p = cur.toPath()
            if (Files.isSymbolicLink(p)) {
                if (!Files.exists(p)) return null
                cur = cur.canonicalFile
                if (!inside(cur, base)) return null
            }
        }
        return cur.canonicalFile.takeIf { inside(it, base) }
    }

    private fun under(p: String, root: String) = p == root || p.startsWith("$root/")
    private fun inside(f: File, base: File) = f == base || f.path.startsWith(base.path + File.separator)
}
