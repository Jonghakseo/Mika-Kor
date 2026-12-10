// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.web

import com.wangzan101.mika.core.screen.uistate.PageDialog

/** Reply to a page dialog: the browser waits for it before letting the page continue. Each implementation is called only once. */
interface DialogReply {
    /** OK; [text] is used only by input dialogs (prompt). */
    fun accept(text: String?)
    fun dismiss()
}

sealed interface DialogAnswer {
    /** No dialog is waiting for a reply at this moment. */
    data object NoDialog : DialogAnswer
    /** [textIgnored]: text was given, but this dialog is not an input dialog, so the text was not used. */
    data class Answered(val dialog: PageDialog, val accepted: Boolean, val textIgnored: Boolean) : DialogAnswer
}

/**
 * The page dialog waiting for a reply on one tab (alert, confirm, prompt, leave-page confirmation).
 * When a dialog appears it is only recorded, not clicked for the user: while the tab is in the background, or when the model does not handle it in this step, it stays pending and the next screen read still sees it, until [answer] or [close].
 * Recording it holds no thread: on the browser side only this page's scripts are paused; the UI thread runs as usual.
 * A page has only one dialog at a time; if another one does come (some other frame), the old one is answered with cancel and only the new one is kept. Thread-safe.
 */
class PageDialogs {
    private var pending: Pair<PageDialog, DialogReply>? = null

    /** The dialog waiting for a reply at this moment; null if none. */
    val current: PageDialog? @Synchronized get() = pending?.first

    fun open(dialog: PageDialog, reply: DialogReply) {
        val old = synchronized(this) { pending.also { pending = dialog to reply } }
        old?.second?.dismiss()
    }

    /** Reply and clear it; does nothing when no dialog is waiting for a reply. */
    fun answer(accept: Boolean, text: String?): DialogAnswer {
        val (dialog, reply) = synchronized(this) { pending.also { pending = null } } ?: return DialogAnswer.NoDialog
        val prompt = dialog.kind == PageDialog.PROMPT
        if (!accept) reply.dismiss()
        else reply.accept(if (prompt) text ?: dialog.defaultText.orEmpty() else null)
        return DialogAnswer.Answered(dialog, accept, textIgnored = text != null && (!prompt || !accept))
    }

    /** When the tab closes or the page navigates away: answer with cancel, so that the page doesn't stay paused forever. */
    fun close() {
        val old = synchronized(this) { pending.also { pending = null } }
        old?.second?.dismiss()
    }
}
