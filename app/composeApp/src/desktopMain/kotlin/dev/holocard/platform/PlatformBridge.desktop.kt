package dev.holocard.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import dev.holocard.model.AppSettings
import dev.holocard.model.HighlightEffect
import dev.holocard.model.HoloPattern
import dev.holocard.model.MetalTone
import dev.holocard.model.OutputDirectory
import dev.holocard.model.RenderMode
import dev.holocard.model.SelectedImage
import org.jetbrains.skia.Image as SkiaImage
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.FilenameFilter
import java.util.Locale
import java.util.prefs.Preferences
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.concurrent.thread

actual object PlatformBridge {
    private val supportedExts = setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "tif", "tiff")
    private const val PREF_NODE = "dev/holocard/studio"
    private const val PREF_OUTPUT_DIR = "output_dir"
    private const val PREF_RENDER_MODE = "render_mode"
    private const val PREF_TARGET_WIDTH = "target_width"
    private const val PREF_EXPORT_PREVIEW_SHEET = "export_preview_sheet"
    private const val PREF_DARK_MODE_OVERRIDE = "dark_mode_override"
    private const val PREF_HOLO_PATTERN = "holo_pattern"
    private const val PREF_METAL_TONE = "metal_tone"
    private const val PREF_HIGHLIGHT_EFFECT = "highlight_effect"

    actual val platformName: String
        get() {
            val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
            return when {
                os.contains("win") -> "Windows"
                os.contains("mac") -> "macOS"
                else -> "Linux"
            }
        }

    actual val supportsDragAndDrop: Boolean = true
    actual val defaultOutputDescription: String = "各自原图所在目录"
    actual val cleansInputAfterRender: Boolean = false

    @Volatile
    private var nativeLoaded: Boolean = false

    fun isSupportedFile(file: File): Boolean {
        val nameLower = file.name.lowercase(Locale.ROOT)
        if (nameLower.endsWith("_holo.gif") || nameLower.endsWith("_holo_preview.png")) return false
        val ext = file.extension.lowercase(Locale.ROOT)
        return ext in supportedExts
    }

    fun inspectFile(file: File): SelectedImage? {
        if (!file.isFile) return null
        return runCatching {
            val bytes = file.readBytes()
            val decoded = runCatching { SkiaImage.makeFromEncoded(bytes) }.getOrNull()
            val (w, h) = if (decoded != null) {
                decoded.width to decoded.height
            } else {
                val bi = ImageIO.read(file)
                (bi?.width ?: 512) to (bi?.height ?: 512)
            }
            SelectedImage(
                path = file.absolutePath,
                displayName = file.name,
                width = w.coerceAtLeast(1),
                height = h.coerceAtLeast(1),
                sizeBytes = file.length(),
            )
        }.getOrNull()
    }

    actual fun ensureNativeLoaded() {
        if (nativeLoaded) return
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
        val (platformDir, libName) = when {
            os.contains("win") -> "windows-x64" to "holo_core.dll"
            os.contains("mac") -> {
                val macArch = if (arch.contains("aarch64") || arch.contains("arm")) "macos-arm64" else "macos-x64"
                macArch to "libholo_core.dylib"
            }
            else -> {
                val linArch = if (arch.contains("aarch64") || arch.contains("arm")) "linux-arm64" else "linux-x64"
                linArch to "libholo_core.so"
            }
        }

        val resourcePath = "/native/$platformDir/$libName"
        val stream = PlatformBridge::class.java.getResourceAsStream(resourcePath)
        if (stream != null) {
            val tempDir = File(System.getProperty("java.io.tmpdir"), "holo_core_native").apply { mkdirs() }
            val outLib = File(tempDir, libName)
            stream.use { inp -> outLib.outputStream().use { out -> inp.copyTo(out) } }
            System.load(outLib.absolutePath)
        } else {
            System.loadLibrary("holo_core")
        }
        nativeLoaded = true
    }

    actual fun pickImages(onPicked: (List<SelectedImage>) -> Unit) {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        if (!os.contains("win") && !os.contains("mac")) {
            thread(isDaemon = true) {
                val (handledZenity, zenityFiles) = runLinuxMultiPicker(
                    listOf(
                        "zenity",
                        "--file-selection",
                        "--multiple",
                        "--separator=\n",
                        "--title=选择要制作全息闪卡的图片（可多选）",
                        "--file-filter=Images | *.png *.jpg *.jpeg *.webp *.bmp *.gif *.tif *.tiff",
                    ),
                )
                if (handledZenity) {
                    val images = zenityFiles.filter(::isSupportedFile).mapNotNull(::inspectFile)
                    SwingUtilities.invokeLater { onPicked(images) }
                    return@thread
                }

                val homeDir = System.getProperty("user.home") ?: "."
                val (handledKdialog, kdialogFiles) = runLinuxMultiPicker(
                    listOf(
                        "kdialog",
                        "--getopenfilename",
                        homeDir,
                        "*.png *.jpg *.jpeg *.webp *.bmp *.gif *.tif *.tiff",
                        "--multiple",
                        "--separate-output",
                    ),
                )
                if (handledKdialog) {
                    val images = kdialogFiles.filter(::isSupportedFile).mapNotNull(::inspectFile)
                    SwingUtilities.invokeLater { onPicked(images) }
                    return@thread
                }

                SwingUtilities.invokeLater {
                    val chooser = JFileChooser().apply {
                        dialogTitle = "选择要制作全息闪卡的图片（可多选）"
                        isMultiSelectionEnabled = true
                        fileFilter = FileNameExtensionFilter(
                            "Image Files",
                            "png", "jpg", "jpeg", "webp", "bmp", "gif", "tif", "tiff",
                        )
                    }
                    val res = chooser.showOpenDialog(null)
                    val files = if (res == JFileChooser.APPROVE_OPTION) {
                        chooser.selectedFiles?.toList().orEmpty().ifEmpty {
                            listOfNotNull(chooser.selectedFile)
                        }
                    } else {
                        emptyList()
                    }
                    thread(isDaemon = true) {
                        val images = files.filter { it.isFile && isSupportedFile(it) }.mapNotNull(::inspectFile)
                        SwingUtilities.invokeLater { onPicked(images) }
                    }
                }
            }
            return
        }

        SwingUtilities.invokeLater {
            val dialog = FileDialog(null as Frame?, "选择要制作全息闪卡的图片（可多选）", FileDialog.LOAD).apply {
                isMultipleMode = true
                filenameFilter = FilenameFilter { _, name ->
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    ext in supportedExts
                }
                isVisible = true
            }
            val files = dialog.files?.toList().orEmpty().ifEmpty {
                val dir = dialog.directory
                val file = dialog.file
                if (dir != null && file != null) listOf(File(dir, file)) else emptyList()
            }
            thread(isDaemon = true) {
                val images = files.filter { it.isFile && isSupportedFile(it) }.mapNotNull(::inspectFile)
                SwingUtilities.invokeLater { onPicked(images) }
            }
        }
    }

    actual fun pickOutputDirectory(onPicked: (OutputDirectory?) -> Unit) {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        if (!os.contains("win") && !os.contains("mac")) {
            thread(isDaemon = true) {
                val (handledZenity, zenityDir) = runLinuxDirectoryPicker(
                    listOf(
                        "zenity",
                        "--file-selection",
                        "--directory",
                        "--title=选择全息闪卡输出目录",
                    ),
                )
                if (handledZenity) {
                    val result = zenityDir?.let(::persistDirectory)
                    SwingUtilities.invokeLater { onPicked(result) }
                    return@thread
                }

                val homeDir = System.getProperty("user.home") ?: "."
                val (handledKdialog, kdialogDir) = runLinuxDirectoryPicker(
                    listOf(
                        "kdialog",
                        "--getexistingdirectory",
                        homeDir,
                    ),
                )
                if (handledKdialog) {
                    val result = kdialogDir?.let(::persistDirectory)
                    SwingUtilities.invokeLater { onPicked(result) }
                    return@thread
                }

                SwingUtilities.invokeLater {
                    val chosen = showSwingDirectoryChooser()
                    onPicked(chosen?.let(::persistDirectory))
                }
            }
            return
        }

        SwingUtilities.invokeLater {
            val chosen = showSwingDirectoryChooser()
            onPicked(chosen?.let(::persistDirectory))
        }
    }

    private fun showSwingDirectoryChooser(): File? {
        val initial = savedOutputDirectory()?.uriOrPath?.let(::File)?.takeIf { it.isDirectory }
        val chooser = JFileChooser(initial).apply {
            dialogTitle = "选择全息闪卡输出目录"
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            isAcceptAllFileFilterUsed = false
        }
        val res = chooser.showOpenDialog(null)
        return if (res == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile?.takeIf { it.isDirectory }
        } else {
            null
        }
    }

    private fun persistDirectory(dir: File): OutputDirectory? {
        if (!dir.isDirectory) return null
        val absPath = dir.absolutePath
        runCatching {
            Preferences.userRoot().node(PREF_NODE).put(PREF_OUTPUT_DIR, absPath)
        }
        return OutputDirectory(uriOrPath = absPath, displayName = absPath)
    }

    actual fun savedOutputDirectory(): OutputDirectory? {
        val savedPath = runCatching {
            Preferences.userRoot().node(PREF_NODE).get(PREF_OUTPUT_DIR, null)
        }.getOrNull() ?: return null
        val dir = File(savedPath)
        if (!dir.isDirectory) {
            clearSavedOutputDirectory()
            return null
        }
        return OutputDirectory(uriOrPath = dir.absolutePath, displayName = dir.absolutePath)
    }

    actual fun clearSavedOutputDirectory() {
        runCatching {
            Preferences.userRoot().node(PREF_NODE).remove(PREF_OUTPUT_DIR)
        }
    }

    private fun runLinuxMultiPicker(cmd: List<String>): Pair<Boolean, List<File>> {
        return try {
            val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            val code = proc.waitFor()
            if (code == 0 && out.isNotEmpty()) {
                val files = out.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map(::File)
                    .filter { it.isFile }
                    .toList()
                true to files
            } else {
                true to emptyList()
            }
        } catch (_: Exception) {
            false to emptyList()
        }
    }

    private fun runLinuxDirectoryPicker(cmd: List<String>): Pair<Boolean, File?> {
        return try {
            val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            val code = proc.waitFor()
            if (code == 0 && out.isNotEmpty()) {
                val chosen = File(out.lineSequence().first().trim())
                true to (if (chosen.isDirectory) chosen else null)
            } else {
                true to null
            }
        } catch (_: Exception) {
            false to null
        }
    }

    actual fun prepareOutputPath(source: SelectedImage, outputDir: OutputDirectory?, suffix: String): String {
        val srcFile = File(source.path)
        val stem = srcFile.nameWithoutExtension.ifBlank { "card" }
        val customDir = outputDir?.uriOrPath?.takeIf { it.isNotBlank() }?.let(::File)
        val targetDir = if (customDir != null) {
            customDir.apply { mkdirs() }
        } else {
            srcFile.parentFile ?: File(".")
        }
        return File(targetDir, "${stem}${suffix}_holo.gif").absolutePath
    }

    actual fun defaultPreviewPath(outputPath: String): String {
        val f = File(outputPath)
        return File(f.parentFile ?: File("."), "${f.nameWithoutExtension}_preview.png").absolutePath
    }

    actual fun fileSizeBytes(path: String): Long = File(path).length()

    actual fun loadPreviewBitmap(path: String, maxSide: Int): ImageBitmap? {
        return runCatching {
            val bytes = File(path).readBytes()
            SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
        }.getOrNull()
    }

    actual fun finalizeExport(
        source: SelectedImage,
        tempGifPath: String,
        tempPreviewPath: String?,
        outputDir: OutputDirectory?,
    ): Result<FinalizedExport> {
        val outFile = File(tempGifPath)
        if (!outFile.exists()) {
            return Result.failure(IllegalStateException("找不到生成的 GIF 文件: $tempGifPath"))
        }
        val parentDir = outFile.parentFile?.absolutePath ?: outFile.absolutePath
        return Result.success(
            FinalizedExport(
                outputDisplayPath = outFile.absolutePath,
                shareTarget = outFile.absolutePath,
                openTarget = parentDir,
                fileSizeBytes = outFile.length(),
            ),
        )
    }

    actual fun cleanupTempFiles(paths: List<String>) {
        // Desktop outputs directly to the target directory; never delete user files.
    }

    actual fun openOutputLocation(target: String): String {
        val file = File(target)
        val dir = if (file.isDirectory) file else (file.parentFile ?: return "无效路径")
        return if (openPath(dir)) {
            "已打开输出目录: ${dir.absolutePath}"
        } else {
            "输出路径: ${dir.absolutePath}"
        }
    }

    actual fun shareResult(target: String): Boolean {
        return openPath(File(target))
    }

    actual fun shareResults(targets: List<String>): Boolean {
        val latest = targets.lastOrNull() ?: return false
        return shareResult(latest)
    }

    private fun openPath(file: File): Boolean {
        if (!file.exists()) return false
        val desktopOk = runCatching {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(file)
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (desktopOk) return true

        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        if (!os.contains("win") && !os.contains("mac")) {
            return runCatching {
                ProcessBuilder("xdg-open", file.absolutePath).start()
                true
            }.getOrDefault(false)
        }
        return false
    }

    actual fun loadSettings(): AppSettings {
        return runCatching {
            val prefs = Preferences.userRoot().node(PREF_NODE)
            val darkInt = prefs.getInt(PREF_DARK_MODE_OVERRIDE, -1)
            val darkOverride = when (darkInt) {
                0 -> false
                1 -> true
                else -> null
            }
            AppSettings(
                renderMode = RenderMode.fromCode(prefs.getInt(PREF_RENDER_MODE, RenderMode.AUTO.code)),
                targetWidthPx = prefs.getInt(PREF_TARGET_WIDTH, 460).coerceIn(240, 640),
                exportPreviewSheet = prefs.getBoolean(PREF_EXPORT_PREVIEW_SHEET, true),
                darkModeOverride = darkOverride,
                holoPattern = HoloPattern.fromCode(prefs.getInt(PREF_HOLO_PATTERN, HoloPattern.AUTO.code)),
                metalTone = MetalTone.fromCode(prefs.getInt(PREF_METAL_TONE, MetalTone.AUTO.code)),
                highlightEffect = HighlightEffect.fromCode(
                    prefs.getInt(PREF_HIGHLIGHT_EFFECT, HighlightEffect.AUTO.code),
                ),
            )
        }.getOrDefault(AppSettings())
    }

    actual fun saveSettings(settings: AppSettings) {
        runCatching {
            val prefs = Preferences.userRoot().node(PREF_NODE)
            val darkInt = when (settings.darkModeOverride) {
                true -> 1
                false -> 0
                null -> -1
            }
            prefs.putInt(PREF_RENDER_MODE, settings.renderMode.code)
            prefs.putInt(PREF_TARGET_WIDTH, settings.targetWidthPx.coerceIn(240, 640))
            prefs.putBoolean(PREF_EXPORT_PREVIEW_SHEET, settings.exportPreviewSheet)
            prefs.putInt(PREF_DARK_MODE_OVERRIDE, darkInt)
            prefs.putInt(PREF_HOLO_PATTERN, settings.holoPattern.code)
            prefs.putInt(PREF_METAL_TONE, settings.metalTone.code)
            prefs.putInt(PREF_HIGHLIGHT_EFFECT, settings.highlightEffect.code)
            prefs.flush()
        }
    }
}
