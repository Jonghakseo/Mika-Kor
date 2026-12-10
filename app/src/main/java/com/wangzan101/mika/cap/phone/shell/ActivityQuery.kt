// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

/**
 * When the system API can't query which pages can handle an Intent (some systems read extra settings in the app-side query, and the shell identity can't read them, so it throws),
 * ask `cmd package query-activities` instead: the query runs in the system service and only accepts the shell identity. No Android classes, so unit tests call it directly.
 */
internal object ActivityQuery {
    /** Command arguments: [action], optional [type], [uri], [category]; when [packageName] is given, query only that package; [user] is which user to query (current user by default). */
    fun args(action: String, type: String? = null, uri: String? = null, category: String? = null, packageName: String? = null, user: String = "current"): List<String> =
        listOf("cmd", "package", "query-activities", "--brief", "--user", user, "-a", action) +
            listOfNotNull(type?.let { "-t" }, type) + listOfNotNull(uri?.let { "-d" }, uri) +
            listOfNotNull(category?.let { "-c" }, category) + listOfNotNull(packageName?.let { "-p" }, packageName)

    /** Extract (package name, full class name) for each page from the output; short class names starting with a dot get the package name prepended. */
    fun parse(output: String): List<Pair<String, String>> = output.lineSequence().mapNotNull { line ->
        val m = COMPONENT.matchEntire(line.trim()) ?: return@mapNotNull null
        val (pkg, cls) = m.destructured
        pkg to if (cls.startsWith(".")) pkg + cls else cls
    }.distinct().toList()

    private val COMPONENT = Regex("""([A-Za-z][\w.]*)/([\w.$]+)""")
}
