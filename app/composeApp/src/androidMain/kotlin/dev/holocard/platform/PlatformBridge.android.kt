package dev.holocard.platform

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import dev.holocard.model.AppSettings
import dev.holocard.model.HighlightEffect
import dev.holocard.model.HoloPattern
import dev.holocard.model.MetalTone
import dev.holocard.model.OutputDirectory
import dev.holocard.model.RenderMode
import dev.holocard.model.SelectedImage
import java.io.File
import java.lang.ref.WeakReference
import kotlin.concurrent.thread

actual object PlatformBridge {
    private const val PREFS_NAME = "holo_card_prefs"
    private const val KEY_OUTPUT_TREE_URI = "output_tree_uri"
    private const val KEY_OUTPUT_TREE_NAME = "output_tree_name"
    private const val KEY_RENDER_MODE = "render_mode"
    private const val KEY_TARGET_WIDTH = "target_width"
    private const val KEY_EXPORT_PREVIEW_SHEET = "export_preview_sheet"
    private const val KEY_DARK_MODE_OVERRIDE = "dark_mode_override"
    private const val KEY_HOLO_PATTERN = "holo_pattern"
    private const val KEY_METAL_TONE = "metal_tone"
    private const val KEY_HIGHLIGHT_EFFECT = "highlight_effect"

    actual val platformName: String = "Android"
    actual val supportsDragAndDrop: Boolean = false
    actual val defaultOutputDescription: String = "自动写入相册 Pictures/HoloCard"
    actual val cleansInputAfterRender: Boolean = true

    private var activityRef: WeakReference<ComponentActivity>? = null
    private var imagePickerLauncher: ActivityResultLauncher<String>? = null
    private var dirPickerLauncher: ActivityResultLauncher<Uri?>? = null
    private var pendingImagesCallback: ((List<SelectedImage>) -> Unit)? = null
    private var pendingDirCallback: ((OutputDirectory?) -> Unit)? = null

    @Volatile
    private var nativeLoaded: Boolean = false

    fun attach(
        activity: ComponentActivity,
        imageLauncher: ActivityResultLauncher<String>,
        dirLauncher: ActivityResultLauncher<Uri?>,
    ) {
        activityRef = WeakReference(activity)
        imagePickerLauncher = imageLauncher
        dirPickerLauncher = dirLauncher
    }

    fun detach() {
        pendingImagesCallback = null
        pendingDirCallback = null
        imagePickerLauncher = null
        dirPickerLauncher = null
        activityRef = null
    }

    fun cleanupAllCache(activity: ComponentActivity) {
        val cacheDir = activity.cacheDir
        thread(isDaemon = true) {
            runCatching {
                File(cacheDir, "holo_input").listFiles()?.forEach { it.deleteRecursively() }
                File(cacheDir, "holo_output").listFiles()?.forEach { it.deleteRecursively() }
            }
        }
    }

    fun handlePickedUris(activity: ComponentActivity, uris: List<Uri>) {
        val cb = pendingImagesCallback
        pendingImagesCallback = null
        if (cb == null) return
        if (uris.isEmpty()) {
            cb(emptyList())
            return
        }

        thread(isDaemon = true) {
            val selected = uris.mapNotNull { uri -> copyUriToCache(activity, uri) }
            activity.runOnUiThread { cb(selected) }
        }
    }

    fun handlePickedOutputTree(activity: ComponentActivity, treeUri: Uri?) {
        val cb = pendingDirCallback
        pendingDirCallback = null
        if (cb == null) return
        if (treeUri == null) {
            cb(null)
            return
        }

        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            activity.contentResolver.takePersistableUriPermission(treeUri, flags)
        }
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        val displayName = formatTreeDisplayName(docId, treeUri)
        val uriString = treeUri.toString()

        activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_OUTPUT_TREE_URI, uriString)
            .putString(KEY_OUTPUT_TREE_NAME, displayName)
            .apply()

        cb(OutputDirectory(uriOrPath = uriString, displayName = displayName))
    }

    private fun formatTreeDisplayName(docId: String, uri: Uri): String {
        if (docId.startsWith("primary:", ignoreCase = true)) {
            val sub = docId.substringAfter(':').trimStart('/')
            return if (sub.isEmpty()) "内部存储" else "内部存储/$sub"
        }
        if (docId.contains(':')) {
            val volume = docId.substringBefore(':')
            val sub = docId.substringAfter(':').trimStart('/')
            return if (sub.isEmpty()) volume else "$volume/$sub"
        }
        return uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "自定义目录"
    }

    private fun copyUriToCache(activity: ComponentActivity, uri: Uri): SelectedImage? {
        val displayName = queryDisplayName(activity, uri) ?: "picked_image.png"
        val inputDir = File(activity.cacheDir, "holo_input").apply { mkdirs() }
        val safeName = displayName.replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
        val destFile = File(inputDir, "${System.nanoTime()}_$safeName")

        return runCatching {
            activity.contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { out -> input.copyTo(out) }
            } ?: return null

            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(destFile.absolutePath, opts)
            SelectedImage(
                path = destFile.absolutePath,
                displayName = displayName,
                width = opts.outWidth.coerceAtLeast(1),
                height = opts.outHeight.coerceAtLeast(1),
                sizeBytes = destFile.length(),
            )
        }.getOrNull()
    }

    private fun queryDisplayName(activity: ComponentActivity, uri: Uri): String? {
        return activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }

    actual fun ensureNativeLoaded() {
        if (!nativeLoaded) {
            System.loadLibrary("holo_core")
            nativeLoaded = true
        }
    }

    actual fun pickImages(onPicked: (List<SelectedImage>) -> Unit) {
        val launcher = imagePickerLauncher
        if (launcher == null) {
            onPicked(emptyList())
            return
        }
        pendingImagesCallback = onPicked
        launcher.launch("image/*")
    }

    actual fun pickOutputDirectory(onPicked: (OutputDirectory?) -> Unit) {
        val launcher = dirPickerLauncher
        if (launcher == null) {
            onPicked(null)
            return
        }
        pendingDirCallback = onPicked
        val initialUri = savedOutputDirectory()?.uriOrPath?.let { runCatching { Uri.parse(it) }.getOrNull() }
        launcher.launch(initialUri)
    }

    actual fun savedOutputDirectory(): OutputDirectory? {
        val act = activityRef?.get() ?: return null
        val prefs = act.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val uriStr = prefs.getString(KEY_OUTPUT_TREE_URI, null) ?: return null
        val savedUri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: run {
            clearSavedOutputDirectory()
            return null
        }
        val hasWritePerm = act.contentResolver.persistedUriPermissions.any {
            it.uri == savedUri && it.isWritePermission
        }
        if (!hasWritePerm) {
            clearSavedOutputDirectory()
            return null
        }
        val storedName = prefs.getString(KEY_OUTPUT_TREE_NAME, null)
        val name = storedName?.takeIf { it.isNotBlank() } ?: run {
            val docId = runCatching { DocumentsContract.getTreeDocumentId(savedUri) }.getOrNull().orEmpty()
            formatTreeDisplayName(docId, savedUri)
        }
        return OutputDirectory(uriOrPath = uriStr, displayName = name)
    }

    actual fun clearSavedOutputDirectory() {
        val act = activityRef?.get() ?: return
        act.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_OUTPUT_TREE_URI)
            .remove(KEY_OUTPUT_TREE_NAME)
            .apply()
    }

    actual fun prepareOutputPath(source: SelectedImage, outputDir: OutputDirectory?, suffix: String): String {
        val act = activityRef?.get()
        val baseDir: File = if (act != null) {
            File(act.cacheDir, "holo_output/${System.nanoTime()}")
        } else {
            File(source.path).parentFile ?: File(".")
        }
        baseDir.mkdirs()
        val rawStem = source.displayName.substringBeforeLast('.').ifBlank { "card" }
        val safeStem = rawStem.replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
        return File(baseDir, "${safeStem}${suffix}_holo.gif").absolutePath
    }

    actual fun defaultPreviewPath(outputPath: String): String {
        val f = File(outputPath)
        val stem = f.nameWithoutExtension
        return File(f.parentFile ?: File("."), "${stem}_preview.png").absolutePath
    }

    actual fun fileSizeBytes(path: String): Long = File(path).length()

    actual fun loadPreviewBitmap(path: String, maxSide: Int): ImageBitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / sample > maxSide) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
        }.getOrNull()
    }

    actual fun finalizeExport(
        source: SelectedImage,
        tempGifPath: String,
        tempPreviewPath: String?,
        outputDir: OutputDirectory?,
    ): Result<FinalizedExport> {
        val act = activityRef?.get()
            ?: return Result.failure(IllegalStateException("无法访问应用上下文"))
        val gifFile = File(tempGifPath)
        if (!gifFile.exists()) {
            return Result.failure(IllegalStateException("找不到生成的 GIF 文件"))
        }
        val gifSize = gifFile.length()

        return runCatching {
            if (outputDir != null) {
                exportToSafDirectory(act, gifFile, tempPreviewPath, outputDir, gifSize)
            } else {
                exportToMediaStoreOrAppDir(act, gifFile, tempPreviewPath, gifSize)
            }
        }
    }

    private fun exportToSafDirectory(
        act: ComponentActivity,
        gifFile: File,
        tempPreviewPath: String?,
        outputDir: OutputDirectory,
        gifSize: Long,
    ): FinalizedExport {
        val resolver = act.contentResolver
        val treeUri = Uri.parse(outputDir.uriOrPath)
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)

        val createdGifUri = DocumentsContract.createDocument(
            resolver,
            parentDocUri,
            "image/gif",
            gifFile.name,
        ) ?: error("无法在自定义目录创建文件")

        resolver.openOutputStream(createdGifUri)?.use { out ->
            gifFile.inputStream().use { inp -> inp.copyTo(out) }
        } ?: error("无法写入自定义目录文件流")

        val previewFile = tempPreviewPath?.let(::File)?.takeIf { it.exists() }
        if (previewFile != null) {
            runCatching {
                val createdPreviewUri = DocumentsContract.createDocument(
                    resolver,
                    parentDocUri,
                    "image/png",
                    previewFile.name,
                )
                if (createdPreviewUri != null) {
                    resolver.openOutputStream(createdPreviewUri)?.use { out ->
                        previewFile.inputStream().use { inp -> inp.copyTo(out) }
                    }
                }
            }
        }

        val uriStr = createdGifUri.toString()
        return FinalizedExport(
            outputDisplayPath = "${outputDir.displayName}/${gifFile.name}",
            shareTarget = uriStr,
            openTarget = uriStr,
            fileSizeBytes = gifSize,
        )
    }

    private fun exportToMediaStoreOrAppDir(
        act: ComponentActivity,
        gifFile: File,
        tempPreviewPath: String?,
        gifSize: Long,
    ): FinalizedExport {
        val mediaResult = runCatching {
            writeMediaStoreImage(act, gifFile, "image/gif")
        }.getOrNull()

        if (mediaResult != null) {
            val previewFile = tempPreviewPath?.let(::File)?.takeIf { it.exists() }
            if (previewFile != null) {
                runCatching {
                    writeMediaStoreImage(act, previewFile, "image/png")
                }
            }
            val uriStr = mediaResult.toString()
            return FinalizedExport(
                outputDisplayPath = "相册 Pictures/HoloCard/${gifFile.name}",
                shareTarget = uriStr,
                openTarget = uriStr,
                fileSizeBytes = gifSize,
            )
        }

        val fallbackDir = File(act.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: act.filesDir, "HoloCard").apply {
            mkdirs()
        }
        val destGif = File(fallbackDir, gifFile.name)
        gifFile.inputStream().use { inp ->
            destGif.outputStream().use { out -> inp.copyTo(out) }
        }
        val previewFile = tempPreviewPath?.let(::File)?.takeIf { it.exists() }
        if (previewFile != null) {
            runCatching {
                val destPrev = File(fallbackDir, previewFile.name)
                previewFile.inputStream().use { inp ->
                    destPrev.outputStream().use { out -> inp.copyTo(out) }
                }
            }
        }
        val contentUri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", destGif)
        val uriStr = contentUri.toString()
        return FinalizedExport(
            outputDisplayPath = destGif.absolutePath,
            shareTarget = uriStr,
            openTarget = uriStr,
            fileSizeBytes = gifSize,
        )
    }

    private fun writeMediaStoreImage(act: ComponentActivity, file: File, mimeType: String): Uri {
        val resolver = act.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/HoloCard")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert returned null")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { inp -> inp.copyTo(out) }
            } ?: error("MediaStore outputStream returned null")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        return uri
    }

    actual fun cleanupTempFiles(paths: List<String>) {
        val act = activityRef?.get() ?: return
        val cacheRoot = runCatching { act.cacheDir.canonicalFile }.getOrNull() ?: return
        val cachePrefix = cacheRoot.path + File.separator
        val outputRoot = runCatching { File(cacheRoot, "holo_output").canonicalFile }.getOrNull()

        for (rawPath in paths) {
            if (rawPath.isBlank()) continue
            runCatching {
                val target = File(rawPath).canonicalFile
                if (!target.path.startsWith(cachePrefix)) return@runCatching
                if (target.isFile) {
                    target.delete()
                }
                val parent = target.parentFile
                if (
                    parent != null &&
                    outputRoot != null &&
                    parent.path.startsWith(outputRoot.path + File.separator) &&
                    parent.listFiles()?.isEmpty() == true
                ) {
                    parent.delete()
                }
            }
        }
    }

    actual fun openOutputLocation(target: String): String {
        val act = activityRef?.get() ?: return "无法访问应用上下文"
        val uri = resolveShareUri(act, target) ?: return "无效的输出位置"
        val opened = runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "image/gif")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            act.startActivity(Intent.createChooser(intent, "查看全息闪卡 GIF"))
            true
        }.getOrDefault(false)

        return if (opened) {
            "已打开全息闪卡 GIF"
        } else {
            "已保存至目标位置，可在相册或文件管理器中查看"
        }
    }

    actual fun shareResult(target: String): Boolean {
        return shareResults(listOf(target))
    }

    actual fun shareResults(targets: List<String>): Boolean {
        val act = activityRef?.get() ?: return false
        val uris = targets.mapNotNull { resolveShareUri(act, it) }
        if (uris.isEmpty()) return false

        return runCatching {
            val clip = ClipData.newUri(act.contentResolver, "HoloCard GIF", uris.first())
            for (i in 1 until uris.size) {
                clip.addItem(ClipData.Item(uris[i]))
            }

            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = "image/gif"
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "image/gif"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            act.startActivity(Intent.createChooser(intent, "分享全息闪卡 GIF"))
            true
        }.getOrDefault(false)
    }

    private fun resolveShareUri(act: ComponentActivity, target: String): Uri? {
        if (target.isBlank()) return null
        if (target.startsWith("content://") || target.startsWith("file://")) {
            return runCatching { Uri.parse(target) }.getOrNull()
        }
        val file = File(target)
        if (!file.exists()) return null
        return runCatching {
            FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", file)
        }.getOrNull()
    }

    actual fun loadSettings(): AppSettings {
        val act = activityRef?.get() ?: return AppSettings()
        return runCatching {
            val prefs = act.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val darkInt = prefs.getInt(KEY_DARK_MODE_OVERRIDE, -1)
            val darkOverride = when (darkInt) {
                0 -> false
                1 -> true
                else -> null
            }
            AppSettings(
                renderMode = RenderMode.fromCode(prefs.getInt(KEY_RENDER_MODE, RenderMode.AUTO.code)),
                targetWidthPx = prefs.getInt(KEY_TARGET_WIDTH, 460).coerceIn(240, 640),
                exportPreviewSheet = prefs.getBoolean(KEY_EXPORT_PREVIEW_SHEET, true),
                darkModeOverride = darkOverride,
                holoPattern = HoloPattern.fromCode(prefs.getInt(KEY_HOLO_PATTERN, HoloPattern.AUTO.code)),
                metalTone = MetalTone.fromCode(prefs.getInt(KEY_METAL_TONE, MetalTone.AUTO.code)),
                highlightEffect = HighlightEffect.fromCode(
                    prefs.getInt(KEY_HIGHLIGHT_EFFECT, HighlightEffect.AUTO.code),
                ),
            )
        }.getOrDefault(AppSettings())
    }

    actual fun saveSettings(settings: AppSettings) {
        val act = activityRef?.get() ?: return
        runCatching {
            val darkInt = when (settings.darkModeOverride) {
                true -> 1
                false -> 0
                null -> -1
            }
            act.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_RENDER_MODE, settings.renderMode.code)
                .putInt(KEY_TARGET_WIDTH, settings.targetWidthPx.coerceIn(240, 640))
                .putBoolean(KEY_EXPORT_PREVIEW_SHEET, settings.exportPreviewSheet)
                .putInt(KEY_DARK_MODE_OVERRIDE, darkInt)
                .putInt(KEY_HOLO_PATTERN, settings.holoPattern.code)
                .putInt(KEY_METAL_TONE, settings.metalTone.code)
                .putInt(KEY_HIGHLIGHT_EFFECT, settings.highlightEffect.code)
                .apply()
        }
    }
}
