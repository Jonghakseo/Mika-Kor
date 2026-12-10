// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.phone

/**
 * The "Operating pace" resolved when a task starts: global level + the per-app override list from settings (Apps not overridden follow the global one).
 * Apps marked careful in the built-in app knowledge are preset to [OperatingPace.HUMAN] when the list is first initialized (see the app settings side); at runtime only this resolution is consulted.
 */
class AppPacePlan(
    /** Global level (Settings > While working > Operating pace; when the eval hook sets a level, this is the hook's value and the overrides are empty). */
    val global: OperatingPace,
    /** Per-app overrides: package name -> level. */
    val overrides: Map<String, OperatingPace> = emptyMap(),
) {
    /** The actual level of [pkg]: the override if there is one, otherwise global; unknown package name (null) is global. */
    fun of(pkg: String?): OperatingPace = overrides[pkg] ?: global

    /** Whether [pkg] limits browsing speed (screens counted, subject to the cap): only an explicit "Human-like" set by the user counts; a global Human-like does not bring the cap with it (same as before: the cap is only for careful Apps). */
    fun capped(pkg: String?): Boolean = pkg != null && overrides[pkg] == OperatingPace.HUMAN

    /** All Apps run "fast" (global fast and no slower override): dwelling can be turned off entirely ([AppPacing.Off]). */
    val allFast: Boolean get() = global == OperatingPace.FAST && overrides.values.all { it == OperatingPace.FAST }

    /** The pace of step-by-step operation in Apps for this task: with overrides it cannot be reshaped wholesale by the global level, so both sets of limits are unified and fast/slow is decided per App. */
    fun appPacing(random: kotlin.random.Random = kotlin.random.Random.Default): AppPacing =
        if (allFast) AppPacing.Off else AppPacing.human(random)
}
