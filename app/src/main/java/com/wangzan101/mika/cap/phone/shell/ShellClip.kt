// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.shell

/**
 * Logic for swapping out and restoring the clipboard; does not touch the system clipboard, so it is easy to unit test.
 * Reading the clipboard may be silently blocked by the system: the content read is empty, but "has content" and "content description" say there is some. Then "it was empty"
 * and "it has content that can't be seen" can't be told apart, so it always counts as unreadable and must never be treated as empty and cleared or overwritten.
 */
internal object ShellClip {
    enum class Read {
        /** Really empty (content, has-content and description all say there is none). */
        Empty,
        /** Content was read. */
        Has,
        /** Has content but it can't be read. */
        Unreadable,
    }

    fun read(clipPresent: Boolean, hasPrimaryClip: Boolean, descriptionPresent: Boolean): Read = when {
        clipPresent -> Read.Has
        hasPrimaryClip || descriptionPresent -> Read.Unreadable
        else -> Read.Empty
    }

    /** The clipboard's state at this moment, before restoring. */
    enum class Now { Ours, Empty, Other, Unreadable }

    enum class Restore {
        /** Put the user's original content back. */
        PutBack,
        /** It was empty to begin with; clear Mika's content. */
        Clear,
        /** Leave it: the user copied something else in the meantime, or it can't be read right now. */
        Leave,
    }

    /**
     * [priorEmpty] true means what was read before swapping out really was empty (when it can't be read, nothing is swapped out at all).
     * If the clipboard was cleared by someone else (for example the system's timed auto-clear) and it originally had content, put it back too: an empty clipboard is not something the user newly copied,
     * so putting it back won't overwrite the user's content; not putting it back would lose what the user had.
     */
    fun restore(priorEmpty: Boolean, now: Now): Restore = when (now) {
        Now.Ours -> if (priorEmpty) Restore.Clear else Restore.PutBack
        Now.Empty -> if (priorEmpty) Restore.Leave else Restore.PutBack
        Now.Other, Now.Unreadable -> Restore.Leave
    }
}
