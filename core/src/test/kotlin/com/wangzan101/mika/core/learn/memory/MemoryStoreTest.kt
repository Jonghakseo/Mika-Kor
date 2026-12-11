// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryStoreTest {
    private class FakePersistence(var stored: List<MemoryItem> = emptyList()) : MemoryPersistence {
        var saves = 0
        var failNext = false
        override fun load() = stored
        override fun save(items: List<MemoryItem>) {
            if (failNext) { failNext = false; throw java.io.IOException("disk full") }
            saves++; stored = items
        }
    }

    private var now = 1_000L
    private var seq = 0
    private fun store(p: FakePersistence = FakePersistence(), limit: Int = 500) =
        MemoryStore(p, clock = { now }, ids = { "id${++seq}" }, limit = limit)

    private val said = MemorySource(type = "user_said", quote = "外卖不要香菜", conversationId = "c1", atMs = 1L)

    private fun rejectCode(r: Result<*>) = (r.exceptionOrNull() as MemoryRejected).code

    @Test fun procedureStartsPendingOthersActive() {
        val s = store()
        assertEquals(MemoryStatus.active, s.add(MemoryKind.fact, "用户的妈妈备注为老妈", listOf("妈妈"), said).getOrThrow().item.status)
        assertEquals(MemoryStatus.active, s.add(MemoryKind.preference, "外卖不要香菜", listOf("外卖"), said).getOrThrow().item.status)
        assertEquals(MemoryStatus.pending, s.add(MemoryKind.procedure, "点外卖先比价", listOf("外卖"), said).getOrThrow().item.status)
    }

    @Test fun limitEnforced() {
        val s = store(limit = 2)
        s.add(MemoryKind.fact, "一", emptyList(), said).getOrThrow()
        s.add(MemoryKind.procedure, "二", emptyList(), said).getOrThrow() // pending counts too
        assertEquals("memory_full", rejectCode(s.add(MemoryKind.fact, "三", emptyList(), said)))
        assertEquals(2, s.items.value.size)
    }

    @Test fun contentLengthEnforced() {
        val s = store()
        assertEquals("too_long", rejectCode(s.add(MemoryKind.fact, "   ", emptyList(), said)))
        assertEquals("too_long", rejectCode(s.add(MemoryKind.fact, "字".repeat(201), emptyList(), said)))
        assertTrue(s.add(MemoryKind.fact, "字".repeat(200), emptyList(), said).isSuccess)
        val id = s.items.value.single().id
        assertEquals("too_long", rejectCode(s.update(id, "字".repeat(201), null, null)))
    }

    @Test fun sensitiveRejected() {
        val s = store()
        assertEquals("sensitive", rejectCode(s.add(MemoryKind.fact, "支付密码是123456", emptyList(), said)))
        assertEquals("sensitive", rejectCode(s.add(MemoryKind.fact, "用户喜欢清淡", listOf("验证码 8842"), said)))
        assertTrue(s.items.value.isEmpty())
    }

    @Test fun updateKeepsBeforeAndUndoRestores() {
        val s = store()
        val added = s.add(MemoryKind.preference, "外卖不要香菜", listOf("外卖"), said).getOrThrow()
        now = 2_000L
        val upd = s.update(added.item.id, "外卖不要香菜和葱", null, null).getOrThrow()
        assertEquals(added.item, upd.before)
        assertEquals("外卖不要香菜和葱", upd.item.content)
        assertEquals("外卖不要香菜", upd.item.replaces)
        assertEquals(listOf("外卖"), upd.item.keywords)
        assertEquals(2_000L, upd.item.updatedAt)
        assertTrue(s.undo(upd.undoToken))
        assertEquals(listOf(added.item), s.items.value)
        assertFalse(s.undo(upd.undoToken)) // A token becomes invalid once used
        assertEquals("not_found", rejectCode(s.update("nope", "x", null, null)))
    }

    @Test fun forgetThenUndoRestores() {
        val s = store()
        val added = s.add(MemoryKind.fact, "用户住在浦东", emptyList(), said).getOrThrow()
        val f = s.forget(added.item.id).getOrThrow()
        assertEquals(added.item, f.before)
        assertTrue(s.items.value.isEmpty())
        assertTrue(s.undo(f.undoToken))
        assertEquals(listOf(added.item), s.items.value)
        assertEquals("not_found", rejectCode(s.forget("nope")))
    }

    @Test fun addThenUndoRemoves() {
        val s = store()
        val added = s.add(MemoryKind.fact, "用户住在浦东", emptyList(), said).getOrThrow()
        assertTrue(s.undo(added.undoToken))
        assertTrue(s.items.value.isEmpty())
        assertFalse(s.undo("unknown"))
    }

    @Test fun undoTokensKeepOnlyLatest50() {
        val s = store()
        val tokens = (1..51).map { s.add(MemoryKind.fact, "事实$it", emptyList(), said).getOrThrow().undoToken }
        assertFalse(s.undo(tokens.first()))
        assertTrue(s.undo(tokens.last()))
    }

    @Test fun approveMakesActive() {
        val s = store()
        val p = s.add(MemoryKind.procedure, "点外卖先比价", emptyList(), said).getOrThrow()
        assertTrue(s.approve(p.item.id))
        assertEquals(MemoryStatus.active, s.items.value.single().status)
        assertFalse(s.approve(p.item.id)) // Already in effect
        assertFalse(s.approve("nope"))
        s.setPinned(p.item.id, true)
        assertTrue(s.items.value.single().pinned)
    }

    /** Rejecting the model's change to an existing how-to: restore the original and keep it in effect, instead of deleting the whole item. */
    @Test fun revertPendingRestoresTheApprovedProcedure() {
        val s = store()
        val added = s.add(MemoryKind.procedure, "点外卖先比价", emptyList(), said).getOrThrow()
        assertTrue(s.approve(added.item.id))
        now = 2_000L
        val auto = MemorySource(type = "auto", quote = "以后先看优惠券", conversationId = "c1", atMs = 2L)
        val updated = s.update(added.item.id, "点外卖先看优惠券", emptyList(), auto).getOrThrow()
        assertEquals(MemoryStatus.pending, updated.item.status)
        assertEquals("点外卖先比价", updated.item.replaces)

        assertTrue(s.revertPending(added.item.id))
        val restored = s.items.value.single()
        assertEquals("点外卖先比价", restored.content)
        assertEquals(MemoryStatus.active, restored.status)
        assertNull(restored.replaces)
        assertFalse(s.revertPending(added.item.id)) // Already in effect
    }

    /** "No thanks" on the result card while the undo token is still there: undo this edit; the how-to approved before stays in effect. */
    @Test fun rejectPendingUndoesTheChangeWhileTheTokenIsValid() {
        val s = store()
        val added = s.add(MemoryKind.procedure, "点外卖先比价", emptyList(), said).getOrThrow()
        assertTrue(s.approve(added.item.id))
        val auto = MemorySource(type = "user_said", quote = "以后先看优惠券", conversationId = "c1", atMs = 2L)
        val updated = s.update(added.item.id, "点外卖先看优惠券", emptyList(), auto).getOrThrow()
        assertTrue(s.rejectPending(added.item.id, updated.undoToken))
        val restored = s.items.value.single()
        assertEquals("点外卖先比价", restored.content)
        assertEquals(MemoryStatus.active, restored.status)
    }

    /** After a restart the undo token is expired: "No thanks" on an edit of an existing how-to restores the original; only "No thanks" on a new how-to deletes it. */
    @Test fun rejectPendingAfterRestartRestoresTheApprovedProcedureOrDeletesANewOne() {
        val p = FakePersistence()
        val before = store(p)
        val edited = before.add(MemoryKind.procedure, "点外卖先比价", emptyList(), said).getOrThrow()
        before.approve(edited.item.id)
        before.update(edited.item.id, "点外卖先看优惠券", emptyList(), said)
        val fresh = before.add(MemoryKind.procedure, "订奶茶去冰", emptyList(), said).getOrThrow()

        // Restart: same file, new store; the earlier undo tokens are no longer recognized
        val s = store(p)
        assertFalse(s.undo(edited.undoToken!!)); assertFalse(s.undo(fresh.undoToken!!))
        assertTrue(s.rejectPending(edited.item.id, edited.undoToken))
        val restored = s.items.value.first { it.id == edited.item.id }
        assertEquals("点外卖先比价", restored.content)
        assertEquals(MemoryStatus.active, restored.status)

        assertTrue(s.rejectPending(fresh.item.id, fresh.undoToken))
        assertEquals(listOf("点外卖先比价"), s.items.value.map { it.content })
    }

    /** This one was already approved elsewhere and is in effect: a stale "No thanks" on the result card does not delete it. */
    @Test fun rejectPendingLeavesAnApprovedProcedureAlone() {
        val s = store()
        val added = s.add(MemoryKind.procedure, "点外卖先比价", emptyList(), said).getOrThrow()
        assertTrue(s.approve(added.item.id))
        assertFalse(s.rejectPending(added.item.id, "expired"))
        assertEquals(listOf(added.item.copy(status = MemoryStatus.active)), s.items.value)
    }

    /** The undo token is still valid but it was already approved in settings: an add is not deleted, an edit is not reverted, and the approved content stays in effect. */
    @Test fun rejectPendingKeepsAnApprovedChangeEvenWithAValidToken() {
        val s = store()
        val fresh = s.add(MemoryKind.procedure, "订奶茶去冰", emptyList(), said).getOrThrow()
        assertTrue(s.approve(fresh.item.id))
        assertFalse(s.rejectPending(fresh.item.id, fresh.undoToken))

        val edited = s.add(MemoryKind.procedure, "点外卖先比价", emptyList(), said).getOrThrow()
        assertTrue(s.approve(edited.item.id))
        val updated = s.update(edited.item.id, "点外卖先看优惠券", emptyList(), said).getOrThrow()
        assertEquals(MemoryStatus.pending, updated.item.status)
        assertTrue(s.approve(edited.item.id))
        assertFalse(s.rejectPending(edited.item.id, updated.undoToken))

        assertEquals(setOf("订奶茶去冰", "点外卖先看优惠券"), s.items.value.map { it.content }.toSet())
        assertTrue(s.items.value.all { it.status == MemoryStatus.active })
    }

    /** A new item pending approval has no old content: it cannot be "restored", and the caller still treats it as a deletion. */
    @Test fun revertPendingRefusesANewPendingProcedure() {
        val s = store()
        val added = s.add(MemoryKind.procedure, "点外卖先比价", emptyList(), said).getOrThrow()
        assertEquals(MemoryStatus.pending, added.item.status)
        assertFalse(s.revertPending(added.item.id))
        assertEquals(1, s.items.value.size)
        assertTrue(s.forget(added.item.id).isSuccess)
        assertTrue(s.items.value.isEmpty())
    }

    /** A new how-to was edited again by the model while pending approval: there is no approved old content to go back to, so "No" is still a deletion. */
    @Test fun newProcedureEditedWhilePendingHasNothingToRevertTo() {
        val s = store()
        val added = s.add(MemoryKind.procedure, "点外卖先比价", emptyList(), said).getOrThrow()
        val auto = MemorySource(type = "auto", quote = "以后先看优惠券", conversationId = "c1", atMs = 2L)
        val updated = s.update(added.item.id, "点外卖先看优惠券", emptyList(), auto).getOrThrow()
        assertEquals(MemoryStatus.pending, updated.item.status)
        assertNull(updated.item.replaces)
        assertFalse(s.revertPending(added.item.id))
    }

    /** An edited how-to is edited again while pending approval: "No" goes back to the approved version, not to the one produced by the first edit. */
    @Test fun secondEditWhilePendingStillRevertsToTheApprovedProcedure() {
        val s = store()
        val added = s.add(MemoryKind.procedure, "点外卖先比价", emptyList(), said).getOrThrow()
        assertTrue(s.approve(added.item.id))
        val auto = MemorySource(type = "auto", quote = "以后先看优惠券", conversationId = "c1", atMs = 2L)
        s.update(added.item.id, "点外卖先看优惠券", emptyList(), auto).getOrThrow()
        s.update(added.item.id, "点外卖先看优惠券和满减", emptyList(), auto).getOrThrow()
        assertTrue(s.revertPending(added.item.id))
        assertEquals("点外卖先比价", s.items.value.single().content)
    }

    /** Changing only the keywords doesn't change the how-to itself, so no re-approval is needed, and there is no path where "rejecting the change deletes the original item". */
    @Test fun keywordOnlyUpdateDoesNotRependAProcedure() {
        val s = store()
        val added = s.add(MemoryKind.procedure, "点外卖先比价", emptyList(), said).getOrThrow()
        assertTrue(s.approve(added.item.id))
        val auto = MemorySource(type = "auto", quote = "点外卖时也看看优惠券", conversationId = "c1", atMs = 2L)
        val updated = s.update(added.item.id, "点外卖先比价", listOf("优惠券"), auto).getOrThrow()
        assertEquals(MemoryStatus.active, updated.item.status)
        assertNull(updated.item.replaces)
        assertEquals(listOf("优惠券"), updated.item.keywords)
    }

    @Test fun markUsedCountsAndTimestamps() {
        val s = store()
        val a = s.add(MemoryKind.fact, "甲", emptyList(), said).getOrThrow().item
        val b = s.add(MemoryKind.fact, "乙", emptyList(), said).getOrThrow().item
        now = 5_000L
        s.markUsed(listOf(a.id))
        s.markUsed(listOf(a.id))
        val byId = s.items.value.associateBy { it.id }
        assertEquals(2, byId.getValue(a.id).useCount)
        assertEquals(5_000L, byId.getValue(a.id).lastUsedAt)
        assertEquals(0, byId.getValue(b.id).useCount)
        assertNull(byId.getValue(b.id).lastUsedAt)
    }

    @Test fun everyChangePersists() {
        val p = FakePersistence()
        val s = store(p)
        val a = s.add(MemoryKind.procedure, "做法", emptyList(), said).getOrThrow()
        assertEquals(1, p.saves)
        s.update(a.item.id, "新做法", listOf("k"), null).getOrThrow(); assertEquals(2, p.saves)
        s.approve(a.item.id); assertEquals(3, p.saves)
        s.setPinned(a.item.id, true); assertEquals(4, p.saves)
        s.markUsed(listOf(a.item.id)); assertEquals(5, p.saves)
        val f = s.forget(a.item.id).getOrThrow(); assertEquals(6, p.saves)
        s.undo(f.undoToken); assertEquals(7, p.saves)
        s.clearAll(); assertEquals(8, p.saves)
        assertEquals(s.items.value, p.stored)
        // A rejected write is not persisted to disk
        s.add(MemoryKind.fact, "", emptyList(), said)
        assertEquals(8, p.saves)
        // On reopen, read back from what was persisted to disk
        val p2 = FakePersistence()
        val s1 = store(p2)
        s1.add(MemoryKind.fact, "甲", emptyList(), said)
        assertEquals(p2.stored, store(p2).items.value)
    }

    @Test fun clearAllEmpties() {
        val s = store()
        val a = s.add(MemoryKind.fact, "甲", emptyList(), said).getOrThrow()
        s.clearAll()
        assertTrue(s.items.value.isEmpty())
        assertFalse(s.undo(a.undoToken)) // After clearing, it cannot be undone back
    }

    @Test fun updatedProcedureNeedsApprovalAgain() {
        val s = store()
        val p = s.add(MemoryKind.procedure, "点外卖先比价", emptyList(), said).getOrThrow()
        s.approve(p.item.id)
        assertEquals(MemoryStatus.pending, s.update(p.item.id, "点外卖先比三家", null, said).getOrThrow().item.status)
        s.approve(p.item.id)
        val manual = MemorySource(type = "manual", atMs = 3L)
        assertEquals(MemoryStatus.active, s.update(p.item.id, "点外卖先比两家", null, manual).getOrThrow().item.status)
        assertEquals(MemoryStatus.active, s.update(p.item.id, "点外卖先比四家", null, null).getOrThrow().item.status)
    }

    @Test fun updateUndoRefusedAfterLaterChange() {
        val s = store()
        val a = s.add(MemoryKind.fact, "甲", emptyList(), said).getOrThrow()
        val first = s.update(a.item.id, "乙", null, null).getOrThrow()
        val second = s.update(a.item.id, "丙", null, null).getOrThrow()
        assertFalse(s.undo(first.undoToken)) // It was changed again afterwards, so "丙" (C) must not be wiped out
        assertEquals("丙", s.items.value.single().content)
        assertTrue(s.undo(second.undoToken))
        assertEquals("乙", s.items.value.single().content)
        val third = s.update(a.item.id, "丁", null, null).getOrThrow()
        s.forget(a.item.id).getOrThrow()
        assertFalse(s.undo(third.undoToken)) // A forgotten item is not quietly revived by undoing an update
        assertTrue(s.items.value.isEmpty())
    }

    @Test fun updateUndoKeepsUsageAndPin() {
        val s = store()
        val a = s.add(MemoryKind.fact, "甲", emptyList(), said).getOrThrow()
        val upd = s.update(a.item.id, "乙", null, null).getOrThrow()
        now = 9_000L
        s.markUsed(listOf(a.item.id))
        s.setPinned(a.item.id, true)
        assertTrue(s.undo(upd.undoToken)) // Being used or pinned does not count as being changed again
        val cur = s.items.value.single()
        assertEquals("甲", cur.content)
        assertEquals(1, cur.useCount)
        assertEquals(9_000L, cur.lastUsedAt)
        assertTrue(cur.pinned)
    }

    @Test fun unreadableFileNeverOverwrittenAndRetried() {
        var failures = 2
        val p = object : MemoryPersistence {
            var stored = listOf(MemoryItem("old", MemoryKind.fact, "原有的记忆", emptyList(), said, MemoryStatus.active, createdAt = 0, updatedAt = 0))
            var saves = 0
            override fun load(): List<MemoryItem> { if (failures-- > 0) throw java.security.KeyStoreException("busy"); return stored }
            override fun save(items: List<MemoryItem>) { saves++; stored = items }
        }
        val s = MemoryStore(p, clock = { now }, ids = { "id${++seq}" })
        assertFalse(s.available)
        assertTrue(s.items.value.isEmpty())
        assertEquals("unavailable", rejectCode(s.add(MemoryKind.fact, "新的", emptyList(), said))) // The second read also fails
        assertEquals(0, p.saves)
        s.markUsed(listOf("old"))
        assertEquals(0, p.saves)
        // The third read succeeds: the existing items are still there, and the new one is appended
        assertTrue(s.add(MemoryKind.fact, "新的", emptyList(), said).isSuccess)
        assertTrue(s.available)
        assertEquals(listOf("原有的记忆", "新的"), p.stored.map { it.content })
    }

    @Test fun contentWhitespaceCollapsed() {
        val s = store()
        val a = s.add(MemoryKind.fact, "  用户住在\n浦东   张江 ", listOf(" 住 址 "), said).getOrThrow()
        assertEquals("用户住在 浦东 张江", a.item.content)
        assertEquals(listOf("住 址"), a.item.keywords)
        assertEquals("用户住在 张江", s.update(a.item.id, "用户住在\t\t张江", null, null).getOrThrow().item.content)
    }

    /** The character count shown in the input field is computed as it would be saved: extra whitespace doesn't count, matching whether it can be saved. */
    @Test fun storedLengthCountsWhatGetsSaved() {
        assertEquals(0, MemoryStore.storedLength("   "))
        // Line breaks and runs of whitespace collapse into one space; leading and trailing whitespace doesn't count
        assertEquals(10, MemoryStore.storedLength("  用户住在\n浦东   张江 "))
        // 200 characters plus extra leading and trailing whitespace: shows 200, can be saved
        assertEquals(200, MemoryStore.storedLength("  " + "字".repeat(200) + "  \n"))
        // Really 201 characters: shows 201, cannot be saved
        assertEquals(201, MemoryStore.storedLength("字".repeat(201)))
        val s = store()
        assertTrue(s.add(MemoryKind.fact, "  " + "字".repeat(200) + "  \n", emptyList(), said).isSuccess)
        assertEquals("too_long", rejectCode(s.add(MemoryKind.fact, "字".repeat(201), emptyList(), said)))
    }

    @Test fun replacesNotSetWhenContentUnchanged() {
        val s = store()
        val a = s.add(MemoryKind.fact, "用户住在浦东", emptyList(), said).getOrThrow()
        assertNull(s.update(a.item.id, "用户住在浦东", listOf("住址"), null).getOrThrow().item.replaces)
        val moved = s.update(a.item.id, "用户住在张江", null, null).getOrThrow().item
        assertEquals("用户住在浦东", moved.replaces)
        assertEquals("用户住在浦东", s.update(a.item.id, "用户住在张江", listOf("家"), null).getOrThrow().item.replaces)
    }

    @Test fun undoTokenKeptWhenPersistFails() {
        val p = FakePersistence()
        val s = store(p)
        val a = s.add(MemoryKind.fact, "甲", emptyList(), said).getOrThrow()
        p.failNext = true
        assertTrue(runCatching { s.undo(a.undoToken) }.isFailure)
        assertEquals(1, s.items.value.size)
        assertTrue(s.undo(a.undoToken))
        assertTrue(s.items.value.isEmpty())
    }

    @Test fun duplicateIdsNeverAddUpdateOrDelete() {
        val first = MemoryItem("same", MemoryKind.fact, "甲", emptyList(), said, MemoryStatus.active, createdAt = 0, updatedAt = 0)
        val second = first.copy(content = "乙")
        val p = FakePersistence(listOf(first, second))
        val s = MemoryStore(p, clock = { now }, ids = { "same" })
        assertEquals("duplicate_id", rejectCode(s.add(MemoryKind.fact, "丙", emptyList(), said)))
        assertEquals("duplicate_id", rejectCode(s.update("same", "改过的", null, said)))
        assertEquals("duplicate_id", rejectCode(s.forget("same")))
        assertEquals(listOf("甲", "乙"), s.items.value.map { it.content })
        assertEquals(0, p.saves)
    }
}
