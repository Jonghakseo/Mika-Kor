// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import com.wangzan101.mika.core.model.StreamingTtsModel
import com.wangzan101.mika.core.model.TtsAudioPart
import com.wangzan101.mika.core.model.TtsModel
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.core.model.TtsResponse
import com.wangzan101.mika.i18n.ErrorReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.File

/** Mika's read-aloud state at this moment. */
sealed interface VoicePlayback {
    data object Idle : VoicePlayback
    data object Loading : VoicePlayback
    data object Playing : VoicePlayback
    data class Error(val message: String) : VoicePlayback
}

/**
 * Read aloud on this phone. Streaming PCM data is fed into AudioTrack as it arrives; already synthesized audio is written to a cache file and handed to MediaPlayer.
 * Only one plays at a time, a new one replaces the old: each playback start takes a generation, and callbacks from a prepare in flight or from an old player never take effect.
 * Requests system audio focus (speech content, transient exclusive); pauses/ducks for incoming calls or other apps making sound; releases it when playback ends, errors or is stopped.
 */
class VoicePlayer(private val context: Context) {
    private val _state = MutableStateFlow<VoicePlayback>(VoicePlayback.Idle)
    val state: StateFlow<VoicePlayback> = _state.asStateFlow()

    private var player: MediaPlayer? = null
    private var pcmTrack: PcmAudioTrack? = null
    private var pendingPlayback: Job? = null
    private var file: File? = null
    private var focus: AudioFocusRequest? = null
    private val tickets = PlaybackTickets()
    private val audioManager by lazy { context.getSystemService(AudioManager::class.java) }
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Plays a synthesized piece of audio; the extension is guessed from [mime], and MediaPlayer decodes by file content. */
    suspend fun play(bytes: ByteArray, mime: String) = loadAndPlay { ticket ->
        prepareFile(ticket, bytes, mime)
    }

    /** Plays a synthesized piece of audio and waits until it finishes or errors; for trial listening and tests that need to know whether sound actually played, and that support stopping at any time. */
    suspend fun playAndAwait(bytes: ByteArray, mime: String, onStarted: () -> Unit = {}) = loadAndPlay { ticket ->
        val completion = CompletableDeferred<VoicePlayback>(currentCoroutineContext().job)
        prepareFile(ticket, bytes, mime, onStarted, completion)
        val result = completion.await()
        if (result is VoicePlayback.Error) error(result.message)
    }

    /** Plays while synthesizing when the service supports it; other services or speech rates keep using the complete audio response. */
    suspend fun play(
        model: TtsModel,
        request: TtsRequest,
        streaming: Boolean,
        onStarted: () -> Unit = {},
    ) = playRequests(model, listOf(request), streaming, onStarted)

    /** Reads aloud the segments of the same answer in order. */
    internal suspend fun playRequests(
        model: TtsModel,
        requests: List<TtsRequest>,
        streaming: Boolean,
        onStarted: () -> Unit = {},
    ) = loadAndPlay { ticket ->
        val fallback = if (streaming && model is StreamingTtsModel) {
            val response = playStreams(ticket, model, requests, onStarted)
            drainPcm(if (response == null) VoicePlayback.Idle else VoicePlayback.Loading)
            response ?: return@loadAndPlay
        } else {
            null
        }
        // After falling back, synthesize segment by segment, fetching the next only after the current file has finished playing.
        for (index in (fallback?.index ?: 0)..requests.lastIndex) {
            val audio = if (fallback?.index == index) fallback.response else model.synthesize(requests[index])
            _state.value = VoicePlayback.Loading
            val hasNext = index < requests.lastIndex
            val completion = if (hasNext) CompletableDeferred<VoicePlayback>(currentCoroutineContext().job) else null
            prepareFile(ticket, audio.bytes, audio.mime, { if (index == 0) onStarted() }, completion, hasNext)
            val result = completion?.await()
            if (result is VoicePlayback.Error) error(result.message)
        }
    }

    private suspend fun loadAndPlay(block: suspend (Long) -> Unit) = withContext(Dispatchers.Main.immediate) {
        stop()
        // Take the generation before suspending: if a new request arrives during synthesis/file write, this generation is invalidated and later callbacks never take effect
        val ticket = tickets.begin()
        val job = currentCoroutineContext().job
        pendingPlayback = job
        _state.value = VoicePlayback.Loading
        try {
            block(ticket)
        } catch (e: CancellationException) {
            if (pendingPlayback === job) release(VoicePlayback.Idle)
            throw e
        } catch (e: Exception) {
            // 한국향 포크: 합성하다 난 모델 오류의 글자는 중국어뿐이라 화면 언어의 사유로 바꾼다(이 글자는 재생 상태로 화면에 나온다)
            if (pendingPlayback === job) release(VoicePlayback.Error(ErrorReason.of(e) ?: "cannot play audio"))
            throw e
        } finally {
            if (pendingPlayback === job) pendingPlayback = null
        }
    }

