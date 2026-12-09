package dev.holocard

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.holocard.model.SelectedImage
import dev.holocard.platform.PlatformBridge
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.io.File

fun main() = application {
    val windowState = rememberWindowState(width = 520.dp, height = 820.dp)
    var droppedImage by remember { mutableStateOf<SelectedImage?>(null) }

    Window(
        onCloseRequest = ::exitApplication,
        title = "全息闪卡工坊 · HoloCard Studio",
        state = windowState,
    ) {
        DisposableEffect(window) {
            val target = DropTarget(
                window,
                DnDConstants.ACTION_COPY,
                object : DropTargetAdapter() {
                    override fun drop(dtde: DropTargetDropEvent) {
                        dtde.acceptDrop(DnDConstants.ACTION_COPY)
                        val transferable = dtde.transferable
                        if (transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                            @Suppress("UNCHECKED_CAST")
                            val files = transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                            val first = files?.firstOrNull { it.isFile && PlatformBridge.isSupportedFile(it) }
                            if (first != null) {
                                droppedImage = PlatformBridge.inspectFile(first)
                                dtde.dropComplete(true)
                                return
                            }
                        }
                        dtde.dropComplete(false)
                    }
                },
                true,
            )
            onDispose {
                target.isActive = false
            }
        }

        App(externalDropImage = droppedImage)
    }
}
