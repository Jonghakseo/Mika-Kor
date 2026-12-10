// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.VideoBackend
import com.wangzan101.mika.core.model.VideoBackends
import com.wangzan101.mika.core.model.VideoCapabilities

/** A provider that can generate video, and the video protocol it speaks. */
data class VideoProvider(val provider: Provider, val backend: VideoBackend)

/**
 * Whether the stored video choice still matches the current providers.
 * When it doesn't match ([Stale]) the choice is not cleared (if the user changes the address back, it works again), but tasks get no generation port and the settings page explains why; requests are never sent to an address that doesn't speak this protocol.
 */
sealed interface VideoSelection {
    /** No provider chosen yet. */
    data object None : VideoSelection

    /** A usable provider is chosen, but no model has been filled in yet. */
    data class NoModel(val target: VideoProvider) : VideoSelection

    data class Ready(val target: VideoProvider, val model: String, val capabilities: VideoCapabilities) : VideoSelection

    data class Stale(val reason: Reason) : VideoSelection

    enum class Reason {
        /** The chosen provider was deleted. */
        ProviderRemoved,

        /** The provider still exists, but its address changed and it no longer speaks the video protocol originally chosen (or this version doesn't recognize that protocol). */
        NoLongerCompatible,
    }
}

/** Filters providers by what [VideoBackends] declares and checks the stored choice; a pure function that doesn't touch storage. */
object VideoProviders {
    fun compatible(providers: List<Provider>): List<VideoProvider> =
        providers.mapNotNull { p -> VideoBackends.forBaseUrl(p.baseUrl)?.let { VideoProvider(p, it) } }

    /** Names of the provider templates that can generate video (chosen when adding a provider): the settings page shows them to the user when there is none at all. */
    fun presetLabels(): List<String> =
        ProviderPresets.all.filter { VideoBackends.forBaseUrl(it.baseUrl) != null }.map { it.label }.distinct()

    fun resolve(choice: VideoChoice?, providers: List<Provider>): VideoSelection {
        choice ?: return VideoSelection.None
        val provider = providers.firstOrNull { it.id == choice.providerId }
            ?: return VideoSelection.Stale(VideoSelection.Reason.ProviderRemoved)
        val backend = VideoBackends.of(choice.backendId)?.takeIf { it.serves(provider.baseUrl) }
            ?: return VideoSelection.Stale(VideoSelection.Reason.NoLongerCompatible)
        val target = VideoProvider(provider, backend)
        val model = choice.model.trim()
        if (model.isEmpty()) return VideoSelection.NoModel(target)
        return VideoSelection.Ready(target, model, backend.capabilities(model))
    }
}
