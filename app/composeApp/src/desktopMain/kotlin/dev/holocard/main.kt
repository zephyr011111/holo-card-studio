package dev.holocard

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.holocard.model.SelectedImage
import dev.holocard.platform.PlatformBridge
import org.jetbrains.skia.Image as SkiaImage
import java.awt.Component
import java.awt.Container
import java.awt.RenderingHints
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.awt.dnd.DropTargetEvent
import java.awt.event.ContainerAdapter
import java.awt.event.ContainerEvent
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.Reader
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.util.Locale
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

private const val MAX_DROP_IMAGES = 200
private const val MAX_DROP_DIR_DEPTH = 3

fun main() = application {
    val windowState = rememberWindowState(width = 520.dp, height = 840.dp)
    var dropBatchId by remember { mutableStateOf(0L) }
    var droppedImages by remember { mutableStateOf<List<SelectedImage>>(emptyList()) }
    var isDraggingOver by remember { mutableStateOf(false) }

    val iconBytes = remember { loadAppIconBytes() }
    val windowIcon = remember(iconBytes) {
        iconBytes?.let { bytes ->
            runCatching {
                BitmapPainter(SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap())
            }.getOrNull()
        }
    }

    Window(
        onCloseRequest = ::exitApplication,
        title = "全息闪卡工坊 · HoloCard Studio",
        state = windowState,
        icon = windowIcon,
    ) {
        DisposableEffect(window, iconBytes) {
            if (iconBytes != null) {
                val awtIcons = buildMultiSizeAwtIcons(iconBytes)
                if (awtIcons.isNotEmpty()) {
                    window.iconImages = awtIcons
                }
            }
            val dropAdapter = object : DropTargetAdapter() {
                override fun dragEnter(dtde: DropTargetDragEvent) {
                    if (hasSupportedFlavor(dtde.currentDataFlavors)) {
                        dtde.acceptDrag(DnDConstants.ACTION_COPY)
                        SwingUtilities.invokeLater { isDraggingOver = true }
                    } else {
                        dtde.rejectDrag()
                    }
                }

                override fun dragOver(dtde: DropTargetDragEvent) {
                    if (hasSupportedFlavor(dtde.currentDataFlavors)) {
                        dtde.acceptDrag(DnDConstants.ACTION_COPY)
                    } else {
                        dtde.rejectDrag()
                    }
                }

                override fun dropActionChanged(dtde: DropTargetDragEvent) {
                    if (hasSupportedFlavor(dtde.currentDataFlavors)) {
                        dtde.acceptDrag(DnDConstants.ACTION_COPY)
                    } else {
                        dtde.rejectDrag()
                    }
                }

                override fun dragExit(dte: DropTargetEvent) {
                    SwingUtilities.invokeLater { isDraggingOver = false }
                }

                override fun drop(dtde: DropTargetDropEvent) {
                    SwingUtilities.invokeLater { isDraggingOver = false }
                    var dropAccepted = false
                    try {
                        dtde.acceptDrop(DnDConstants.ACTION_COPY)
                        dropAccepted = true
                        val rawFiles = extractDroppedFiles(dtde.transferable)
                        val supportedFiles = expandSupportedFiles(rawFiles)
                        dtde.dropComplete(supportedFiles.isNotEmpty())

                        if (supportedFiles.isNotEmpty()) {
                            thread(isDaemon = true) {
                                val inspected = supportedFiles.mapNotNull { PlatformBridge.inspectFile(it) }
                                if (inspected.isNotEmpty()) {
                                    SwingUtilities.invokeLater {
                                        droppedImages = inspected
                                        dropBatchId += 1L
                                    }
                                }
                            }
                        }
                    } catch (_: Throwable) {
                        if (dropAccepted) {
                            runCatching { dtde.dropComplete(false) }
                        } else {
                            runCatching { dtde.rejectDrop() }
                        }
                    }
                }
            }

            val installedTargets = mutableListOf<Pair<Component, DropTarget>>()
            val attachedContainers = mutableMapOf<Container, ContainerAdapter>()
            var disposed = false

            fun installOnTree(component: Component) {
                if (disposed) return
                val target = DropTarget(component, DnDConstants.ACTION_COPY_OR_MOVE, dropAdapter, true)
                installedTargets += component to target

                if (component is Container) {
                    if (!attachedContainers.containsKey(component)) {
                        val listener = object : ContainerAdapter() {
                            override fun componentAdded(e: ContainerEvent) {
                                e.child?.let(::installOnTree)
                            }
                        }
                        component.addContainerListener(listener)
                        attachedContainers[component] = listener
                    }
                    component.components.forEach { child ->
                        installOnTree(child)
                    }
                }
            }

            installOnTree(window)
            SwingUtilities.invokeLater {
                if (!disposed) {
                    installOnTree(window)
                }
            }

            onDispose {
                disposed = true
                isDraggingOver = false
                attachedContainers.forEach { (container, listener) ->
                    container.removeContainerListener(listener)
                }
                attachedContainers.clear()
                installedTargets.forEach { (comp, target) ->
                    target.isActive = false
                    if (comp.dropTarget === target) {
                        comp.dropTarget = null
                    }
                }
                installedTargets.clear()
            }
        }

        App(
            externalDropBatchId = dropBatchId,
            externalDropImages = droppedImages,
            isDraggingOver = isDraggingOver,
        )
    }
}

