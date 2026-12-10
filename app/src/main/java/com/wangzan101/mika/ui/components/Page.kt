// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.ui.components

import com.wangzan101.mika.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaSpace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Skeleton of a subpage: page background + top bar with back + one column of scrollable content (with [MikaSpace.Page] on both sides, clear of the navigation bar).
 * Put [GroupLabel] / [GroupCard] / [FooterNote] directly in the content.
 * When [scrollState] is not given, the one remembered in this page's own composition is used, and it is lost as soon as the page leaves composition; pages that are switched in one place and must stay where they were when you come back
 * get it passed in by the side that switches pages, through [PageScrolls].
 */
@Composable
fun PageScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    scrollState: ScrollState? = null,
    viewportModifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = scrollState ?: rememberScrollState()
    // When re-entering composition with a position (switching back to the page), content that appears a frame late in the first frame's layout (rows and cards that grow only after data is read) does not take space yet,
    // so the scroll limit is too small and the carried position gets truncated: wait for the limit to grow back and, if nobody has scrolled in the meantime, put the original position back.
    // The carried-in position must be read in composition: the LaunchedEffect coroutine runs only after dispatch, and by then the first frame's layout may already have truncated it
    val wanted = remember(scroll) { scroll.value }
    val placed = remember(scroll) { CompletableDeferred<Unit>() }
    if (scrollState != null) LaunchedEffect(scroll) {
        placed.await()
        val clippedTo = scroll.value
        if (wanted > clippedTo && clippedTo == scroll.maxValue) {
            withTimeoutOrNull(CLIPPED_RESTORE_MS) { snapshotFlow { scroll.maxValue }.first { it >= wanted } }
            if (scroll.value == clippedTo && scroll.maxValue >= wanted) scroll.scrollTo(wanted)
        }
    }
    PageBackground(modifier) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title, MikaIcons.Back, onBack, stringResource(R.string.back))
            Column(
                Modifier.weight(1f).fillMaxWidth().then(viewportModifier)
                    .onPlaced { placed.complete(Unit) }
                    .verticalScroll(scroll)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = MikaSpace.Page),
            ) {
                Spacer(Modifier.height(MikaSpace.S4))
                content()
                Spacer(Modifier.height(MikaSpace.S24))
            }
        }
    }
}

/** After the first frame truncates the carried position, wait at most this long for the late content to appear; beyond that, assume the content really got shorter. */
private const val CLIPPED_RESTORE_MS = 500L

/**
 * Scroll positions remembered per page, for [PageScaffold] pages that are switched in one place: when switching to another page the current page leaves composition,
 * the position remembered by its own [rememberScrollState] is lost with it, and switching back lands at the top. The positions live in the one that switches pages
 * (which stays in composition while pages are switched); each page takes its own through [of] and hands it to [PageScaffold]'s `scrollState`;
 * when the page is recreated (UI language change, restore after the process was reclaimed) they come back through [Saver]. Saved positions are keyed by enum name, so pages switched in one place must be in the same enum.
 */
class PageScrolls(saved: Map<String, Any?> = emptyMap()) {
    /** Positions each page saved before recreation, applied when that page is first fetched. */
    private val pending = saved.mapValues { (_, position) -> (position as? Number)?.toInt() ?: 0 }.toMutableMap()
    private val states = HashMap<Enum<*>, ScrollState>()

    /** Scroll state of the page [page], created on first fetch. */
    fun of(page: Enum<*>): ScrollState = states.getOrPut(page) {
        ScrollState(0).also { it.dispatchRawDelta((pending.remove(page.name) ?: 0).toFloat()) }
    }

    companion object {
        val Saver: Saver<PageScrolls, Any> = mapSaver(
            save = { scrolls -> scrolls.states.mapKeys { (page, _) -> page.name }.mapValues { (_, state) -> state.value } },
            restore = { PageScrolls(it) },
        )
    }
}
