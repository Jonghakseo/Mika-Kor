// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.teach

/** One route step after folding. [kind] null means a synthesized launch/switch step, not an operation in the demonstration. */
data class RouteStep(val app: String?, val text: String, val kind: TeachKind?)

/** The apps actually used in this demonstration. [browser] is decided by the caller from the system default browser and is only a hint. */
data class RouteApp(val packageName: String, val label: String, val browser: Boolean)

data class TeachRoute(
    val steps: List<RouteStep>,
    val apps: List<RouteApp>,
    val folded: List<String>,
) {
    /**
     * The deterministic first step that turns "what the person did" into "how Mika does it":
     * going back to the home screen, finding the icon and opening the app only serve to get the person into the app; in the skill they are written as "启动/改用/回到 <App>" (launch/switch to/go back to <App>).
     *
     * When the home screen cannot be recognized ([launcherPackages] is empty), the whole thing is kept as is, so no step is wrongly deleted.
     * When the browser cannot be recognized, only the role hint is left out; folding is not affected.
     */
    companion object {
        fun fold(
            steps: List<TeachStep>,
            launcherPackages: Set<String>,
            browserPackages: Set<String>,
            label: (String) -> String,
        ): TeachRoute {
            if (launcherPackages.isEmpty()) return failOpen(steps, browserPackages, label)

            val apps = LinkedHashMap<String, RouteApp>()
            val out = ArrayList<RouteStep>(steps.size)
            val folded = ArrayList<String>()
            var lastApp: String? = null
            var viaLauncher = false

            steps.forEach { step ->
                val pkg = step.packageName
                if (pkg != null && pkg in launcherPackages) {
                    folded += foldLine(step)
                    viaLauncher = true
                    return@forEach
                }
                // A window by itself is not an operation: it may be the minus-one screen, the input method or a system overlay, so that package must not be taken as the app used this time.
                if (step.kind == TeachKind.Window) return@forEach
                if (pkg == null) {
                    out += RouteStep(null, teachLine(step), step.kind)
                    return@forEach
                }
                val name = label(pkg).trim().ifEmpty { pkg }
                val previous = lastApp
                when {
                    previous == null && viaLauncher ->
                        out += RouteStep(pkg, "启动 $name", null)
                    viaLauncher && pkg == previous ->
                        out += RouteStep(pkg, "回到 $name", null)
                    previous != null && pkg != previous ->
                        out += RouteStep(pkg, (if (pkg in apps) "回到 " else "改用 ") + name, null)
                }
                lastApp = pkg
                viaLauncher = false
                apps.getOrPut(pkg) { RouteApp(pkg, name, pkg in browserPackages) }
                // A window switch by itself is not an operation: it is the result of the previous step, or already expressed by a synthesized step.
                if (step.kind != TeachKind.Window) out += RouteStep(pkg, teachLine(step), step.kind)
            }
            return TeachRoute(out, apps.values.toList(), folded)
        }

        private fun failOpen(
            steps: List<TeachStep>,
            browserPackages: Set<String>,
            label: (String) -> String,
        ): TeachRoute {
            val apps = LinkedHashMap<String, RouteApp>()
            steps.forEach { step ->
                val pkg = step.packageName ?: return@forEach
                apps.getOrPut(pkg) { RouteApp(pkg, label(pkg).trim().ifEmpty { pkg }, pkg in browserPackages) }
            }
            return TeachRoute(
                steps = steps.map { RouteStep(it.packageName, teachLine(it), it.kind) },
                apps = apps.values.toList(),
                folded = emptyList(),
            )
        }

        /**
         * Only used to show people "what was left out" and to give the model a reference line. No technical notes on package name or window.
         */
        private fun foldLine(step: TeachStep): String {
            val target = step.nodeName ?: step.viewId
            return when (step.kind) {
                TeachKind.Window -> step.window?.let { "切到「$it」" } ?: "切换了界面"
                TeachKind.Click -> target?.let { "点了「$it」" } ?: "点了一下"
                TeachKind.LongClick -> target?.let { "长按了「$it」" } ?: "长按了一下"
                TeachKind.Type -> target?.let { "在「$it」输入了文字" } ?: "输入了文字"
                TeachKind.Scroll -> "滚动"
            }
        }
    }
}
