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

data class RenderOutcome(
    val outputPath: String,
    val previewPath: String?,
    val fileSizeBytes: Long,
    val elapsedSeconds: Double,
)

sealed interface RenderState {
    data object Idle : RenderState
    data class Rendering(val done: Int, val total: Int) : RenderState
    data class Success(val outcome: RenderOutcome) : RenderState
    data class Error(val message: String) : RenderState
}
