package com.pawnai.assistant

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import com.pawnai.assistant.ui.ConsoleScreen
import com.pawnai.assistant.ui.PawnTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var engine: AssistantEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        engine = AssistantEngine(this)
        setContent {
            PawnTheme {
                val turns by engine.turns.collectAsState()
                ConsoleScreen(turns) { text, lang -> lifecycleScope.launch { engine.submit(text, lang) } }
            }
        }
    }

    override fun onDestroy() {
        engine.close()
        super.onDestroy()
    }
}
