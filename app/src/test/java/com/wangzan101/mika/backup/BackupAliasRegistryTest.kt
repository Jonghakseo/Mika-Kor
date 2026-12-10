// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.backup

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Encrypted files are registered in two hand-written tables ([BackupEngine.ENCRYPTED_FILES] etc., [BackupPrefs.encryptedKeys]).
 * If a new encrypted store is added but not registered, it goes into the export as ciphertext and the new Keystore on another phone cannot decrypt it.
 *
 * This scans all calls of `KeystoreKeyCipher(...)` in the app's main code and resolves the alias (a literal, a `const val` in this file or referenced via `ClassName.CONSTANT`,
 * or the default alias when no argument is passed), and checks that each one is registered, or has the reason it is not backed up written in [NOT_BACKED_UP].
 * A call that cannot be resolved also fails: the alias must be visible to this test.
 */
class BackupAliasRegistryTest {

    /** Aliases intentionally not backed up -> reason. */
    private val NOT_BACKED_UP = mapOf(
        "mika-call-recordings" to "call-recordings/ 是排除目录（体积大，只服务本机）",
    )

    private val srcRoot = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
    private val sources: List<File> = srcRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private val callRegex = Regex("""(?<!fun )\bKeystoreKeyCipher\(\s*([^()]*?)\s*\)""")
    private val defaultRegex = Regex("""fun\s+KeystoreKeyCipher\(\s*alias:\s*String\s*=\s*"([^"]+)"""")

    private fun constIn(file: File, name: String): String? =
        Regex("""const\s+val\s+$name\s*=\s*"([^"]+)"""").find(file.readText())?.groupValues?.get(1)

    private fun resolve(file: File, arg: String): String? {
        Regex("^\"([^\"]+)\"$").find(arg)?.let { return it.groupValues[1] }
        if (arg.isEmpty()) {
            return sources.firstNotNullOfOrNull { defaultRegex.find(it.readText())?.groupValues?.get(1) }
        }
        val parts = arg.split('.')
        val name = parts.last()
        if (!Regex("^[A-Z_][A-Z0-9_]*$").matches(name)) return null
        return if (parts.size == 1) {
            constIn(file, name)
        } else {
            val owner = parts[parts.size - 2]
            sources.filter { it.nameWithoutExtension == owner }.firstNotNullOfOrNull { constIn(it, name) }
        }
    }

    @Test fun everyKeystoreAliasIsRegisteredForBackupOrExplicitlyLeftOut() {
        val registered = BackupEngine.FILE_ALIASES + BackupPrefs.encryptedKeys.values.flatten().map { it.alias }
        val unresolved = mutableListOf<String>()
        val used = mutableMapOf<String, String>()
        // The backup engine builds ciphers itself from the aliases in the tables; that does not count as a new encrypted store
        sources.filter { it.parentFile.name != "backup" }.forEach { file ->
            callRegex.findAll(file.readText()).forEach { m ->
                val arg = m.groupValues[1]
                val alias = resolve(file, arg)
                if (alias == null) unresolved += "${file.name}: KeystoreKeyCipher($arg)" else used[alias] = file.name
            }
        }
        assertTrue("found no KeystoreKeyCipher calls; the scan is broken", used.size > 10)
        assertTrue("cannot resolve the alias of: $unresolved — use a string literal or a const val", unresolved.isEmpty())
        val missing = used.filterKeys { it !in registered && it !in NOT_BACKED_UP }
        assertTrue(
            "Keystore aliases not registered in BackupEngine.ENCRYPTED_FILES / BackupPrefs.encryptedKeys " +
                "(they would be exported as ciphertext): $missing",
            missing.isEmpty(),
        )
    }
}
