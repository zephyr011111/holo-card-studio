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
import dev.holocard.model.RenderMode
import dev.holocard.model.RenderState
import dev.holocard.model.SelectedImage
import dev.holocard.nativebridge.HoloNative
import dev.holocard.platform.PlatformBridge
import kotlinx.coroutines.launch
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

@Composable
fun App(externalDropImage: SelectedImage? = null) {
    val systemDark = isSystemInDarkTheme()
    var darkMode by remember(systemDark) { mutableStateOf(systemDark) }
    val colors = if (darkMode) darkColorScheme() else lightColorScheme()

    MiuixTheme(colors = colors) {
        val scrollBehavior = MiuixScrollBehavior(rememberTopAppBarState())
        val scope = rememberCoroutineScope()

        var selectedImage by remember { mutableStateOf<SelectedImage?>(null) }
        var previewBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
        var contactSheetBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

        var renderMode by remember { mutableStateOf(RenderMode.AUTO) }
        var widthSlider by remember { mutableFloatStateOf(460f) }
        var exportPreviewSheet by remember { mutableStateOf(true) }
        var renderState by remember { mutableStateOf<RenderState>(RenderState.Idle) }
        var actionNotice by remember { mutableStateOf<String?>(null) }

        fun applySelection(img: SelectedImage?) {
            if (img == null) return
            selectedImage = img
            previewBitmap = PlatformBridge.loadPreviewBitmap(img.path, maxSide = 800)
            contactSheetBitmap = null
            renderState = RenderState.Idle
            actionNotice = null
        }

        LaunchedEffect(externalDropImage) {
            if (externalDropImage != null) {
                applySelection(externalDropImage)
            }
        }

        val targetWidthPx = ((widthSlider / 20f).roundToInt() * 20).coerceIn(240, 640)
        val isRendering = renderState is RenderState.Rendering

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
                // 1. Hero artwork card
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

                                if (selectedImage != null) {
                                    Text(
                                        text = "${selectedImage!!.width} × ${selectedImage!!.height}",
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
                                    .height(240.dp)
                                    .clip(boxShape)
                                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                                    .border(
                                        width = 1.dp,
                                        color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                                        shape = boxShape,
                                    )
                                    .clickable(enabled = !isRendering) {
                                        PlatformBridge.pickImage { picked -> applySelection(picked) }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                val bmp = previewBitmap
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp,
                                        contentDescription = selectedImage?.displayName,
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
                                                "点击选择图片，或直接把图片拖入窗口"
                                            } else {
                                                "点击选择相册或本地图片"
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
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        text = selectedImage?.displayName ?: "未选择图片",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (selectedImage != null) {
                                        Text(
                                            text = "源文件 ${formatFileSize(selectedImage!!.sizeBytes)}",
                                            fontSize = 12.sp,
                                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                        )
                                    }
                                }

                                Button(
                                    onClick = {
                                        PlatformBridge.pickImage { picked -> applySelection(picked) }
                                    },
                                    enabled = !isRendering,
                                    colors = ButtonDefaults.buttonColors(),
                                ) {
                                    Text(
                                        text = if (selectedImage == null) "选择图片" else "更换图片",
                                        fontSize = 13.sp,
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Render status / progress / outcome card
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
                                    val targetFrac = if (st.total > 0) st.done.toFloat() / st.total.toFloat() else 0f
                                    val animFrac by animateFloatAsState(targetValue = targetFrac)
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(
                                                text = "正在并行渲染 3D 全息帧…",
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Text(
                                                text = "${st.done} / ${st.total} 帧",
                                                fontSize = 13.sp,
                                                color = MiuixTheme.colorScheme.primary,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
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
                                    }
                                }

                                is RenderState.Success -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(
                                            text = "闪卡 GIF 生成完成",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MiuixTheme.colorScheme.primary,
                                        )
                                        Text(
                                            text = "大小 ${formatFileSize(st.outcome.fileSizeBytes)} · 耗时 ${formatSeconds(st.outcome.elapsedSeconds)}s",
                                            fontSize = 13.sp,
                                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                        )
                                        Text(
                                            text = st.outcome.outputPath,
                                            fontSize = 12.sp,
                                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )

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

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Button(
                                                onClick = {
                                                    actionNotice = PlatformBridge.saveOrOpenResult(st.outcome.outputPath)
                                                },
                                                modifier = Modifier.weight(1f),
                                                colors = ButtonDefaults.buttonColors(
                                                    color = MiuixTheme.colorScheme.primary,
                                                ),
                                            ) {
                                                Text(
                                                    text = if (PlatformBridge.supportsDragAndDrop) "打开所在目录" else "保存到相册",
                                                    color = MiuixTheme.colorScheme.onPrimary,
                                                    fontSize = 13.sp,
                                                )
                                            }
                                            Button(
                                                onClick = {
                                                    val ok = PlatformBridge.shareResult(st.outcome.outputPath)
                                                    if (!ok) {
                                                        actionNotice = "无法直接唤起分享或打开应用"
                                                    }
                                                },
                                                modifier = Modifier.weight(1f),
                                                colors = ButtonDefaults.buttonColors(),
                                            ) {
                                                Text(
                                                    text = if (PlatformBridge.supportsDragAndDrop) "播放 GIF" else "分享 GIF",
                                                    fontSize = 13.sp,
                                                )
                                            }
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

                // 3. Parameters section
                item {
                    SmallTitle(
                        text = "渲染参数",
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
                                    onCheckedChange = { darkMode = it },
                                )
                            }
                        }
                    }
                }

                // 4. Primary CTA button
                item {
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = {
                            val src = selectedImage ?: return@Button
                            val outPath = PlatformBridge.defaultOutputPath(src)
                            val prevPath = if (exportPreviewSheet) {
                                PlatformBridge.defaultPreviewPath(outPath)
                            } else {
                                null
                            }
                            renderState = RenderState.Rendering(0, 48)
                            actionNotice = null
                            contactSheetBitmap = null

                            scope.launch {
                                val res = HoloNative.renderGif(
                                    inputPath = src.path,
                                    outputPath = outPath,
                                    targetWidth = targetWidthPx,
                                    mode = renderMode,
                                    previewPath = prevPath,
                                    onProgress = { done, total ->
                                        renderState = RenderState.Rendering(done, total)
                                    },
                                )
                                res.onSuccess { outcome ->
                                    if (outcome.previewPath != null) {
                                        contactSheetBitmap = PlatformBridge.loadPreviewBitmap(
                                            outcome.previewPath,
                                            maxSide = 920,
                                        )
                                    }
                                    renderState = RenderState.Success(outcome)
                                }.onFailure { err ->
                                    renderState = RenderState.Error(err.message ?: "未知错误")
                                }
                            }
                        },
                        enabled = selectedImage != null && !isRendering,
                        modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().height(50.dp),
                        colors = ButtonDefaults.buttonColors(
                            color = MiuixTheme.colorScheme.primary,
                        ),
                    ) {
                        Text(
                            text = if (isRendering) "正在生成全息闪卡…" else "生成 SAR / UR 全息闪卡 GIF",
                            color = MiuixTheme.colorScheme.onPrimary,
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
