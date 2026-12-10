package dev.holocard

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.holocard.model.AppSettings
import dev.holocard.model.BatchItemFailure
import dev.holocard.model.BatchRenderSummary
import dev.holocard.model.ExportedResult
import dev.holocard.model.HighlightEffect
import dev.holocard.model.HoloPattern
import dev.holocard.model.MetalTone
import dev.holocard.model.OutputDirectory
import dev.holocard.model.RenderMode
import dev.holocard.model.RenderState
import dev.holocard.model.SelectedImage
import dev.holocard.nativebridge.HoloNative
import dev.holocard.platform.PlatformBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import kotlin.math.roundToInt
import kotlin.time.TimeSource

@Composable
fun App(
    externalDropBatchId: Long = 0L,
    externalDropImages: List<SelectedImage> = emptyList(),
    isDraggingOver: Boolean = false,
) {
    val initialSettings = remember { PlatformBridge.loadSettings() }
    val systemDark = isSystemInDarkTheme()
    var darkModeOverride by remember { mutableStateOf(initialSettings.darkModeOverride) }
    val darkMode = darkModeOverride ?: systemDark
    val colors = if (darkMode) darkColorScheme() else lightColorScheme()

    MiuixTheme(colors = colors) {
        val scrollBehavior = MiuixScrollBehavior(rememberTopAppBarState())
        val scope = rememberCoroutineScope()

        var selectedImages by remember { mutableStateOf<List<SelectedImage>>(emptyList()) }
        var activePreviewIndex by remember { mutableStateOf(0) }
        var previewBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
        var contactSheetBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

        var outputDirectory by remember { mutableStateOf<OutputDirectory?>(PlatformBridge.savedOutputDirectory()) }
        var renderMode by remember { mutableStateOf(initialSettings.renderMode) }
        var holoPattern by remember { mutableStateOf(initialSettings.holoPattern) }
        var metalTone by remember { mutableStateOf(initialSettings.metalTone) }
        var highlightEffect by remember { mutableStateOf(initialSettings.highlightEffect) }
        var widthSlider by remember { mutableFloatStateOf(initialSettings.targetWidthPx.coerceIn(240, 640).toFloat()) }
        var exportPreviewSheet by remember { mutableStateOf(initialSettings.exportPreviewSheet) }
        var renderState by remember { mutableStateOf<RenderState>(RenderState.Idle) }
        var actionNotice by remember { mutableStateOf<String?>(null) }

        val targetWidthPx = ((widthSlider / 20f).roundToInt() * 20).coerceIn(240, 640)
        val isRendering = renderState is RenderState.Rendering
        val activeImage = selectedImages.getOrNull(activePreviewIndex)

        var lastSavedSettings by remember { mutableStateOf(initialSettings) }
        val currentSettings = AppSettings(
            renderMode = renderMode,
            targetWidthPx = targetWidthPx,
            exportPreviewSheet = exportPreviewSheet,
            darkModeOverride = darkModeOverride,
            holoPattern = holoPattern,
            metalTone = metalTone,
            highlightEffect = highlightEffect,
        )
        LaunchedEffect(currentSettings) {
            if (currentSettings != lastSavedSettings) {
                lastSavedSettings = currentSettings
                withContext(Dispatchers.IO) {
                    PlatformBridge.saveSettings(currentSettings)
                }
            }
        }

        LaunchedEffect(activeImage?.path) {
            val path = activeImage?.path
            previewBitmap = if (path != null) {
                withContext(Dispatchers.IO) {
                    PlatformBridge.loadPreviewBitmap(path, maxSide = 800)
                }
            } else {
                null
            }
        }

        fun appendSelections(newImages: List<SelectedImage>) {
            if (newImages.isEmpty()) return
            val existingPaths = selectedImages.mapTo(HashSet()) { it.path }
            val uniqueNew = ArrayList<SelectedImage>()
            for (img in newImages) {
                if (existingPaths.add(img.path)) {
                    uniqueNew += img
                }
            }
            if (uniqueNew.isNotEmpty()) {
                val firstNewIndex = selectedImages.size
                selectedImages = selectedImages + uniqueNew
                activePreviewIndex = firstNewIndex
            } else {
                val firstExisting = selectedImages.indexOfFirst { it.path == newImages.first().path }
                if (firstExisting >= 0) {
                    activePreviewIndex = firstExisting
                }
            }
            if (renderState is RenderState.Finished || renderState is RenderState.Error) {
                renderState = RenderState.Idle
                contactSheetBitmap = null
                actionNotice = null
            }
        }

        fun removeImageAt(index: Int) {
            if (isRendering || index !in selectedImages.indices) return
            val removed = selectedImages[index]
            val updated = selectedImages.toMutableList().apply { removeAt(index) }
            selectedImages = updated
            activePreviewIndex = if (updated.isEmpty()) {
                0
            } else {
                activePreviewIndex.coerceIn(0, updated.lastIndex)
            }
            scope.launch(Dispatchers.IO) {
                PlatformBridge.cleanupTempFiles(listOf(removed.path))
            }
        }

        fun clearQueue() {
            if (isRendering || selectedImages.isEmpty()) return
            val paths = selectedImages.map { it.path }
            selectedImages = emptyList()
            activePreviewIndex = 0
            previewBitmap = null
            scope.launch(Dispatchers.IO) {
                PlatformBridge.cleanupTempFiles(paths)
            }
        }

        LaunchedEffect(externalDropBatchId) {
            if (externalDropBatchId != 0L && externalDropImages.isNotEmpty()) {
                appendSelections(externalDropImages)
            }
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = "全息闪卡工坊",
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = innerPadding.calculateTopPadding() + 12.dp,
                    bottom = innerPadding.calculateBottomPadding() + 28.dp,
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 1. Hero artwork & batch queue card
                item {
                    Card(
                        modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
                        insideMargin = PaddingValues(16.dp),
                        cornerRadius = 20.dp,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(
                                                Brush.horizontalGradient(
                                                    listOf(
                                                        Color(0xFFFF7A18),
                                                        Color(0xFFFFC837),
                                                        Color(0xFF38BDF8),
                                                    ),
                                                ),
                                            )
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            text = "SAR / UR 3D",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                        )
                                    }
                                    Text(
                                        text = PlatformBridge.platformName,
                                        fontSize = 12.sp,
                                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                    )
                                }

                                if (activeImage != null) {
                                    val dimLabel = if (selectedImages.size > 1) {
                                        "${activePreviewIndex + 1}/${selectedImages.size} · ${activeImage.width} × ${activeImage.height}"
                                    } else {
                                        "${activeImage.width} × ${activeImage.height}"
                                    }
                                    Text(
                                        text = dimLabel,
                                        fontSize = 12.sp,
                                        color = MiuixTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }

                            val boxShape = RoundedCornerShape(16.dp)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(220.dp)
                                    .clip(boxShape)
                                    .background(
                                        if (isDraggingOver) {
                                            MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
                                        } else {
                                            MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f)
                                        },
                                    )
                                    .border(
                                        width = if (isDraggingOver) 2.dp else 1.dp,
                                        color = if (isDraggingOver) {
                                            MiuixTheme.colorScheme.primary
                                        } else {
                                            MiuixTheme.colorScheme.onSurface.copy(alpha = 0.10f)
                                        },
                                        shape = boxShape,
                                    )
                                    .clickable(enabled = !isRendering) {
                                        PlatformBridge.pickImages { picked -> appendSelections(picked) }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                val bmp = previewBitmap
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp,
                                        contentDescription = activeImage?.displayName,
                                        modifier = Modifier.fillMaxSize().padding(8.dp),
                                        contentScale = ContentScale.Fit,
                                    )
                                } else {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.padding(20.dp),
                                    ) {
                                        Text(
                                            text = if (PlatformBridge.supportsDragAndDrop) {
                                                "点击选择多张图片，或拖入图片/文件夹"
                                            } else {
                                                "点击选择相册或本地图片（支持多选）"
                                            },
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MiuixTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = "支持 PNG 透明底 / JPG / WebP / GIF 等任意比例原图",
                                            fontSize = 12.sp,
                                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                        )
                                    }
                                }

                                if (isDraggingOver) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(MiuixTheme.colorScheme.surface.copy(alpha = 0.78f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "松开即可添加到渲染队列",
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MiuixTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    val titleText = when {
                                        selectedImages.isEmpty() -> "未选择图片"
                                        selectedImages.size == 1 -> activeImage?.displayName ?: "已选 1 张"
                                        else -> "已选 ${selectedImages.size} 张图片"
                                    }
                                    Text(
                                        text = titleText,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (selectedImages.isNotEmpty()) {
                                        val totalSize = selectedImages.sumOf { it.sizeBytes }
                                        Text(
                                            text = if (selectedImages.size == 1) {
                                                "源文件 ${formatFileSize(totalSize)}"
                                            } else {
                                                "总大小 ${formatFileSize(totalSize)}"
                                            },
                                            fontSize = 12.sp,
                                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                        )
                                    }
                                }

                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (selectedImages.isNotEmpty()) {
                                        Button(
                                            onClick = { clearQueue() },
                                            enabled = !isRendering,
                                            colors = ButtonDefaults.buttonColors(),
                                        ) {
                                            Text(
                                                text = "清空",
                                                fontSize = 13.sp,
                                            )
                                        }
                                    }
                                    Button(
                                        onClick = {
                                            PlatformBridge.pickImages { picked -> appendSelections(picked) }
                                        },
                                        enabled = !isRendering,
                                        colors = ButtonDefaults.buttonColors(),
                                    ) {
                                        Text(
                                            text = if (selectedImages.isEmpty()) "选择图片" else "添加图片",
                                            fontSize = 13.sp,
                                        )
                                    }
                                }
                            }

                            if (selectedImages.isNotEmpty()) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "待渲染队列 (${selectedImages.size})",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                                        )
                                        Text(
                                            text = "点击可切换预览",
                                            fontSize = 11.sp,
                                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.48f),
                                        )
                                    }

                                    selectedImages.forEachIndexed { index, img ->
                                        val isActive = index == activePreviewIndex
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(
                                                    if (isActive) {
                                                        MiuixTheme.colorScheme.primary.copy(alpha = 0.10f)
                                                    } else {
                                                        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.04f)
                                                    },
                                                )
                                                .border(
                                                    width = 1.dp,
                                                    color = if (isActive) {
                                                        MiuixTheme.colorScheme.primary.copy(alpha = 0.45f)
                                                    } else {
                                                        Color.Transparent
                                                    },
                                                    shape = RoundedCornerShape(10.dp),
                                                )
                                                .clickable { activePreviewIndex = index }
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                                Text(
                                                    text = "${index + 1}. ${img.displayName}",
                                                    fontSize = 13.sp,
                                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = "${img.width}×${img.height} · ${formatFileSize(img.sizeBytes)}",
                                                    fontSize = 11.sp,
                                                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                                                    .clickable(enabled = !isRendering) { removeImageAt(index) }
                                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                            ) {
                                                Text(
                                                    text = "移除",
                                                    fontSize = 11.sp,
                                                    color = MiuixTheme.colorScheme.onSurface.copy(
                                                        alpha = if (isRendering) 0.35f else 0.78f,
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 2. Render status / batch progress / outcome card
                if (renderState !is RenderState.Idle) {
                    item {
                        Card(
                            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
                            insideMargin = PaddingValues(16.dp),
                            cornerRadius = 18.dp,
                        ) {
                            when (val st = renderState) {
                                RenderState.Idle -> Unit
                                is RenderState.Rendering -> {
                                    val perItem = if (st.frameTotal > 0) {
                                        (st.frameDone.toFloat() / st.frameTotal.toFloat()).coerceIn(0f, 1f)
                                    } else {
                                        0f
                                    }
                                    val targetFrac = if (st.totalItems > 0) {
                                        ((st.currentIndex - 1).coerceAtLeast(0) + perItem) / st.totalItems.toFloat()
                                    } else {
                                        0f
                                    }
                                    val animFrac by animateFloatAsState(targetValue = targetFrac)
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = if (st.totalItems > 1) {
                                                    "正在批量渲染 (${st.currentIndex} / ${st.totalItems})"
                                                } else {
                                                    "正在并行渲染 3D 全息帧…"
                                                },
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Text(
                                                text = "${st.frameDone} / ${st.frameTotal} 帧",
                                                fontSize = 13.sp,
                                                color = MiuixTheme.colorScheme.primary,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                        Text(
                                            text = st.currentFileName,
                                            fontSize = 12.sp,
                                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(8.dp)
                                                .clip(CircleShape)
                                                .background(MiuixTheme.colorScheme.secondary),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxHeight()
                                                    .fillMaxWidth(animFrac.coerceIn(0.02f, 1f))
                                                    .clip(CircleShape)
                                                    .background(MiuixTheme.colorScheme.primary),
                                            )
                                        }
                                        if (st.totalItems > 1) {
                                            Text(
                                                text = "已完成 ${st.completedCount} · 失败 ${st.failedCount}",
                                                fontSize = 12.sp,
                                                color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.58f),
                                            )
                                        }
                                    }
                                }

                                is RenderState.Finished -> {
                                    val summary = st.summary
                                    val okCount = summary.succeeded.size
                                    val failCount = summary.failed.size
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(
                                            text = when {
                                                failCount == 0 && okCount == 1 -> "闪卡 GIF 生成完成"
                                                failCount == 0 -> "批量闪卡 GIF 生成完成（共 $okCount 张）"
                                                okCount == 0 -> "批量生成失败（共 $failCount 张）"
                                                else -> "批量生成完成：成功 $okCount 张 · 失败 $failCount 张"
                                            },
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (okCount > 0) MiuixTheme.colorScheme.primary else Color(0xFFE53935),
                                        )

                                        if (okCount > 0) {
                                            val totalOutBytes = summary.succeeded.sumOf { it.fileSizeBytes }
                                            Text(
                                                text = "总大小 ${formatFileSize(totalOutBytes)} · 总耗时 ${formatSeconds(summary.totalElapsedSeconds)}s",
                                                fontSize = 13.sp,
                                                color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                            )
                                        }

                                        val sheet = contactSheetBitmap
                                        if (sheet != null) {
                                            Image(
                                                bitmap = sheet,
                                                contentDescription = "4x2 帧预览",
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(180.dp)
                                                    .clip(RoundedCornerShape(12.dp)),
                                                contentScale = ContentScale.Fit,
                                            )
                                        }

                                        if (summary.succeeded.isNotEmpty()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                summary.succeeded.forEach { item ->
                                                    Text(
                                                        text = "✓ ${item.sourceName} → ${item.outputDisplayPath} (${formatFileSize(item.fileSizeBytes)})",
                                                        fontSize = 12.sp,
                                                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }

                                        if (summary.failed.isNotEmpty()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                summary.failed.forEach { errItem ->
                                                    Text(
                                                        text = "✕ ${errItem.sourceName}: ${errItem.errorMessage}",
                                                        fontSize = 12.sp,
                                                        color = Color(0xFFE53935),
                                                    )
                                                }
                                            }
                                        }

                                        if (summary.succeeded.isNotEmpty()) {
                                            val latest = summary.succeeded.last()
                                            val shareTargets = summary.succeeded.map { it.shareTarget }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                Button(
                                                    onClick = {
                                                        actionNotice = PlatformBridge.openOutputLocation(latest.openTarget)
                                                    },
                                                    modifier = Modifier.weight(1f),
                                                    colors = ButtonDefaults.buttonColors(
                                                        color = MiuixTheme.colorScheme.primary,
                                                    ),
                                                ) {
                                                    Text(
                                                        text = if (PlatformBridge.supportsDragAndDrop) "打开输出目录" else "查看最新 GIF",
                                                        color = MiuixTheme.colorScheme.onPrimary,
                                                        fontSize = 13.sp,
                                                    )
                                                }
                                                Button(
                                                    onClick = {
                                                        val ok = if (PlatformBridge.supportsDragAndDrop) {
                                                            PlatformBridge.shareResult(latest.shareTarget)
                                                        } else {
                                                            PlatformBridge.shareResults(shareTargets)
                                                        }
                                                        if (!ok) {
                                                            actionNotice = "无法直接唤起分享或打开应用"
                                                        }
                                                    },
                                                    modifier = Modifier.weight(1f),
                                                    colors = ButtonDefaults.buttonColors(),
                                                ) {
                                                    val secondaryLabel = when {
                                                        PlatformBridge.supportsDragAndDrop && okCount > 1 -> "播放最新 GIF"
                                                        PlatformBridge.supportsDragAndDrop -> "播放 GIF"
                                                        okCount > 1 -> "分享全部 GIF ($okCount)"
                                                        else -> "分享 GIF"
                                                    }
                                                    Text(
                                                        text = secondaryLabel,
                                                        fontSize = 13.sp,
                                                    )
                                                }
                                            }
                                        }

                                        if (PlatformBridge.cleansInputAfterRender && okCount > 0) {
                                            Text(
                                                text = "已自动写入目标目录并清理应用临时缓存",
                                                fontSize = 12.sp,
                                                color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.58f),
                                            )
                                        }

                                        if (actionNotice != null) {
                                            Text(
                                                text = actionNotice!!,
                                                fontSize = 12.sp,
                                                color = MiuixTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                }

                                is RenderState.Error -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = "渲染失败",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFFE53935),
                                        )
                                        Text(
                                            text = st.message,
                                            fontSize = 13.sp,
                                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Parameters & output directory section
                item {
                    SmallTitle(
                        text = "导出与渲染参数",
                        modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
                    )
                }

                item {
                    Card(
                        modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
                        insideMargin = PaddingValues(16.dp),
                        cornerRadius = 18.dp,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            // Output directory picker
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                        Text(
                                            text = "输出目录",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Text(
                                            text = outputDirectory?.displayName
                                                ?: "默认：${PlatformBridge.defaultOutputDescription}",
                                            fontSize = 12.sp,
                                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (outputDirectory != null) {
                                            Button(
                                                onClick = {
                                                    PlatformBridge.clearSavedOutputDirectory()
                                                    outputDirectory = null
                                                },
                                                enabled = !isRendering,
                                                colors = ButtonDefaults.buttonColors(),
                                            ) {
                                                Text(text = "恢复默认", fontSize = 12.sp)
                                            }
                                        }
                                        Button(
                                            onClick = {
                                                PlatformBridge.pickOutputDirectory { picked ->
                                                    if (picked != null) {
                                                        outputDirectory = picked
                                                    }
                                                }
                                            },
                                            enabled = !isRendering,
                                            colors = ButtonDefaults.buttonColors(),
                                        ) {
                                            Text(text = "选择目录", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }

                            // Partition mode selector
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "全息分区模式",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                                        .padding(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    RenderMode.entries.forEach { mode ->
                                        val selected = renderMode == mode
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(9.dp))
                                                .background(
                                                    if (selected) {
                                                        MiuixTheme.colorScheme.primary
                                                    } else {
                                                        Color.Transparent
                                                    },
                                                )
                                                .clickable(enabled = !isRendering) { renderMode = mode }
                                                .padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = mode.label,
                                                fontSize = 12.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (selected) {
                                                    MiuixTheme.colorScheme.onPrimary
                                                } else {
                                                    MiuixTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                                                },
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = renderMode.desc,
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.58f),
                                )
                            }

                            // Output width slider
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "导出宽度（高度自适应）",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "${targetWidthPx} px",
                                        fontSize = 13.sp,
                                        color = MiuixTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                Slider(
                                    value = widthSlider,
                                    onValueChange = { if (!isRendering) widthSlider = it },
                                    valueRange = 240f..640f,
                                )
                            }

                            // Toggle: export 4x2 contact sheet preview
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        text = "同步导出 4×2 拼图预览",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "生成后直接在页面内查看 8 个角度的关键帧",
                                        fontSize = 12.sp,
                                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.58f),
                                    )
                                }
                                Switch(
                                    checked = exportPreviewSheet,
                                    onCheckedChange = { if (!isRendering) exportPreviewSheet = it },
                                )
                            }

                            // Toggle: dark theme
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "深色外观模式",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Switch(
                                    checked = darkMode,
                                    onCheckedChange = { darkModeOverride = it },
                                )
                            }
                        }
                    }
                }

                // 3b. Custom holographic effect presets section
                item {
                    SmallTitle(
                        text = "全息效果自定义",
                        modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
                    )
                }

                item {
                    val hasCustomEffect = holoPattern != HoloPattern.AUTO ||
                        metalTone != MetalTone.AUTO ||
                        highlightEffect != HighlightEffect.AUTO
                    Card(
                        modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
                        insideMargin = PaddingValues(16.dp),
                        cornerRadius = 18.dp,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "不选则根据原图自动匹配",
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                                )
                                if (hasCustomEffect) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                                            .clickable(enabled = !isRendering) {
                                                holoPattern = HoloPattern.AUTO
                                                metalTone = MetalTone.AUTO
                                                highlightEffect = HighlightEffect.AUTO
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            text = "恢复全部自动",
                                            fontSize = 11.sp,
                                            color = MiuixTheme.colorScheme.primary,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }

                            EffectOptionGrid(
                                title = "全息底纹风格",
                                options = HoloPattern.entries,
                                selected = holoPattern,
                                enabled = !isRendering,
                                labelOf = { it.label },
                                descOf = { it.desc },
                                onSelect = { holoPattern = it },
                            )

                            EffectOptionGrid(
                                title = "金属卡边与烫金色调",
                                options = MetalTone.entries,
                                selected = metalTone,
                                enabled = !isRendering,
                                labelOf = { it.label },
                                descOf = { it.desc },
                                onSelect = { metalTone = it },
                            )

                            EffectOptionGrid(
                                title = "专属亮点特效",
                                options = HighlightEffect.entries,
                                selected = highlightEffect,
                                enabled = !isRendering,
                                labelOf = { it.label },
                                descOf = { it.desc },
                                onSelect = { highlightEffect = it },
                            )
                        }
                    }
                }

                // 4. Primary CTA button (P1 contrast fix)
                item {
                    Spacer(modifier = Modifier.height(4.dp))
                    val ctaEnabled = selectedImages.isNotEmpty() && !isRendering
                    Button(
                        onClick = {
                            if (selectedImages.isEmpty()) return@Button
                            val queue = selectedImages.toList()
                            val targetDir = outputDirectory
                            val stemCounts = HashMap<String, Int>()
                            val itemsWithSuffix = queue.map { img ->
                                val stem = img.displayName.substringBeforeLast('.').ifBlank { "card" }
                                val count = (stemCounts[stem] ?: 0) + 1
                                stemCounts[stem] = count
                                val suffix = if (count == 1) "" else "_$count"
                                img to suffix
                            }

                            actionNotice = null
                            contactSheetBitmap = null
                            renderState = RenderState.Rendering(
                                currentIndex = 1,
                                totalItems = itemsWithSuffix.size,
                                currentFileName = itemsWithSuffix.first().first.displayName,
                                frameDone = 0,
                                frameTotal = 48,
                                completedCount = 0,
                                failedCount = 0,
                            )

                            scope.launch {
                                val batchMark = TimeSource.Monotonic.markNow()
                                val succeeded = ArrayList<ExportedResult>()
                                val failed = ArrayList<BatchItemFailure>()
                                val succeededSourcePaths = HashSet<String>()

                                for ((idx, pair) in itemsWithSuffix.withIndex()) {
                                    val (img, suffix) = pair
                                    renderState = RenderState.Rendering(
                                        currentIndex = idx + 1,
                                        totalItems = itemsWithSuffix.size,
                                        currentFileName = img.displayName,
                                        frameDone = 0,
                                        frameTotal = 48,
                                        completedCount = succeeded.size,
                                        failedCount = failed.size,
                                    )

                                    val outPath = withContext(Dispatchers.IO) {
                                        PlatformBridge.prepareOutputPath(img, targetDir, suffix)
                                    }
                                    val prevPath = if (exportPreviewSheet) {
                                        PlatformBridge.defaultPreviewPath(outPath)
                                    } else {
                                        null
                                    }

                                    val renderRes = HoloNative.renderGif(
                                        inputPath = img.path,
                                        outputPath = outPath,
                                        targetWidth = targetWidthPx,
                                        mode = renderMode,
                                        holoPattern = holoPattern,
                                        metalTone = metalTone,
                                        highlightEffect = highlightEffect,
                                        previewPath = prevPath,
                                        onProgress = { done, total ->
                                            renderState = RenderState.Rendering(
                                                currentIndex = idx + 1,
                                                totalItems = itemsWithSuffix.size,
                                                currentFileName = img.displayName,
                                                frameDone = done,
                                                frameTotal = total,
                                                completedCount = succeeded.size,
                                                failedCount = failed.size,
                                            )
                                        },
                                    )

                                    renderRes.onSuccess { outcome ->
                                        if (outcome.previewPath != null) {
                                            val loadedSheet = withContext(Dispatchers.IO) {
                                                PlatformBridge.loadPreviewBitmap(outcome.previewPath, maxSide = 920)
                                            }
                                            if (loadedSheet != null) {
                                                contactSheetBitmap = loadedSheet
                                            }
                                        }

                                        val exportRes = withContext(Dispatchers.IO) {
                                            PlatformBridge.finalizeExport(
                                                source = img,
                                                tempGifPath = outcome.outputPath,
                                                tempPreviewPath = outcome.previewPath,
                                                outputDir = targetDir,
                                            )
                                        }

                                        exportRes.onSuccess { exported ->
                                            succeeded += ExportedResult(
                                                sourceName = img.displayName,
                                                outputDisplayPath = exported.outputDisplayPath,
                                                shareTarget = exported.shareTarget,
                                                openTarget = exported.openTarget,
                                                fileSizeBytes = exported.fileSizeBytes,
                                                elapsedSeconds = outcome.elapsedSeconds,
                                            )
                                            succeededSourcePaths += img.path
                                            withContext(Dispatchers.IO) {
                                                PlatformBridge.cleanupTempFiles(
                                                    listOfNotNull(outcome.outputPath, outcome.previewPath, img.path),
                                                )
                                            }
                                        }.onFailure { exportErr ->
                                            failed += BatchItemFailure(
                                                sourceName = img.displayName,
                                                errorMessage = exportErr.message ?: "导出失败",
                                            )
                                            withContext(Dispatchers.IO) {
                                                PlatformBridge.cleanupTempFiles(
                                                    listOfNotNull(outcome.outputPath, outcome.previewPath),
                                                )
                                            }
                                        }
                                    }.onFailure { err ->
                                        failed += BatchItemFailure(
                                            sourceName = img.displayName,
                                            errorMessage = err.message ?: "渲染失败",
                                        )
                                        withContext(Dispatchers.IO) {
                                            PlatformBridge.cleanupTempFiles(listOfNotNull(outPath, prevPath))
                                        }
                                    }
                                }

                                if (PlatformBridge.cleansInputAfterRender && succeededSourcePaths.isNotEmpty()) {
                                    val remaining = selectedImages.filterNot { it.path in succeededSourcePaths }
                                    selectedImages = remaining
                                    activePreviewIndex = if (remaining.isEmpty()) {
                                        0
                                    } else {
                                        activePreviewIndex.coerceIn(0, remaining.lastIndex)
                                    }
                                }

                                val totalElapsed = batchMark.elapsedNow().inWholeMilliseconds / 1000.0
                                renderState = RenderState.Finished(
                                    BatchRenderSummary(
                                        totalCount = itemsWithSuffix.size,
                                        succeeded = succeeded,
                                        failed = failed,
                                        totalElapsedSeconds = totalElapsed,
                                    ),
                                )
                            }
                        },
                        enabled = ctaEnabled,
                        modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().height(50.dp),
                        colors = ButtonDefaults.buttonColors(
                            color = MiuixTheme.colorScheme.primary,
                            disabledColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                        ),
                    ) {
                        Text(
                            text = when {
                                isRendering -> "正在生成全息闪卡…"
                                selectedImages.size > 1 -> "批量生成 ${selectedImages.size} 张全息闪卡 GIF"
                                else -> "生成 SAR / UR 全息闪卡 GIF"
                            },
                            color = if (ctaEnabled) {
                                MiuixTheme.colorScheme.onPrimary
                            } else {
                                MiuixTheme.colorScheme.onSurface.copy(alpha = 0.50f)
                            },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                item {
                    Text(
                        text = "Rust 原生多线程内核 · 本地离线渲染 · 100% 保留原图细节",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val kb = bytes / 1024.0
    return if (kb >= 1024.0) {
        val mb = (kb / 1024.0 * 10.0).roundToInt() / 10.0
        "$mb MB"
    } else {
        "${kb.roundToInt()} KB"
    }
}

private fun formatSeconds(sec: Double): String {
    val rounded = (sec * 10.0).roundToInt() / 10.0
    return rounded.toString()
}

@Composable
private fun <T> EffectOptionGrid(
    title: String,
    options: List<T>,
    selected: T,
    enabled: Boolean,
    labelOf: (T) -> String,
    descOf: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                .padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.chunked(2).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    rowItems.forEach { option ->
                        val isSelected = option == selected
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(
                                    if (isSelected) {
                                        MiuixTheme.colorScheme.primary
                                    } else {
                                        Color.Transparent
                                    },
                                )
                                .clickable(enabled = enabled) { onSelect(option) }
                                .padding(horizontal = 6.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = labelOf(option),
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) {
                                    MiuixTheme.colorScheme.onPrimary
                                } else {
                                    MiuixTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (rowItems.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        Text(
            text = descOf(selected),
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.58f),
        )
    }
}
