package dev.holocard.platform

import androidx.compose.ui.graphics.ImageBitmap
import dev.holocard.model.SelectedImage

expect object PlatformBridge {
    val platformName: String
    val supportsDragAndDrop: Boolean

    fun ensureNativeLoaded()
    fun pickImage(onPicked: (SelectedImage?) -> Unit)
    fun defaultOutputPath(source: SelectedImage): String
    fun defaultPreviewPath(outputPath: String): String
    fun fileSizeBytes(path: String): Long
    fun loadPreviewBitmap(path: String, maxSide: Int = 720): ImageBitmap?
    fun saveOrOpenResult(outputPath: String): String
    fun shareResult(outputPath: String): Boolean
}