private fun hasSupportedFlavor(flavors: Array<DataFlavor>): Boolean {
    if (flavors.isEmpty()) return true
    return flavors.any { flavor ->
        flavor == DataFlavor.javaFileListFlavor ||
            flavor == DataFlavor.stringFlavor ||
            flavor.mimeType.lowercase(Locale.ROOT).startsWith("text/uri-list")
    }
}

private fun extractDroppedFiles(transferable: Transferable): List<File> {
    if (transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
        val fileList = runCatching {
            @Suppress("UNCHECKED_CAST")
            transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>
        }.getOrNull()
        val files = fileList?.filterIsInstance<File>().orEmpty()
        if (files.isNotEmpty()) {
            return files
        }
    }

    val uriListFlavors = transferable.transferDataFlavors
        .filter { it.mimeType.lowercase(Locale.ROOT).startsWith("text/uri-list") }
        .sortedBy { flavor ->
            when {
                flavor.representationClass == String::class.java -> 0
                Reader::class.java.isAssignableFrom(flavor.representationClass) -> 1
                InputStream::class.java.isAssignableFrom(flavor.representationClass) -> 2
                else -> 3
            }
        }

    for (flavor in uriListFlavors) {
        val text = readTransferText(transferable, flavor)
        if (!text.isNullOrBlank()) {
            val parsed = parseUriListText(text)
            if (parsed.isNotEmpty()) {
                return parsed
            }
        }
    }

    if (transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) {
        val text = runCatching {
            transferable.getTransferData(DataFlavor.stringFlavor) as? String
        }.getOrNull()
        if (!text.isNullOrBlank()) {
            val parsed = parseUriListText(text)
            if (parsed.isNotEmpty()) {
                return parsed
            }
        }
    }

    return emptyList()
}

private fun readTransferText(transferable: Transferable, flavor: DataFlavor): String? {
    return runCatching {
        when (val data = transferable.getTransferData(flavor)) {
            is String -> data
            is Reader -> data.use { it.readText() }
            is InputStream -> data.use { it.bufferedReader(Charsets.UTF_8).readText() }
            is ByteBuffer -> {
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                String(bytes, Charsets.UTF_8)
            }
            else -> null
        }
    }.getOrNull()
}

private fun parseUriListText(text: String): List<File> {
    return text.lineSequence()
        .mapNotNull(::parseLineToFile)
        .filter { it.exists() }
        .toList()
}

private fun parseLineToFile(rawLine: String): File? {
    val line = rawLine.trim()
    if (line.isEmpty() || line.startsWith("#")) return null
    if (line.startsWith("file:", ignoreCase = true)) {
        val fromUri = runCatching {
            val uri = URI(line)
            if (uri.authority.equals("localhost", ignoreCase = true)) {
                File(uri.path)
            } else {
                File(uri)
            }
        }.getOrNull()
        if (fromUri != null) return fromUri

        val stripped = line.substringAfter("://", "")
            .ifEmpty { line.substringAfter(":", "") }
        val withoutHost = if (stripped.startsWith("localhost/", ignoreCase = true)) {
            stripped.removePrefix("localhost")
        } else {
            stripped
        }
        val decoded = runCatching { URLDecoder.decode(withoutHost, "UTF-8") }.getOrDefault(withoutHost)
        return File(decoded)
    }
    return File(line)
}

private fun expandSupportedFiles(rawFiles: List<File>): List<File> {
    val seen = LinkedHashSet<String>()
    val result = ArrayList<File>()

    fun addIfSupported(file: File) {
        if (result.size >= MAX_DROP_IMAGES) return
        if (!file.isFile || !PlatformBridge.isSupportedFile(file)) return
        val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        if (seen.add(key)) {
            result += file
        }
    }

    for (entry in rawFiles) {
        if (result.size >= MAX_DROP_IMAGES) break
        if (entry.isFile) {
            addIfSupported(entry)
        } else if (entry.isDirectory) {
            entry.walkTopDown()
                .maxDepth(MAX_DROP_DIR_DEPTH)
                .filter { it.isFile && PlatformBridge.isSupportedFile(it) }
                .sortedBy { it.absolutePath }
                .forEach { file ->
                    if (result.size < MAX_DROP_IMAGES) {
                        addIfSupported(file)
                    }
                }
        }
    }
    return result
}

private fun loadAppIconBytes(): ByteArray? {
    return runCatching {
        PlatformBridge::class.java.getResourceAsStream("/icons/app_icon.png")?.use { it.readBytes() }
    }.getOrNull()
}

private fun buildMultiSizeAwtIcons(iconBytes: ByteArray): List<BufferedImage> {
    val base = runCatching { ImageIO.read(ByteArrayInputStream(iconBytes)) }.getOrNull() ?: return emptyList()
    val sizes = listOf(16, 24, 32, 48, 64, 128, 256)
    return sizes.map { size ->
        val scaled = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g2 = scaled.createGraphics()
        try {
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.drawImage(base, 0, 0, size, size, null)
        } finally {
            g2.dispose()
        }
        scaled
    }
}
