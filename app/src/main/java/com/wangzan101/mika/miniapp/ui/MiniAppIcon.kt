// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.miniapp.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.miniapp.MiniAppShortcuts
import com.wangzan101.mika.miniapp.MiniApps
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A mini app's icon (shared by the sidebar, the list page and the cards in chat): the current version's icon.png if it has one, otherwise the first character of the name on the accent color.
 * The icon is read in the background and reread when [version] changes (a new version saved).
 */
@Composable
fun MiniAppIcon(id: String, name: String, version: Int, size: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, id, version) {
        value = withContext(Dispatchers.IO) { MiniAppShortcuts.icon(MiniApps.get(context).store, id)?.asImageBitmap() }
    }
    val c = MikaTheme.colors
    val shape = RoundedCornerShape(size * 0.28f)
    Box(modifier.size(size).clip(shape).background(c.accent), contentAlignment = Alignment.Center) {
        val img = image
        if (img != null) Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(MiniAppShortcuts.letter(name), color = c.onAccent, style = TextStyle(fontSize = (size.value * 0.42f).sp))
    }
}

/** Default icon size on the list page and in the sidebar. */
val MiniAppIconSize = 44.dp
