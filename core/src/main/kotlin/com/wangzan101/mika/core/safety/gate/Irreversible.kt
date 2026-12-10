// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.safety.gate

/** Kinds of irreversible operations (shared by the confirmation card, the judgment result and the declaration). */
@Suppress("EnumEntryName")
enum class IrrevAction { send, pay, delete, order, submit, other }

/**
 * What a tool declares as "what to judge irreversibility by": Tap the tapped element or coordinates; FileControl the tapped file control (judged like a tap, but never a point found by vision);
 * Enter the Enter after typing; Key a key press; Swipe a horizontal swipe (swipe to delete); Interact key combos, drags and dropdown selections on web pages.
 */
enum class GateTarget { Tap, FileControl, Enter, Key, Swipe, Interact }
