// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice.ui

import com.wangzan101.mika.voice.model.MemoryVoiceCatalogBackend
import com.wangzan101.mika.voice.model.VoiceAccount
import com.wangzan101.mika.voice.model.VoiceAccountManager
import com.wangzan101.mika.voice.model.VoiceCatalogStore
import com.wangzan101.mika.voice.model.VoiceCredentialStore
import com.wangzan101.mika.voice.model.VoiceCredentials
import com.wangzan101.mika.voice.model.testCredentialStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "New voice account": the account name is for people to read, often Chinese and with spaces; credential IDs only accept `[A-Za-z0-9._:-]`.
 * Previously the account name was used directly as the ID, so filling in a key and saving threw IllegalArgumentException inside the tap handler (crash).
 */
class OwnedVoiceAccountSaveTest {
    private val names = listOf("豆包实时语音", "阿里 Token Plan", "my voice/v1", "语音😀", "x".repeat(300), "volc-live")

    @Test fun `any account name saves its key and app id and reads them back`() {
        val store = testCredentialStore()
        val catalog = VoiceCatalogStore(MemoryVoiceCatalogBackend(), migrated = true)
        val manager = VoiceAccountManager(catalog, store)
        names.forEach { name ->
            val service = ownedVoiceService(name)
            manager.saveVoiceAccount(service, VoiceCredentials(apiKey = "k-$name", appId = "123456789"))
            val secretId = (service.account as VoiceAccount.VoiceOwned).secretId
            assertTrue(secretId, VoiceCredentialStore.validSecretId(secretId))
            assertEquals(name.trim(), catalog.state.value.services.single { it.id == service.id }.name)
            val read = store.read(secretId)!!
            assertEquals("k-$name", read.apiKey)
            assertEquals("123456789", read.appId)
        }
    }

    @Test fun `names that were already valid keep their credential id, others never collide`() {
        // English names that could be saved before keep their original IDs, so saved keys can still be found
        assertEquals("volc-live", (ownedVoiceService(" volc-live ").account as VoiceAccount.VoiceOwned).secretId)
        val ids = (names + listOf("豆包实时语音2", "my voice_v1", "my_voice/v1")).map {
            (ownedVoiceService(it).account as VoiceAccount.VoiceOwned).secretId
        }
        assertEquals(ids.size, ids.toSet().size)
    }
}
