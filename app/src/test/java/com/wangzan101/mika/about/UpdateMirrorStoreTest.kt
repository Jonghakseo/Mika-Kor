// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UpdateMirrorStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file() = File(tmp.root, UpdateMirrorStore.FILE)

    private fun store(): UpdateMirrorStore {
        var i = 0
        return UpdateMirrorStore(file()) { "id-${i++}" }
    }

    private fun loaded(store: UpdateMirrorStore) = store.apply { ensureLoaded() }

    @Test fun missingFileIsSeededWithPresetsOnce() {
        val store = loaded(store())
        assertEquals(UpdateMirrors.PRESETS.map { it.prefix }, store.mirrors.value.map { it.prefix })
        assertFalse(store.enabled.value) // 포크: 새 설치는 미러 다운로드가 꺼져 있다
        assertTrue(file().isFile)
        assertFalse(loaded(UpdateMirrorStore(file())).enabled.value) // 꺼진 값이 파일에 저장된다

        // After the user has made changes, starting again does not overwrite them with the presets.
        store.delete(store.mirrors.value.first().id)
        val again = loaded(UpdateMirrorStore(file()))
        assertEquals(UpdateMirrors.PRESETS.size - 1, again.mirrors.value.size)
    }

    @Test fun addNormalizesPrefixAndFallsBackToHostForName() {
        val store = loaded(store())
        assertNull(store.add("", "https://mirror.example.test"))
        val added = store.mirrors.value.last()
        assertEquals("https://mirror.example.test/", added.prefix)
        assertEquals("mirror.example.test", added.name)

        assertNull(store.add("  My mirror  ", "https://mirror.example.test/sub/"))
        assertEquals("My mirror", store.mirrors.value.last().name)
        assertEquals("https://mirror.example.test/sub/", store.mirrors.value.last().prefix)
    }

    @Test fun rejectsUnsafeOrDuplicateMirrors() {
        val store = loaded(store())
        for (bad in listOf(
            "http://mirror.example.test/",
            "https://user:pass@mirror.example.test/",
            "https://mirror.example.test/?token=1",
            "https://mirror.example.test/#x",
            "not a url",
            "",
        )) {
            assertEquals(bad, UpdateMirrorError.InvalidPrefix, store.add("", bad))
        }
        assertEquals(UpdateMirrorError.InvalidName, store.add("x".repeat(UpdateMirrors.NAME_MAX + 1), "https://m.example.test/"))
        assertEquals(UpdateMirrorError.Duplicate, store.add("", "https://ghfast.top"))
        assertEquals(UpdateMirrors.PRESETS.size, store.mirrors.value.size)
        assertFalse(file().readText().contains("m.example.test"))
    }

    @Test fun stopsAtTheMaximum() {
        var i = 0
        val store = loaded(UpdateMirrorStore(file(), { "id-${i++}" }))
        var n = 0
        while (store.mirrors.value.size < UpdateMirrors.MAX) {
            assertNull(store.add("", "https://m${n++}.example.test/"))
        }
        assertEquals(UpdateMirrorError.TooMany, store.add("", "https://extra.example.test/"))
        assertEquals(UpdateMirrors.MAX, store.mirrors.value.size)
    }

    @Test fun updateDeleteAndReorderArePersisted() {
        val store = loaded(store())
        val first = store.mirrors.value[1]
        assertNull(store.update(first.id, "Renamed", "https://changed.example.test/"))
        assertEquals("Renamed", store.mirrors.value[1].name)
        assertEquals("https://changed.example.test/", store.mirrors.value[1].prefix)
        assertEquals(UpdateMirrorError.Duplicate, store.update(first.id, "x", "https://gh-proxy.com/"))

        val reordered = store.mirrors.value.map { it.id }.reversed()
        assertNull(store.reorder(reordered))
        assertEquals(reordered, store.mirrors.value.map { it.id })
        assertEquals(UpdateMirrorError.SaveFailed, store.reorder(reordered.dropLast(1)))

        assertNull(store.delete(reordered.first()))
        assertNull(store.delete("missing"))
        assertEquals(reordered.drop(1), store.mirrors.value.map { it.id })

        val again = loaded(UpdateMirrorStore(file()))
        assertEquals(store.mirrors.value, again.mirrors.value)
    }

    @Test fun enabledSwitchIsPersistedAndInSnapshot() {
        val store = loaded(store())
        assertNull(store.setEnabled(true))
        assertTrue(store.snapshot().enabled)
        assertEquals(store.mirrors.value, store.snapshot().mirrors)
        assertTrue(loaded(UpdateMirrorStore(file())).enabled.value)
    }

    /** 포크: 옛 파일(표시 없음)도 한 번 켜지 않고 저장된 값을 따른다. 원본 빌드가 쓴 파일도 읽는다. */
    @Test fun oldFilesKeepTheirStoredValue() {
        // 기본으로 켜기 전의 옛 파일: 꺼져 있고 표시가 없다 → 켜지 않는다
        file().writeText("""{"enabled":false,"mirrors":[{"id":"1","name":"One","prefix":"https://one.example.test/"}]}""")
        val store = loaded(store())
        assertFalse(store.enabled.value)
        assertEquals(listOf("1"), store.mirrors.value.map { it.id })
        assertFalse(loaded(UpdateMirrorStore(file())).enabled.value)
        assertEquals("""{"enabled":false,"mirrors":[{"id":"1","name":"One","prefix":"https://one.example.test/"}]}""", file().readText())

        // 표시 없이 켜져 있던 옛 파일은 켜진 채로 둔다
        file().writeText("""{"enabled":true,"mirrors":[]}""")
        assertTrue(loaded(UpdateMirrorStore(file())).enabled.value)

        // 원본 빌드가 쓴 파일(표시 있음): 켜져 있으면 켜진 채, 꺼져 있으면 꺼진 채
        file().writeText("""{"enabled":true,"mirrors":[],"defaultOnApplied":true}""")
        assertTrue(loaded(UpdateMirrorStore(file())).enabled.value)
        file().writeText("""{"enabled":false,"mirrors":[],"defaultOnApplied":true}""")
        assertFalse(loaded(UpdateMirrorStore(file())).enabled.value)
    }

    /** 새 설치에서 사용자가 켜고 끈 값은 저장되고 다시 시작해도 유지된다. */
    @Test fun userTurningItOnAndOffOnAFreshInstallSticks() {
        val store = loaded(store())
        assertNull(store.setEnabled(true))
        assertTrue(loaded(UpdateMirrorStore(file())).enabled.value)
        assertNull(store.setEnabled(false))
        assertFalse(loaded(UpdateMirrorStore(file())).enabled.value)
    }

    @Test fun readsExistingFilesWithInvalidEntriesAndPersistsEmptyList() {
        file().writeText(
            """{"enabled":true,"mirrors":[
                {"id":"1","name":"One","prefix":"https://one.example.test"},
                {"id":"1","name":"Duplicate","prefix":"https://two.example.test/"},
                {"id":"2","name":"Bad","prefix":"http://bad.example.test/"},
                {"id":3,"name":"Bad","prefix":"https://bad.example.test/"},
                null
            ]}""".trimIndent(),
        )
        val store = loaded(store())
        assertEquals(listOf(UpdateMirror("1", "One", "https://one.example.test/")), store.mirrors.value)
        assertTrue(store.enabled.value)
        assertNull(store.delete("1"))
        val again = loaded(UpdateMirrorStore(file()))
        assertTrue(again.enabled.value)
        assertTrue(again.mirrors.value.isEmpty())
    }

    @Test fun corruptFileIsNotOverwrittenUntilUserResets() {
        file().parentFile.mkdirs()
        file().writeText("{not json")
        val store = loaded(store())
        assertTrue(store.unreadable.value)
        assertTrue(store.mirrors.value.isEmpty())
        assertEquals(UpdateMirrorError.Unreadable, store.add("", "https://m.example.test/"))
        assertEquals(UpdateMirrorError.Unreadable, store.setEnabled(true))
        assertEquals("{not json", file().readText())

        assertNull(store.resetDefaults())
        assertFalse(store.unreadable.value)
        assertEquals(UpdateMirrors.PRESETS.map { it.prefix }, store.mirrors.value.map { it.prefix })
        assertFalse(file().readText().contains("not json"))
    }

    @Test fun candidatesKeepUserOrderAndAlwaysEndWithOfficial() {
        val official = "https://github.com/wangzan101/Mika/releases/download/v0.2.0/Mika.apk"
        val mirrors = listOf(
            UpdateMirror("1", "One", "https://one.example.test/"),
            UpdateMirror("2", "Two", "https://two.example.test/"),
        )
        assertEquals(listOf(official), UpdateMirrors.candidates(official, MirrorSettings()))
        assertEquals(listOf(official), UpdateMirrors.candidates(official, MirrorSettings(enabled = true)))
        assertEquals(
            listOf("https://one.example.test/$official", "https://two.example.test/$official", official),
            UpdateMirrors.candidates(official, MirrorSettings(enabled = true, mirrors = mirrors)),
        )
    }

    @Test fun prefixNormalization() {
        assertEquals("https://m.example.test/", UpdateMirrors.normalizePrefix("  https://m.example.test  "))
        assertEquals("https://m.example.test/sub/", UpdateMirrors.normalizePrefix("https://m.example.test/sub"))
        assertEquals("https://m.example.test:8443/", UpdateMirrors.normalizePrefix("https://m.example.test:8443"))
        assertNull(UpdateMirrors.normalizePrefix("http://m.example.test/"))
        assertNull(UpdateMirrors.normalizePrefix("https://m.example.test/?q=1"))
        assertEquals("m.example.test", UpdateMirrors.host("https://m.example.test/"))
    }
}
