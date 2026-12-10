// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.task

import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.RunOrigin

/**
 * At start, unlocking is provided for scheduled tasks, authorized remote channel tasks, UI tasks with the local switch on, or computer tasks (MCP) with "Allow remote wake and unlock" on;
 * the matching authorization is still read again when actually unlocking. Subtasks never get unlock authorization.
 *
 * For channel tasks the question is "can this channel unlock": [channelUnlock] returns, by channel id, that channel's judgment after re-checking the peer's authorization,
 * and null when the channel does not support unlocking (or is unknown). Nothing is hard-coded per channel id.
 */
internal fun taskUnlockAuthorization(
    origin: RunOrigin,
    peer: ChannelPeer?,
    localUnlockEnabled: () -> Boolean = { false },
    remoteUnlockEnabled: () -> Boolean = { false },
    channelUnlock: (channelId: String) -> ((ChannelPeer) -> Boolean)?,
): (() -> Boolean)? = when {
    origin == RunOrigin.Trigger -> ({ true })
    origin == RunOrigin.Channel -> peer?.let { p ->
        channelUnlock(p.channelId)?.takeIf { it(p) }?.let { canUnlock -> { canUnlock(p) } }
    }
    origin == RunOrigin.Ui && localUnlockEnabled() -> ({ localUnlockEnabled() })
    // The computer can already unlock with mika_unlock_device under the same switch; a task it hands in unlocks itself the same way when the screen is locked, instead of stopping at "Waiting for unlock"
    origin == RunOrigin.Mcp && remoteUnlockEnabled() -> ({ remoteUnlockEnabled() })
    else -> null
}
