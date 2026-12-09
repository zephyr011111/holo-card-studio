package dev.holocard.nativebridge

fun interface ProgressCallback {
    fun onProgress(current: Int, total: Int)
}
