// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.general

import com.wangzan101.mika.core.tool.AgentTool

/** General tools (not tied to any screen): wait, look back, ask the user, confirm, hand to the user, handle an obstacle, end when it didn't get done, search and read knowledge and skills, write a skill at the user's request, memory, read the record of earlier turns of this conversation. In the order sent to the model. */
internal object GeneralGroup {
    val tools: List<AgentTool> = listOf(
        Wait, ViewPastScreens, ViewUserScreen, AskUser, RequestConfirmation, HandToUser, HandleObstacle, EndNotDone,
        KnowledgeSearch, KnowledgeRead, SkillSearch, SkillRead, SkillSave, SkillImportTool, MemorySearch, MemorySave, MemoryEdit, ProfileEdit, HistoryRead, NoticesRead, WebSearchTool, WebFetchTool, ScheduleTask, SpawnAgent,
        TaskMemorySearch, TaskMemoryTimeline, TaskMemoryStepRead,
        com.wangzan101.mika.core.self.SettingsList, com.wangzan101.mika.core.self.SettingsSet,
    ) + com.wangzan101.mika.core.self.SelfGroup.tools
}
