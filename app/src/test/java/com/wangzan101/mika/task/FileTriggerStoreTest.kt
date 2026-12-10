// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.trigger.ConditionNotify
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerSource
import com.wangzan101.mika.core.trigger.TriggerWindowState
import com.wangzan101.mika.core.trigger.TriggerSnapshot
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTriggerStoreTest {
    @Test fun failedSidecarWriteKeepsPreviousScheduleInMemoryAndOnDisk() {
        assertInterruptedEditKeepsPreviousSchedule("triggers.json.conditions.tmp")
    }

    @Test fun failedPrimaryWriteKeepsPreviousScheduleInMemoryAndOnDisk() {
        assertInterruptedEditKeepsPreviousSchedule("triggers.json.tmp")
    }

    private fun assertInterruptedEditKeepsPreviousSchedule(blockedWrite: String) {
        val dir = Files.createTempDirectory("trigger-interrupted-edit").toFile()
        val file = File(dir, "triggers.json")
        val original = TriggerDefinition("multi", "thread", "remind", 1_000,
            calendarTime = "08:00", calendarZone = "UTC", calendarTimes = listOf("08:00", "12:30"))
        val edited = original.copy(nextAtMs = 2_000, calendarTimes = listOf("08:00", "20:00"))
        val store = FileTriggerStore(file)
        store.upsert(original)
        val blocker = File(dir, blockedWrite)
        assertTrue(blocker.mkdir())

        assertThrows(IOException::class.java) { store.edit(edited) }
        assertEquals(original, FileTriggerStore(file).get(original.id))
        assertEquals(original, store.get(original.id))

        assertTrue(blocker.delete())
        assertTrue(store.edit(edited))
        assertEquals(edited, FileTriggerStore(file).get(original.id))
    }

    @Test fun changingOnlyAnAdditionalClockCommitsWithIdenticalPrimaryContents() {
        val file = Files.createTempDirectory("trigger-times").resolve("triggers.json").toFile()
        val store = FileTriggerStore(file)
        val original = TriggerDefinition("multi", "thread", "remind", 1_000,
            calendarTime = "08:00", calendarZone = "UTC", calendarTimes = listOf("08:00", "12:30"))
        store.upsert(original)
        val primary = file.readText()
        val edited = original.copy(calendarTimes = listOf("08:00", "20:00"))

        assertTrue(store.edit(edited))
        assertEquals(primary, file.readText())
        assertEquals(edited, FileTriggerStore(file).get(original.id))
    }

    @Test fun multipleClocksSurviveClaimsAndReopenWithoutChangingLegacySchema() {
        val file = Files.createTempDirectory("trigger-times").resolve("triggers.json").toFile()
        val now = java.time.Instant.parse("2026-11-10T00:00:00Z").toEpochMilli()
        val store = FileTriggerStore(file)
        store.upsert(TriggerDefinition("multi", "thread", "remind", now,
            reminderText = "break", calendarTime = "08:00", calendarZone = "Asia/Shanghai",
            calendarTimes = listOf("08:00", "12:30", "20:00")))
        store.claimDue(now)
        val restored = FileTriggerStore(file)
        assertEquals(listOf("08:00", "12:30", "20:00"), restored.get("multi")!!.calendarClocks())
        assertEquals(java.time.Instant.parse("2026-11-10T04:30:00Z").toEpochMilli(), restored.get("multi")!!.nextAtMs)
        assertEquals(1, restored.windows().size)
        assertEquals(false, file.readText().contains("calendarTimes"))
        assertEquals("08:00", Json.decodeFromString<TriggerSnapshot>(file.readText()).triggers.single().calendarTime)
    }

    @Test fun invalidOrStaleClockExtensionFallsBackToTheLegacyClock() {
        val file = Files.createTempDirectory("trigger-times").resolve("triggers.json").toFile()
        FileTriggerStore(file).upsert(TriggerDefinition("multi", "thread", "check", 1000,
            calendarTime = "08:00", calendarZone = "UTC", calendarTimes = listOf("08:00", "20:00")))
        val sidecar = File(file.parentFile, file.name + ".conditions")
        sidecar.writeText("""{"states":{"multi":{"calendarTimes":["08:00","20:00"]}}}""")
        assertEquals(listOf("08:00", "20:00"), FileTriggerStore(file).get("multi")!!.calendarClocks())
        sidecar.writeText("""{"states":{"multi":{"calendarTimes":["08:00","bad"]}}}""")
        assertEquals(listOf("08:00"), FileTriggerStore(file).get("multi")!!.calendarClocks())
        assertEquals(emptyList<File>(), file.corruptCopies())
        sidecar.writeText("""{"states":{"multi":{"calendarTimes":["09:00","20:00"]}}}""")
        assertEquals(listOf("08:00"), FileTriggerStore(file).get("multi")!!.calendarClocks())
    }

    @Test fun claimAndLedgerSurviveStoreReopen() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        val first = FileTriggerStore(file)
        first.upsert(TriggerDefinition("hourly", "thread", "check", 1_000, 1_000))
        first.claimDue(3_100)
        val restored = FileTriggerStore(file)
        assertEquals(4_000L, restored.get("hourly")!!.nextAtMs)
        assertEquals(2L, restored.windows().single().missedIntervals)
        assertEquals(TriggerWindowState.Claimed, restored.windows().single().state)
        assertEquals(emptyList<Any>(), restored.claimDue(3_100))
    }

    @Test fun reminderAndCalendarSettingsSurviveStoreReopen() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        FileTriggerStore(file).upsert(TriggerDefinition("daily", "thread", "remind", 1_000,
            reminderText = "该喝水了", calendarTime = "09:00", calendarZone = "Asia/Shanghai",
            calendarDays = listOf(1, 5)))
        val restored = FileTriggerStore(file).get("daily")!!
        assertEquals("该喝水了", restored.reminderText)
        assertEquals("09:00", restored.calendarTime)
        assertEquals(listOf(1, 5), restored.calendarDays)
    }

    @Test fun conditionStateSurvivesStoreReopen() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        FileTriggerStore(file).upsert(TriggerDefinition("price", "thread", "告诉我", 1_000, conditionGoal = "降价超过 50",
            notifyWhen = ConditionNotify.EachTimeMet, cooldownMs = 60_000, lastValue = "¥680",
            baselineValue = "¥700", baselineAtMs = 10, lastFiredAtMs = 10))
        val restored = FileTriggerStore(file).get("price")!!
        assertEquals(ConditionNotify.EachTimeMet, restored.notifyWhen)
        assertEquals(60_000L, restored.cooldownMs)
        assertEquals("¥680", restored.lastValue)
        assertEquals("¥700", restored.baselineValue)
        assertEquals(10L, restored.baselineAtMs)
        assertEquals(10L, restored.lastFiredAtMs)
    }

    // The source belongs to the extended state: it is stored in the sidecar, not the main file, so the old version's strict decoding can still read the whole plan file.
    @Test fun preauthorizedCallNumberSurvivesReopenWithoutEnteringTheMainFile() {
        val file = Files.createTempDirectory("trigger-preauth").resolve("triggers.json").toFile()
        FileTriggerStore(file).upsert(TriggerDefinition("call", "thread", "打电话", 1_000, preauthorizedCallNumber = "+12025550123"))

        assertEquals("+12025550123", FileTriggerStore(file).get("call")!!.preauthorizedCallNumber)
        assertEquals(false, file.readText().contains("preauthorized"))
        Json.decodeFromString<TriggerSnapshot>(file.readText())
    }

    @Test fun sourceSurvivesStoreReopenWithoutEnteringTheMainFile() {
        val file = Files.createTempDirectory("trigger-source").resolve("triggers.json").toFile()
        val store = FileTriggerStore(file)
        store.upsert(TriggerDefinition("ext", "thread", "检查", 1_000, source = TriggerSource.External))
        store.upsert(TriggerDefinition("mine", "thread", "提醒", 2_000, reminderText = "喝水", source = TriggerSource.User))

        val restored = FileTriggerStore(file)
        assertEquals(TriggerSource.External, restored.get("ext")!!.source)
        assertEquals(TriggerSource.User, restored.get("mine")!!.source)

        assertEquals(false, file.readText().contains("source"))
        Json.decodeFromString<TriggerSnapshot>(file.readText())
    }

    // A plan file saved before the upgrade lacks the new fields: it loads as usual, using the default values
    @Test fun planFileFromBeforeConditionStateStillLoads() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        file.writeText("""{"triggers":[{"id":"old","threadId":"thread","goal":"告诉我","nextAtMs":1000,"conditionGoal":"下雨","lastConditionMet":true}],"windows":[]}""")
        val restored = FileTriggerStore(file).get("old")!!
        assertEquals(true, restored.lastConditionMet)
        assertEquals(ConditionNotify.BecomesMet, restored.notifyWhen)
        assertEquals(null, restored.baselineValue)
        assertEquals(emptyList<File>(), file.corruptCopies())
    }

    @Test fun oldReaderCanStillReadEveryPlanAfterConditionStateIsSaved() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        val store = FileTriggerStore(file)
        store.upsert(TriggerDefinition("fixed", "thread", "提醒", 1_000, reminderText = "喝水"))
        store.upsert(TriggerDefinition("price", "thread", "告诉我", 2_000, conditionGoal = "降价",
            notifyWhen = ConditionNotify.EachTimeMet, cooldownMs = 60_000, baselineValue = "¥700"))

        // Read the main file with the same strict decoding as the old version; extended fields must live only in the sidecar, so the old version can't wipe all plans.
        val oldSchema = Json.decodeFromString<TriggerSnapshot>(file.readText())
        assertEquals(setOf("fixed", "price"), oldSchema.triggers.map { it.id }.toSet())
        assertEquals(false, file.readText().contains("baselineValue"))
        assertEquals(ConditionNotify.EachTimeMet, FileTriggerStore(file).get("price")!!.notifyWhen)
    }

    @Test fun executionWindowsSurviveEditsAndReopenWithoutChangingLegacySchema() {
        val file = Files.createTempDirectory("trigger-window").resolve("triggers.json").toFile()
        val store = FileTriggerStore(file)
        val original = TriggerDefinition("windowed", "thread", "check", 1_000)
        store.upsert(original)
        val primary = file.readText()
        val edited = original.copy(
            executionWindowZone = "Asia/Shanghai",
            executionWindows = listOf(com.wangzan101.mika.core.trigger.ExecutionWindow(22 * 60, 2 * 60)),
        )

        assertTrue(store.edit(edited))
        assertEquals(primary, file.readText())
        assertEquals(edited, FileTriggerStore(file).get(original.id))
        assertEquals(false, file.readText().contains("executionWindow"))
        Json.decodeFromString<TriggerSnapshot>(file.readText())
    }

    /**
     * 한국향 포크: 원본의 「할인 시간대」 선택으로 저장된 예약은 그 선택이 없어졌으므로, 읽을 때 시간대 제한이 없는 예약이 된다.
     * 사용자가 직접 정한 창은 그대로 읽힌다.
     */
    @Test fun plansSavedWithTheRetiredOffPeakChoiceLoadWithoutAWindow() {
        val file = Files.createTempDirectory("trigger-window").resolve("triggers.json").toFile()
        val store = FileTriggerStore(file)
        fun window(start: Int, end: Int, days: List<Int> = emptyList()) = com.wangzan101.mika.core.trigger.ExecutionWindow(start, end, days)
        val retired = listOf(
            window(0, 60, listOf(1, 2, 3, 4, 5)), window(4 * 60, 6 * 60, listOf(1, 2, 3, 4, 5)),
            window(10 * 60, 24 * 60, listOf(1, 2, 3, 4, 5)), window(0, 24 * 60, listOf(6, 7)),
        )
        val offPeak = TriggerDefinition("off-peak", "thread", "check", 1_000, executionWindowZone = "UTC", executionWindows = retired)
        val custom = TriggerDefinition("custom", "thread", "check", 1_000, executionWindowZone = "UTC", executionWindows = listOf(window(60, 4 * 60)))
        store.upsert(offPeak)
        store.upsert(custom)

        val reopened = FileTriggerStore(file)
        assertEquals(offPeak.copy(executionWindowZone = null, executionWindows = emptyList()), reopened.get("off-peak"))
        assertEquals(custom, reopened.get("custom"))
        assertEquals(emptyList<File>(), file.corruptCopies())
    }

    @Test fun damagedExecutionWindowExtensionDoesNotDamageMainPlans() {
        val file = Files.createTempDirectory("trigger-window").resolve("triggers.json").toFile()
        FileTriggerStore(file).upsert(TriggerDefinition("windowed", "thread", "check", 1_000))
        val sidecar = File(file.parentFile, file.name + ".conditions")
        sidecar.writeText("""{"states":{"windowed":{"executionWindowZone":"not/a zone","executionWindows":[{"startMinute":1320,"endMinute":120,"days":[]}]}}}""")

        val restored = FileTriggerStore(file).get("windowed")!!
        assertEquals("windowed", restored.id)
        assertTrue(restored.executionWindows.isEmpty())
        assertEquals(emptyList<File>(), file.corruptCopies())
    }

    @Test fun damagedConditionSidecarDoesNotDamageMainPlans() {
        val file = Files.createTempDirectory("trigger-test").resolve("triggers.json").toFile()
        FileTriggerStore(file).upsert(TriggerDefinition("fixed", "thread", "提醒", 1_000, reminderText = "喝水"))
        val sidecar = File(file.parentFile, file.name + ".conditions")
        sidecar.writeText("not json")

        val restored = FileTriggerStore(file)
        assertEquals("fixed", restored.all().single().id)
        assertEquals(1, sidecar.corruptCopies().size)
        assertEquals(emptyList<File>(), file.corruptCopies())
    }
    @Test fun miniAppFeedFieldsRoundTripThroughTheSidecarOnly() {
        val file = Files.createTempDirectory("trigger-miniapp").resolve("triggers.json").toFile()
        val plan = TriggerDefinition("feed-1", "conv", "看现价", 1_000, intervalMs = 3_600_000,
            source = TriggerSource.User, miniappId = "price-8c21", miniappFeed = "daily")
        FileTriggerStore(file).upsert(plan)

        assertEquals(plan, FileTriggerStore(file).get("feed-1"))
        // The main file carries no new fields: old versions (which can't read the whole file when a key is unknown) can still read it
        assertEquals(false, file.readText().contains("miniapp"))
        assertEquals(null, Json.decodeFromString<TriggerSnapshot>(file.readText()).triggers.single().miniappId)
    }

    @Test fun plansWrittenBeforeMiniAppsStillLoad() {
        val file = Files.createTempDirectory("trigger-old").resolve("triggers.json").toFile()
        // Written by an old version: the main file plus an extended state without the mini app field
        val old = TriggerDefinition("plain", "conv", "提醒", 1_000, reminderText = "喝水")
        file.writeText(Json.encodeToString(TriggerSnapshot.serializer(), TriggerSnapshot(listOf(old), emptyList())))
        File(file.parentFile, file.name + ".conditions").writeText("""{"states":{"plain":{"source":"User"}}}""")

        val restored = FileTriggerStore(file).get("plain")!!
        assertEquals(old.copy(source = TriggerSource.User), restored)
        assertEquals(null, restored.miniappId)
        assertEquals(null, restored.miniappFeed)
    }

    @Test fun channelOriginRoundTripsThroughTheSidecarOnly() {
        val file = Files.createTempDirectory("trigger-channel").resolve("triggers.json").toFile()
        val plan = TriggerDefinition("ch-1", "telegram-t", "每天早上报天气", 1_000, intervalMs = 86_400_000,
            channelPeer = com.wangzan101.mika.core.run.ChannelPeer("telegram", "42", "telegram-t"))
        FileTriggerStore(file).upsert(plan)

        assertEquals(plan, FileTriggerStore(file).get("ch-1"))
        assertEquals(false, file.readText().contains("telegram\""))
        assertEquals(null, Json.decodeFromString<TriggerSnapshot>(file.readText()).triggers.single().channelPeer)
    }

    @Test fun aPlanMadeInAGroupKeepsWhoItIsForButNotTheMessageItWasMadeFrom() {
        // The party that created the plan in a group carries the reply position of that message; when the plan is saved (created, edited) only who it is gets recorded, and later runs no longer go back under that message
        val file = Files.createTempDirectory("trigger-channel-reply").resolve("triggers.json").toFile()
        val peer = com.wangzan101.mika.core.run.ChannelPeer("slack", "U1", "slack-group_C1_U1", group = "C1", replyReference = "123.1")
        val plan = TriggerDefinition("ch-2", peer.threadId, "每天早上报天气", 1_000, intervalMs = 86_400_000, channelPeer = peer)
        val store = FileTriggerStore(file)
        store.upsert(plan)
        assertEquals(peer.withoutReplyReference(), store.get("ch-2")!!.channelPeer)
        assertTrue(store.edit(plan.copy(goal = "每天早上报天气和空气")))
        assertEquals(peer.withoutReplyReference(), FileTriggerStore(file).get("ch-2")!!.channelPeer)
    }
}
