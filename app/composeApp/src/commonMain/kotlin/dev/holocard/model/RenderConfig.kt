package dev.holocard.model

/**
 * Partitioning shader mode for holographic rendering.
 */
enum class RenderMode(
    val code: Int,
    val label: String,
    val desc: String,
) {
    AUTO(0, "自动识别", "根据图片透明通道自动切换渲染分区"),
    TRANSPARENT(1, "透明底闪卡", "黑曜全息衬底 + 100% 保留角色细节"),
    OPAQUE(2, "全画幅插画", "按亮度与饱和度自动分离天幕与主体"),
}

data class SelectedImage(
    val path: String,
    val displayName: String,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
)

data class OutputDirectory(
    val uriOrPath: String,
    val displayName: String,
)

data class RenderOutcome(
    val outputPath: String,
    val previewPath: String?,
    val fileSizeBytes: Long,
    val elapsedSeconds: Double,
)

data class ExportedResult(
    val sourceName: String,
    val outputDisplayPath: String,
    val shareTarget: String,
    val openTarget: String,
    val fileSizeBytes: Long,
    val elapsedSeconds: Double,
)

data class BatchItemFailure(
    val sourceName: String,
    val errorMessage: String,
)

data class BatchRenderSummary(
    val totalCount: Int,
    val succeeded: List<ExportedResult>,
    val failed: List<BatchItemFailure>,
    val totalElapsedSeconds: Double,
)

sealed interface RenderState {
    data object Idle : RenderState
    data class Rendering(
        val currentIndex: Int,
        val totalItems: Int,
        val currentFileName: String,
        val frameDone: Int,
        val frameTotal: Int,
        val completedCount: Int,
        val failedCount: Int,
    ) : RenderState

    data class Finished(val summary: BatchRenderSummary) : RenderState
    data class Error(val message: String) : RenderState
}
