package dev.holocard.platform

import androidx.compose.ui.graphics.ImageBitmap
import dev.holocard.model.AppSettings
import dev.holocard.model.OutputDirectory
import dev.holocard.model.SelectedImage

data class FinalizedExport(
    val outputDisplayPath: String,
    val shareTarget: String,
    val openTarget: String,
    val fileSizeBytes: Long,
)

expect object PlatformBridge {
    val platformName: String
    val supportsDragAndDrop: Boolean
    val defaultOutputDescription: String
    val cleansInputAfterRender: Boolean

    fun ensureNativeLoaded()
    fun pickImages(onPicked: (List<SelectedImage>) -> Unit)
    fun pickOutputDirectory(onPicked: (OutputDirectory?) -> Unit)
    fun savedOutputDirectory(): OutputDirectory?
    fun clearSavedOutputDirectory()
    fun loadSettings(): AppSettings
    fun saveSettings(settings: AppSettings)
    fun prepareOutputPath(source: SelectedImage, outputDir: OutputDirectory?, suffix: String = ""): String
    fun defaultPreviewPath(outputPath: String): String
    fun fileSizeBytes(path: String): Long
    fun loadPreviewBitmap(path: String, maxSide: Int = 720): ImageBitmap?
    fun finalizeExport(
        source: SelectedImage,
        tempGifPath: String,
        tempPreviewPath: String?,
        outputDir: OutputDirectory?,
    ): Result<FinalizedExport>

    fun cleanupTempFiles(paths: List<String>)
    fun openOutputLocation(target: String): String
    fun shareResult(target: String): Boolean
    fun shareResults(targets: List<String>): Boolean
}
