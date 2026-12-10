// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.docs.ReadmeSections
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The README's provider preset section is read entry by entry from the source; this compares it against the real objects and fails when the source changes and the reading doesn't keep up. */
class ReadmePresetsTest {
    @Test fun sourceReadingMatchesProviderPresets() {
        val source = File("../${ReadmeSections.PRESETS_SOURCE}").readText()
        assertEquals(
            ProviderPresets.all.map { ReadmeSections.Preset(it.label, it.kind.name, it.baseUrl) },
            ReadmeSections.presets(source),
        )
    }
}
