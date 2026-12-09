package dev.holocard.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import dev.holocard.model.SelectedImage
import org.jetbrains.skia.Image as SkiaImage
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.FilenameFilter
import java.util.Locale
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.concurrent.thread

actual object PlatformBridge {
    private val supportedExts = setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "tif", "tiff")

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

    @Volatile
    private var nativeLoaded: Boolean = false

    fun isSupportedFile(file: File): Boolean {
        val nameLower = file.name.lowercase(Locale.ROOT)
        if (nameLower.endsWith("_holo.gif")) return false
        val ext = file.extension.lowercase(Locale.ROOT)
        return ext in supportedExts
    }

    fun inspectFile(file: File): SelectedImage? {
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

    actual fun pickImage(onPicked: (SelectedImage?) -> Unit) {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        if (!os.contains("win") && !os.contains("mac")) {
            thread(isDaemon = true) {
                val (handledZenity, zenityFile) = runLinuxPicker(
                    listOf(
                        "zenity",
                        "--file-selection",
                        "--title=选择要制作全息闪卡的图片",
                        "--file-filter=Images | *.png *.jpg *.jpeg *.webp *.bmp *.gif *.tif *.tiff",
                    ),
                )
                if (handledZenity) {
                    val img = zenityFile?.let(::inspectFile)
                    SwingUtilities.invokeLater { onPicked(img) }
                    return@thread
                }

                val homeDir = System.getProperty("user.home") ?: "."
                val (handledKdialog, kdialogFile) = runLinuxPicker(
                    listOf(
                        "kdialog",
                        "--getopenfilename",
                        homeDir,
                        "*.png *.jpg *.jpeg *.webp *.bmp *.gif *.tif *.tiff",
                    ),
                )
                if (handledKdialog) {
                    val img = kdialogFile?.let(::inspectFile)
                    SwingUtilities.invokeLater { onPicked(img) }
                    return@thread
                }

                SwingUtilities.invokeLater {
                    val chooser = JFileChooser().apply {
                        dialogTitle = "选择要制作全息闪卡的图片"
                        fileFilter = FileNameExtensionFilter(
                            "Image Files",
                            "png", "jpg", "jpeg", "webp", "bmp", "gif", "tif", "tiff",
                        )
                    }
                    val res = chooser.showOpenDialog(null)
                    val picked = if (res == JFileChooser.APPROVE_OPTION) {
                        chooser.selectedFile?.let(::inspectFile)
                    } else {
                        null
                    }
                    onPicked(picked)
                }
            }
            return
        }

        SwingUtilities.invokeLater {
            val dialog = FileDialog(null as Frame?, "选择要制作全息闪卡的图片", FileDialog.LOAD).apply {
                filenameFilter = FilenameFilter { _, name ->
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    ext in supportedExts
                }
                isVisible = true
            }
            val dir = dialog.directory
            val file = dialog.file
            if (dir != null && file != null) {
                onPicked(inspectFile(File(dir, file)))
            } else {
                onPicked(null)
            }
        }
    }

    private fun runLinuxPicker(cmd: List<String>): Pair<Boolean, File?> {
        return try {
            val proc = ProcessBuilder(cmd).redirectErrorStream(false).start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            val code = proc.waitFor()
            if (code == 0 && out.isNotEmpty()) {
                val chosen = File(out.lineSequence().first().trim())
                true to (if (chosen.isFile) chosen else null)
            } else {
                true to null
            }
        } catch (_: Exception) {
            false to null
        }
    }

    actual fun defaultOutputPath(source: SelectedImage): String {
        val srcFile = File(source.path)
        val stem = srcFile.nameWithoutExtension.ifBlank { "card" }
        return File(srcFile.parentFile ?: File("."), "${stem}_holo.gif").absolutePath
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

    actual fun saveOrOpenResult(outputPath: String): String {
        val target = File(outputPath).parentFile ?: return "无效路径"
        return if (openPath(target)) {
            "已打开输出目录: ${target.absolutePath}"
        } else {
            "输出路径: ${target.absolutePath}"
        }
    }

    actual fun shareResult(outputPath: String): Boolean {
        return openPath(File(outputPath))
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
}
