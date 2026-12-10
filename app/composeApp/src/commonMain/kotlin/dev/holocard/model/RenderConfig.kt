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
    ;

    companion object {
        fun fromCode(code: Int): RenderMode = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class HoloPattern(
    val code: Int,
    val label: String,
    val desc: String,
) {
    AUTO(0, "自动匹配", "暖色自动用放射太阳纹，冷色用水波丝绸纹，暗夜/紫调切宇宙星斑"),
    RADIAL(1, "放射太阳纹", "64/128 线中心放射光束配合轮廓等高波纹，燃感十足"),
    SILK(2, "水波丝绸纹", "双频交织丝绸波纹，随倾斜角度呈现顺滑缎面折射"),
    COSMOS(3, "宇宙星斑 Cosmos", "高密度星云光斑与环形星芒，再现经典 Cosmos 闪卡质感"),
    ;

    companion object {
        fun fromCode(code: Int): HoloPattern = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class MetalTone(
    val code: Int,
    val label: String,
    val desc: String,
) {
    AUTO(0, "自动匹配", "随原图主色调自动分配鎏金、冰银或幻彩紫金卡边与烫金"),
    GOLD(1, "鎏金色", "经典 24K 拉丝金卡边与暖金高光，奢华复古"),
    SILVER(2, "冰银色", "冷冽铂金银卡边与清透高光，契合冰水/科技题材"),
    VIOLET_GOLD(3, "幻彩紫金", "紫罗兰与香槟金随角度双色流转，层次丰富"),
    ;

    companion object {
        fun fromCode(code: Int): MetalTone = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class HighlightEffect(
    val code: Int,
    val label: String,
    val desc: String,
) {
    AUTO(0, "自动匹配", "在画面高光/光源锚点自动匹配脉冲星芒或流光溢彩"),
    PULSE(1, "脉冲星芒", "在主体最亮光源处触发呼吸脉冲光环与强化十字星芒"),
    STREAM(2, "流光溢彩", "双条波浪彩虹流光配合主体轮廓光迹掠过卡片"),
    PRISM(3, "极光双效", "兼顾轻量脉冲星芒与彩色流光，光效均衡饱满"),
    ;

    companion object {
        fun fromCode(code: Int): HighlightEffect = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

data class AppSettings(
    val renderMode: RenderMode = RenderMode.AUTO,
    val targetWidthPx: Int = 460,
    val exportPreviewSheet: Boolean = true,
    val darkModeOverride: Boolean? = null,
    val holoPattern: HoloPattern = HoloPattern.AUTO,
    val metalTone: MetalTone = MetalTone.AUTO,
    val highlightEffect: HighlightEffect = HighlightEffect.AUTO,
)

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