    private sealed interface StreamEvent {
        data class Pcm(val index: Int, val part: TtsAudioPart.Pcm) : StreamEvent
        data class Fallback(val index: Int, val response: TtsResponse) : StreamEvent
        data class Failed(val error: Exception) : StreamEvent
    }

    private suspend fun playStreams(
        ticket: Long,
        model: StreamingTtsModel,
        requests: List<TtsRequest>,
        onStarted: () -> Unit,
    ): StreamEvent.Fallback? {
        var playingIndex = -1
        var fallback: StreamEvent.Fallback? = null
        streamRequests(model, requests).collect { event ->
            when (event) {
                is StreamEvent.Pcm -> {
                    val part = event.part
                    val current = pcmTrack
                    if (event.index != playingIndex && current != null) {
                        if (current.sampleRate == part.sampleRate && current.channels == part.channels) {
                            current.writeSilence(SEGMENT_PAUSE_MS)
                        } else {
                            drainPcm(VoicePlayback.Loading)
                        }
                    }
                    playPcmChunk(ticket, part) { if (event.index == 0) onStarted() }
                    playingIndex = event.index
                }
                is StreamEvent.Fallback -> fallback = event
                is StreamEvent.Failed -> {
                    pcmTrack?.drain()
                    throw event.error
                }
            }
        }
        return fallback
    }

    private fun streamRequests(model: StreamingTtsModel, requests: List<TtsRequest>): Flow<StreamEvent> =
        flow<StreamEvent> {
            for ((index, request) in requests.withIndex()) {
                var complete: TtsResponse? = null
                var receivedPcm = false
                model.streamAudio(request).collect { part ->
                    check(complete == null) { "unexpected audio after a complete response" }
                    when (part) {
                        is TtsAudioPart.Pcm -> {
                            emit(StreamEvent.Pcm(index, part))
                            receivedPcm = true
                        }
                        is TtsAudioPart.Complete -> {
                            check(!receivedPcm) { "unexpected complete audio after PCM" }
                            complete = part.response
                        }
                    }
                }
                val response = complete
                check(receivedPcm || response != null) { "empty audio stream" }
                if (response != null) {
                    emit(StreamEvent.Fallback(index, response))
                    return@flow
                }
            }
        }.catch { error ->
            // Finish playing the PCM already received, then report the failure of the rest of the synthesis.
            if (error is CancellationException || error !is Exception) throw error
            emit(StreamEvent.Failed(error))
        }.buffer(PCM_LOOKAHEAD_CHUNKS)

    private suspend fun drainPcm(nextState: VoicePlayback = VoicePlayback.Idle) {
        val audio = pcmTrack ?: return
        audio.drain()
        // Only release PCM resources: the streaming session may still continue (format change/fallback to whole audio), so the generation must not be invalidated
        pcmTrack = null
        runCatching { audio.close() }
        focus?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focus = null
        _state.value = nextState
    }

