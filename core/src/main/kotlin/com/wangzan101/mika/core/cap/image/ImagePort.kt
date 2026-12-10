// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.cap.image

import com.wangzan101.mika.core.model.GeneratedImage
import com.wangzan101.mika.core.model.ImageCapabilities
import com.wangzan101.mika.core.model.ImageReference
import com.wangzan101.mika.core.model.ImageRequest
import com.wangzan101.mika.core.model.ImageResponse

/**
 * App-side implementation of the image capability: call the image model, write the outputs into the workspace, save images from the workspace into the gallery.
 * Workspace path normalization, symlink checks and file handle verification are all done on the App side; the core only accepts paths like `/workspace/...`.
 */
interface ImagePort {
    /** Name of the currently selected image model, only used for records. */
    val modelName: String

    /** What the current model can do; tools use it to refuse unsupported calls before sending a request. */
    val capabilities: ImageCapabilities

    /** Send one generate/edit request; on failure throws [com.wangzan101.mika.core.model.ModelError] or [com.wangzan101.mika.core.model.ImageError]. */
    suspend fun generate(request: ImageRequest): ImageResponse

    /** Read one reference image from the workspace; throws [com.wangzan101.mika.core.model.ImageError] when the path is out of bounds, not an image, or too large. */
    suspend fun readReference(path: String): ImageReference

    /** Write an image into the workspace `/workspace/out/images/` and return the final path and byte count; the write goes through the workspace gate, does not overwrite and does not follow links. */
    suspend fun store(image: GeneratedImage, nameHint: String?, prompt: String): StoredImage

    /** Save an image from the workspace into the gallery `Pictures/Mika` and return the gallery path and content URI. */
    suspend fun saveToGallery(path: String, name: String?): SavedImage
}

/** An image already written into the workspace. */
class StoredImage(val path: String, val bytes: Int, val width: Int, val height: Int)

/** An image already saved into the gallery. */
class SavedImage(val savedAs: String, val uri: String, val bytes: Long)
