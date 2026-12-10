// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.model

import okhttp3.OkHttpClient

/**
 * The connection info needed to build a video model: address, key, model name and request headers all come from the provider the user chose.
 * The key is only put here to hand to the adapter; it never goes into logs or error text.
 * When [nextKey] is not null, the adapter takes a key fresh from the key pool for each request; [onKeyRejected] is the bookkeeping callback for when this key is rejected upstream (429/401/403).
 */
class VideoEndpoint(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val http: OkHttpClient,
    val headers: Map<String, String> = emptyMap(),
    val nextKey: (() -> String?)? = null,
    val onKeyRejected: ((key: String, retryAfterMs: Long?, status: Int) -> Unit)? = null,
)

/**
 * Declaration of one video generation API (protocol): which provider addresses speak this protocol, what each model can do, how to build the adapter.
 *
 * Video generation is a provider capability that not every provider has: the settings page only lists providers [serves] recognizes, and tasks only get a port built for recognized ones.
 * To add a provider: write a [VideoModel] adapter plus a [VideoBackend] and register it in [VideoBackends.all];
 * the tool (`video_generate`), the app-side generation port and tasks need no changes. Providers must be mainstream and trustworthy (see the project rules).
 */
interface VideoBackend {
    /** The name stored in settings; only add new ones, never rename or delete. */
    val id: String

    /** Example for the model input field on the settings page (a model ID from the official docs). */
    val modelHint: String

    /** Whether this Base URL of the provider speaks this protocol. Only addresses stated in the official docs are recognized; custom addresses and relays never are. */
    fun serves(baseUrl: String): Boolean

    /** What [model] can do, declared model by model according to the official docs; unrecognized models (such as inference endpoint IDs) get the part all models support. */
    fun capabilities(model: String): VideoCapabilities

    fun create(endpoint: VideoEndpoint): VideoModel
}

/**
 * The video generation protocols integrated so far.
 * 한국향 포크: 원본의 백엔드 가운데 중국 서비스의 것(Seedance)은 뺐고, OpenAI의 것만 등록한다.
 */
object VideoBackends {
    val all: List<VideoBackend> = listOf(OpenAiVideos)

    fun of(id: String?): VideoBackend? = all.firstOrNull { it.id == id }

    /** Which protocol this provider address can generate video with; null when none recognizes it. */
    fun forBaseUrl(baseUrl: String): VideoBackend? = all.firstOrNull { it.serves(baseUrl) }
}
