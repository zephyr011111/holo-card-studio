package dev.holocard.nativebridge

import dev.holocard.model.HighlightEffect
import dev.holocard.model.HoloPattern
import dev.holocard.model.MetalTone
import dev.holocard.model.RenderMode
import dev.holocard.model.RenderOutcome
import dev.holocard.platform.PlatformBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

object HoloNative {
    @JvmStatic
    external fun renderGifNative(
        inputPath: String,
        outputPath: String,
        targetWidth: Int,
        mode: Int,
        holoPattern: Int,
        metalTone: Int,
        highlightEffect: Int,
        previewPath: String,
        callback: ProgressCallback?,
    ): String

    suspend fun renderGif(
        inputPath: String,
        outputPath: String,
        targetWidth: Int,
        mode: RenderMode,
        holoPattern: HoloPattern = HoloPattern.AUTO,
        metalTone: MetalTone = MetalTone.AUTO,
        highlightEffect: HighlightEffect = HighlightEffect.AUTO,
        previewPath: String?,
        onProgress: (done: Int, total: Int) -> Unit,
    ): Result<RenderOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            PlatformBridge.ensureNativeLoaded()
            val mark = TimeSource.Monotonic.markNow()
            val prev = previewPath.orEmpty()
            val err = renderGifNative(
                inputPath = inputPath,
                outputPath = outputPath,
                targetWidth = targetWidth,
                mode = mode.code,
                holoPattern = holoPattern.code,
                metalTone = metalTone.code,
                highlightEffect = highlightEffect.code,
                previewPath = prev,
                callback = ProgressCallback { done, total -> onProgress(done, total) },
            )
            if (err.isNotEmpty()) {
                error(err)
            }
            val elapsed = mark.elapsedNow().inWholeMilliseconds / 1000.0
            RenderOutcome(
                outputPath = outputPath,
                previewPath = previewPath,
                fileSizeBytes = PlatformBridge.fileSizeBytes(outputPath),
                elapsedSeconds = elapsed,
            )
        }
    }
}
