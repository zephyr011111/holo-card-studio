package dev.holocard.platform

import android.content.ContentValues
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import dev.holocard.model.SelectedImage
import java.io.File
import java.lang.ref.WeakReference
import kotlin.concurrent.thread

actual object PlatformBridge {
    actual val platformName: String = "Android"
    actual val supportsDragAndDrop: Boolean = false

    private var activityRef: WeakReference<ComponentActivity>? = null
    private var pickerLauncher: ActivityResultLauncher<String>? = null
    private var pendingCallback: ((SelectedImage?) -> Unit)? = null

    @Volatile
    private var nativeLoaded: Boolean = false

    fun attach(activity: ComponentActivity, launcher: ActivityResultLauncher<String>) {
        activityRef = WeakReference(activity)
        pickerLauncher = launcher
    }

    fun detach() {
        pendingCallback = null
        pickerLauncher = null
        activityRef = null
    }

    fun handlePickedUri(activity: ComponentActivity, uri: Uri?) {
        val cb = pendingCallback
        pendingCallback = null
        if (cb == null) return
        if (uri == null) {
            cb(null)
            return
        }

        thread {
            val selected = copyUriToCache(activity, uri)
            activity.runOnUiThread { cb(selected) }
        }
    }

    private fun copyUriToCache(activity: ComponentActivity, uri: Uri): SelectedImage? {
        val displayName = queryDisplayName(activity, uri) ?: "picked_image.png"
        val inputDir = File(activity.cacheDir, "holo_input").apply { mkdirs() }
        val safeName = displayName.replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
        val destFile = File(inputDir, "${System.currentTimeMillis()}_$safeName")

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

    actual fun pickImage(onPicked: (SelectedImage?) -> Unit) {
        val launcher = pickerLauncher
        if (launcher == null) {
            onPicked(null)
            return
        }
        pendingCallback = onPicked
        launcher.launch("image/*")
    }

    actual fun defaultOutputPath(source: SelectedImage): String {
        val act = activityRef?.get()
        val baseDir: File = if (act != null) {
            File(act.cacheDir, "holo_output")
        } else {
            File(source.path).parentFile ?: File(".")
        }
        baseDir.mkdirs()
        val stem = source.displayName.substringBeforeLast('.').ifBlank { "card" }
        return File(baseDir, "${stem}_holo.gif").absolutePath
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

    actual fun saveOrOpenResult(outputPath: String): String {
        val act = activityRef?.get() ?: return "无法访问应用上下文"
        val srcFile = File(outputPath)
        if (!srcFile.exists()) return "找不到生成的 GIF 文件"

        return runCatching {
            val resolver = act.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, srcFile.name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/HoloCard")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return "写入系统相册失败"
            resolver.openOutputStream(uri)?.use { out ->
                srcFile.inputStream().use { inp -> inp.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            "已保存到相册 Pictures/HoloCard/${srcFile.name}"
        }.getOrElse { err ->
            "保存失败: ${err.message}"
        }
    }

    actual fun shareResult(outputPath: String): Boolean {
        val act = activityRef?.get() ?: return false
        val file = File(outputPath)
        if (!file.exists()) return false

        return runCatching {
            val uri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/gif"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            act.startActivity(Intent.createChooser(intent, "分享全息闪卡 GIF"))
            true
        }.getOrDefault(false)
    }
}
