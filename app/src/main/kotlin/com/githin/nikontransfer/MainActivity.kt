package com.githin.nikontransfer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.githin.nikontransfer.probe.ProbeScreen
import com.githin.nikontransfer.ui.ShutterlinkTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            ShutterlinkTheme { ProbeScreen() }
        }
    }
}
