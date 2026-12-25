package dev.moose1005.moeplus

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.moose1005.moeplus.ui.MoeRoot
import dev.moose1005.moeplus.ui.MoeTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MoeTheme { MoeRoot() } }
    }
}
