package dev.holocard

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

        val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            PlatformBridge.handlePickedUri(this, uri)
        }
        PlatformBridge.attach(this, picker)

        setContent {
            App()
        }
    }

    override fun onDestroy() {
        PlatformBridge.detach()
        super.onDestroy()
    }
}
