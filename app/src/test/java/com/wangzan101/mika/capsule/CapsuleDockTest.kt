// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.capsule

import com.wangzan101.mika.cap.phone.a11y.OverlayArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CapsuleDockTest {
    // 1000x2000 screen, status bar 80, bottom gesture bar 40; the visible capsule is 30 from the side, 20 from top and bottom, shadow margin 10
    private val area = DockArea.of(OverlayArea(1000, 2000, insetTop = 80, insetBottom = 40), margin = 30, gap = 20, room = 10)

    @Test fun areaAvoidsBarsAndKeepsMargins() {
        assertEquals(DockArea(1000, left = 20, top = 90, right = 980, bottom = 1950, edgeLeft = -10, edgeRight = 1010), area)
    }

    @Test fun fractionAndYRoundTrip() {
        assertEquals(90, CapsuleDocking.y(0f, area, 100))
        assertEquals(1850, CapsuleDocking.y(1f, area, 100))
        assertEquals(970, CapsuleDocking.y(0.5f, area, 100))
        assertEquals(0.5f, CapsuleDocking.fraction(970, area, 100), 0.001f)
        // Out-of-range values are clamped
        assertEquals(0f, CapsuleDocking.fraction(-500, area, 100))
        assertEquals(1f, CapsuleDocking.fraction(5000, area, 100))
        assertEquals(90, CapsuleDocking.y(-3f, area, 100))
    }

    @Test fun sameFractionAfterRotation() {
        val landscape = DockArea.of(OverlayArea(2000, 1000, insetLeft = 80, insetTop = 40), margin = 30, gap = 20, room = 10)
        val f = CapsuleDocking.fraction(CapsuleDocking.y(0.25f, area, 100), area, 100)
        val y = CapsuleDocking.y(f, landscape, 100)
        // Landscape: top 50, bottom 990, a quarter of the 840 range
        assertEquals(50 + 210, y)
        // Notch on the left: keep clear of it when docked on the left
        assertEquals(100, CapsuleDocking.dockedX(DockSide.Left, landscape, 200))
        assertEquals(1780, CapsuleDocking.dockedX(DockSide.Right, landscape, 200))
    }

    @Test fun tallerWindowMovesUpToFit() {
        // A card 600 high does not fit going down from the capsule's height
        assertEquals(1950 - 600, CapsuleDocking.fitY(CapsuleDocking.y(1f, area, 100), area, 600))
        assertEquals(500, CapsuleDocking.fitY(500, area, 600))
        // Taller than the whole range: stick to the top
        assertEquals(90, CapsuleDocking.fitY(500, area, 5000))
    }

    @Test fun dragStopsAtTheScreenEdge() {
        assertEquals(-10, CapsuleDocking.dragX(-300, area, 200))
        assertEquals(1010 - 200, CapsuleDocking.dragX(5000, area, 200))
        assertEquals(400, CapsuleDocking.dragX(400, area, 200))
    }

    @Test fun tuckedBallStartsAtThePhysicalEdge() {
        // A ball dragged out of the half circle sits against the real edge (visible from 0, up to 1000), and follows the finger from there
        assertEquals(-10, CapsuleDocking.tuckedX(DockSide.Left, area, 56))
        assertEquals(1010 - 56, CapsuleDocking.tuckedX(DockSide.Right, area, 56))
        assertEquals(-10, CapsuleDocking.dragX(CapsuleDocking.tuckedX(DockSide.Left, area, 56) - 400, area, 56))
        assertEquals(1010 - 56, CapsuleDocking.dragX(CapsuleDocking.tuckedX(DockSide.Right, area, 56) + 400, area, 56))
    }

    @Test fun releaseSnapsToTheNearestSide() {
        assertEquals(CapsuleDock(DockSide.Left, 0f), CapsuleDocking.release(250, 90, 200, 100, area))
        assertEquals(DockSide.Right, CapsuleDocking.release(450, 500, 200, 100, area).side)
        assertEquals(DockSide.Left, CapsuleDocking.release(380, 500, 200, 100, area).side)
        assertEquals(20, CapsuleDocking.dockedX(DockSide.Left, area, 200))
        assertEquals(780, CapsuleDocking.dockedX(DockSide.Right, area, 200))
        // With the notch on the left, the clearance differs on the two sides: 100 on the left, 20 on the right
        val lopsided = DockArea.of(OverlayArea(2000, 1000, insetLeft = 80, insetTop = 40), margin = 30, gap = 20, room = 10)
        assertEquals(100, CapsuleDocking.edgeOffset(DockSide.Left, lopsided))
        assertEquals(20, CapsuleDocking.edgeOffset(DockSide.Right, lopsided))
    }

    @Test fun keyboardPushesTheRangeUp() {
        // Keyboard top at 1200: the visible part stays 20 from it
        val up = area.above(1200, gap = 20, room = 10)
        assertEquals(1190, up.bottom)
        assertEquals(1190 - 600, CapsuleDocking.fitY(CapsuleDocking.y(1f, area, 100), up, 600))
        assertEquals(area, area.above(null, 20, 10))
        // Keyboard taller than the usable range: does not go past the top
        assertEquals(area.top, area.above(10, 20, 10).bottom)
    }

    @Test fun keyboardDragSavesTheReleaseHeightInTheFullArea() {
        val up = area.above(1200, gap = 20, room = 10)
        val releaseY = 900
        val dock = CapsuleDocking.release(450, releaseY, 200, 100, up, fractionArea = area)

        // The release fraction is recorded against the full area; after the edge-snap animation, place still restores the release height, and the same for a direct place without animation
        assertEquals((releaseY - area.top) / (area.bottom - area.top - 100).toFloat(), dock.fraction, 0.0001f)
        assertEquals(releaseY, CapsuleDocking.y(dock.fraction, area, 100))
        assertEquals(releaseY, CapsuleDocking.fitY(CapsuleDocking.y(dock.fraction, area, 100), up, 100))
        // Returns to this height after the keyboard is hidden
        assertEquals(releaseY, CapsuleDocking.fitY(CapsuleDocking.y(dock.fraction, area, 100), area, 100))

        // Rotation still uses the same full-area fraction, then clamps to the keyboard range of the new orientation
        val landscape = DockArea.of(OverlayArea(2000, 1000, insetLeft = 80, insetTop = 40), margin = 30, gap = 20, room = 10)
        val landscapeUp = landscape.above(600, gap = 20, room = 10)
        val rotatedY = CapsuleDocking.y(dock.fraction, landscape, 100)
        assertEquals(rotatedY, CapsuleDocking.fitY(rotatedY, landscapeUp, 100))
    }

    @Test fun cardKeepsTheTallestImeOfThisRound() {
        val jump = 300
        // Keyboard shows: top at 1200, record it
        assertEquals(1200, CapsuleDocking.tallestImeTop(null, 1200, jump))
        // Pinyin typing adds a row of candidates (keyboard taller, top at 1120): follow at once, so the card does not stay behind the keyboard
        assertEquals(1120, CapsuleDocking.tallestImeTop(1200, 1120, jump))
        // The candidate row goes away (top back to 1200): only one row shorter, do not follow
        assertEquals(1120, CapsuleDocking.tallestImeTop(1120, 1200, jump))
        // Switching to another keyboard that is a bit higher (shorter by less than one threshold): do not follow either
        assertEquals(1120, CapsuleDocking.tallestImeTop(1120, 1400, jump))
        // A big drop at once, like switching to the emoji panel and back: follow, the card goes back
        assertEquals(1500, CapsuleDocking.tallestImeTop(1120, 1500, jump))
        // Hidden: clear it, record again at the next show
        assertNull(CapsuleDocking.tallestImeTop(1500, null, jump))
    }

    // ---------- Card ----------

    /** Window height of the tallest card (1160 visible) including the top and bottom shadow margins. */
    private val full = 1160 + 20

    @Test fun cardCapIsAShareOfTheScreen() {
        // 2000-high screen: at most 58%, used when it fits (conversation cards are exactly this tall, task cards at most this tall)
        assertEquals(1160, CardDocking.maxHeight(2000, area, room = 10))
        // Keyboard shows (top 1200): shrink to above it, the middle part gets shorter
        val up = area.above(1200, gap = 20, room = 10)
        assertEquals(1190 - 90 - 20, CardDocking.maxHeight(2000, up, room = 10))
        // Landscape: computed from the landscape height
        val landscape = DockArea.of(OverlayArea(2000, 1000, insetLeft = 80, insetTop = 40), margin = 30, gap = 20, room = 10)
        assertEquals(580, CardDocking.maxHeight(1000, landscape, room = 10))
    }

    @Test fun cardTopFollowsItsFraction() {
        // The top is placed proportionally between 90..(1950 - tallest card): tallest card centered, at the top, at the bottom
        assertEquals(90 + 340, CardDocking.y(0.5f, area, area, full, full))
        assertEquals(90, CardDocking.y(0f, area, area, full, full))
        assertEquals(1950 - full, CardDocking.y(1f, area, area, full, full))
        // Same fraction after rotation
        val landscape = DockArea.of(OverlayArea(2000, 1000, insetLeft = 80, insetTop = 40), margin = 30, gap = 20, room = 10)
        assertEquals(50 + 170, CardDocking.y(0.5f, landscape, landscape, 600, 600))
    }

    @Test fun shorterTaskCardSharesTheTopWithTheChatCard() {
        // A task card only 500 high from its content: its top matches a conversation card at the same fraction, just shorter at the bottom
        for (f in listOf(0f, 0.3f, 0.5f, 1f)) {
            assertEquals(CardDocking.y(f, area, area, full, full), CardDocking.y(f, area, area, full, 500))
        }
        // A fraction recorded earlier for the fixed-height card is read as the top fraction: the conversation card goes back to where it was
        assertEquals(CapsuleDocking.y(0.7f, area, full), CardDocking.y(0.7f, area, area, full, full))
    }

    @Test fun switchingCardsKeepsTheTopAndShiftsUpOnlyWhenItOverflows() {
        val top = CardDocking.y(1f, area, area, full, 500)
        // Task card switched to a conversation card: it fits, so the top stays and it grows downward
        assertEquals(top, CardDocking.y(1f, area, area, full, full))
        // Keyboard shows (top 1200): a short card that fits does not move; the conversation card (shrunk to 1100 + shadow margins) moves up just enough to fit
        val up = area.above(1200, gap = 20, room = 10)
        val shortTop = CardDocking.y(0f, area, up, full, 500)
        assertEquals(90, shortTop)
        assertEquals(90 + 204, CardDocking.y(0.3f, area, up, full, 500))
        assertEquals(1190 - 700, CardDocking.y(1f, area, up, full, 700))
        assertEquals(90, CardDocking.y(0.5f, area, up, full, 1100))
    }

    @Test fun cardDragStaysOnScreenAndRemembersTheTopFraction() {
        assertEquals(90, CardDocking.dragY(430, -1000f, area, area, full, full))
        assertEquals(1950 - full, CardDocking.dragY(430, 2000f, area, area, full, full))
        assertEquals(530, CardDocking.dragY(430, 100f, area, area, full, full))
        // A short task card dragged to the bottom: the top stops where a conversation card would also fit, and the recorded fraction stays in range
        assertEquals(1950 - full, CardDocking.dragY(430, 2000f, area, area, full, 500))
        assertEquals(1f, CardDocking.release(1950 - full, area, full))
        assertEquals(0.5f, CardDocking.release(430, area, full), 0.001f)
        // Recorded against the range without keyboard clearance: still in place after the keyboard hides, and the top is the same for other heights
        assertEquals(430, CardDocking.y(CardDocking.release(430, area, full), area, area, full, full))
        assertEquals(430, CardDocking.y(CardDocking.release(430, area, full), area, area, full, 500))
        // Dragging while the keyboard shows: the whole card stays above it
        val up = area.above(1200, gap = 20, room = 10)
        assertEquals(1190 - 500, CardDocking.dragY(430, 2000f, area, up, full, 500))
    }
}