    private suspend fun playPcmChunk(ticket: Long, chunk: TtsAudioPart.Pcm, onStarted: () -> Unit) {
        val first = pcmTrack == null
        val audio = pcmTrack ?: PcmAudioTrack(attributes, chunk.sampleRate, chunk.channels).also { track ->
            pcmTrack = track
            check(requestFocus { change ->
                // After the generation is invalidated or a new track replaces it, focus callbacks on the old track are always ignored
                if (pcmTrack === track && tickets.owns(ticket)) {
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS -> stop()
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> track.pause()
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> track.setVolume(0.2f)
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            track.setVolume(1f)
                            track.resume()
                        }
                    }
                }
            }) { "audio focus is not available" }
            track.resume()
        }
        check(audio.sampleRate == chunk.sampleRate && audio.channels == chunk.channels) { "PCM format changed during playback" }
        audio.write(chunk.bytes)
        if (first) {
            _state.value = VoicePlayback.Playing
            onStarted()
        }
    }

    private suspend fun prepareFile(
        ticket: Long,
        bytes: ByteArray,
        mime: String,
        onStarted: () -> Unit = {},
        completion: CompletableDeferred<VoicePlayback>? = null,
        hasNext: Boolean = false,
    ) {
        fun finishSegment(result: VoicePlayback) {
            // After a middle segment finishes, only release media resources; later segments of the same round still use this generation
            if (hasNext && result == VoicePlayback.Idle) {
                releaseMedia(VoicePlayback.Loading)
            } else {
                release(result)
            }
            completion?.complete(result)
        }

        val dir = File(context.cacheDir, "voice")
        val f = File(dir, "tts-${System.nanoTime()}.${extensionOf(mime)}")
        try {
            withContext(Dispatchers.IO) {
                dir.mkdirs()
                f.writeBytes(bytes)
            }
            // A new request arrived during the file write: this generation is invalidated; don't create a player or touch state (the file is cleaned up by finally).
            // Must throw a cancellation rather than return silently, otherwise the coroutine waiting on this deferred would hang forever
            if (!tickets.owns(ticket)) throw CancellationException("playback was replaced")
            file = f
            val mp = MediaPlayer()
            // When setting the data source etc. throws, mp hasn't been handed to player yet; not releasing it here would leak the native player
            try {
                mp.apply {
                    setAudioAttributes(attributes)
                    setDataSource(f.absolutePath)
                    setOnPreparedListener { prepared ->
                        if (!tickets.owns(ticket) || player !== prepared) return@setOnPreparedListener
                        if (requestFocus(ticket, prepared)) {
                            _state.value = VoicePlayback.Playing
                            onStarted()
                            prepared.start()
                        } else {
                            finishSegment(VoicePlayback.Error("audio focus is not available"))
                        }
                    }
                    setOnCompletionListener { if (tickets.owns(ticket) && player === it) finishSegment(VoicePlayback.Idle) }
                    setOnErrorListener { failed, what, extra ->
                        if (tickets.owns(ticket) && player === failed) finishSegment(VoicePlayback.Error("player error $what/$extra"))
                        true
                    }
                }
            } catch (e: Throwable) {
                mp.release()
                throw e
            }
            player = mp
            mp.prepareAsync()
        } catch (e: CancellationException) {
            if (tickets.owns(ticket)) release(VoicePlayback.Idle)
            throw e
        } catch (e: Exception) {
            // An old request whose generation is invalidated: this round has been replaced, so also exit by cancellation and don't leave a deferred that will never complete
            if (!tickets.owns(ticket)) throw CancellationException("playback was replaced")
            finishSegment(VoicePlayback.Error(e.message ?: "cannot play audio"))
        } finally {
            // Temporary files that never took effect (replaced by a new request, cancelled midway) aren't left on disk
            if (file !== f) f.delete()
        }
    }

    /** Stops and releases. */
    fun stop() = finish(VoicePlayback.Idle)

    fun fail(message: String) = finish(VoicePlayback.Error(message))

    private fun requestFocus(ticket: Long, mp: MediaPlayer): Boolean {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change ->
                // When the focus callback is attached to an old player, neither the generation nor the instance matches; just ignore it
                if (!tickets.owns(ticket) || player !== mp) return@setOnAudioFocusChangeListener
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (mp.isPlaying) mp.pause()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> mp.setVolume(0.2f, 0.2f)
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        mp.setVolume(1f, 1f)
                        if (!mp.isPlaying) runCatching { mp.start() }
                    }
                }
            }
            .build()
        focus = req
        return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun requestFocus(onFocusChange: (Int) -> Unit): Boolean {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { onFocusChange(it) }
            .build()
        focus = req
        return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun finish(state: VoicePlayback) {
        val job = pendingPlayback
        pendingPlayback = null
        job?.cancel()
        release(state)
    }

    private fun release(state: VoicePlayback) {
        // Invalidate the current generation: callbacks from a prepare in flight and from old players are always discarded from now on
        tickets.invalidate()
        releaseMedia(state)
    }

    /** Releases only the player, PCM, focus and temporary file, without invalidating the generation: segments of the same round still need it. */
    private fun releaseMedia(state: VoicePlayback) {
        val oldPlayer = player
        player = null
        runCatching { oldPlayer?.release() }
        runCatching { pcmTrack?.close() }
        pcmTrack = null
        focus?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focus = null
        file?.delete()
        file = null
        _state.value = state
    }

    private fun extensionOf(mime: String): String = when (mime.substringAfter('/', "").lowercase()) {
        "mpeg", "mp3" -> "mp3"
        "ogg", "opus" -> "ogg"
        "aac" -> "aac"
        "flac" -> "flac"
        "wav", "x-wav" -> "wav"
        else -> "wav"
    }

    private companion object {
        // At most 8 KiB per chunk, about 2.2 seconds of lookahead at 44.1 kHz mono.
        const val PCM_LOOKAHEAD_CHUNKS = 24
        const val SEGMENT_PAUSE_MS = 90
    }
}
