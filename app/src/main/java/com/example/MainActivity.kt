package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.ui.AmpleAutoPilotApp
import com.example.ui.theme.AmpleAutoPilotTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        val appContainer = (application as AmpleAutoPilotApplication).container

        setContent {
            AmpleAutoPilotTheme {
                AmpleAutoPilotApp(container = appContainer)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        (application as? AmpleAutoPilotApplication)?.container?.webBrowserEngine?.pauseEngine()
    }
}
