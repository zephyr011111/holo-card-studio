package dev.holocard

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import dev.holocard.platform.PlatformBridge

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val imagePicker = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris: List<Uri> ->
            PlatformBridge.handlePickedUris(this, uris)
        }
        val dirPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            PlatformBridge.handlePickedOutputTree(this, uri)
        }
        PlatformBridge.attach(this, imagePicker, dirPicker)
        PlatformBridge.cleanupAllCache(this)

        setContent {
            App()
        }
    }

    override fun onDestroy() {
        PlatformBridge.detach()
        super.onDestroy()
    }
}
