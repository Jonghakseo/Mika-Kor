// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.calls.ui

import android.media.MediaPlayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.MikaButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Recording actions in call history (#820); wired up by the settings page from [com.wangzan101.mika.calls.CallRecordings]. */
internal class CallRecordingAccess(
    val exists: (String) -> Boolean,
    /** Decrypts to a temporary WAV in the cache directory; deleted after playback. */
    val open: (String, File) -> File?,
    val delete: suspend (String) -> Unit,
)

/** Play / stop and delete the recording. Playback first decrypts to the cache directory; the temporary file is deleted on stop or when leaving the page. */
@Composable
internal fun CallRecordingPlayer(id: String, access: CallRecordingAccess) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var present by remember(id) { mutableStateOf(access.exists(id)) }
    var player by remember(id) { mutableStateOf<MediaPlayer?>(null) }
    var loading by remember(id) { mutableStateOf(false) }
    val temp = remember(id) { File(context.cacheDir, "call-recording-play.wav") }
    fun stop() {
        player?.runCatching { stop(); release() }
        player = null
        temp.delete()
    }
    DisposableEffect(id) { onDispose { stop() } }
    if (!present) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        MikaButton(
            text = stringResource(if (player != null) R.string.calls_recording_stop else R.string.calls_recording_play),
            onClick = {
                if (player != null) stop()
                else if (!loading) scope.launch {
                    loading = true
                    val file = withContext(Dispatchers.IO) { runCatching { access.open(id, temp) }.getOrNull() }
                    loading = false
                    if (file == null) { present = access.exists(id); return@launch }
                    player = runCatching {
                        MediaPlayer().apply {
                            setDataSource(file.path)
                            setOnCompletionListener { stop() }
                            prepare()
                            start()
                        }
                    }.getOrNull()
                    if (player == null) temp.delete()
                }
            },
            enabled = !loading,
            kind = ButtonKind.Tonal,
            size = ButtonSize.Small,
            modifier = Modifier.weight(1f).testTag("call-record-recording-play"),
        )
        MikaButton(
            text = stringResource(R.string.calls_recording_delete),
            onClick = {
                stop()
                scope.launch { access.delete(id); present = false }
            },
            kind = ButtonKind.Text,
            size = ButtonSize.Small,
            modifier = Modifier.weight(1f).testTag("call-record-recording-delete"),
        )
    }
}
