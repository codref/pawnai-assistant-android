package com.pawnai.assistant

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The development probes are in debug builds only; here the page shows just the audio test. */
object Probes {
    @Suppress("UNUSED_PARAMETER")
    fun run(context: Context, which: String, intent: Intent?) = Unit

    @Composable
    fun Screen(header: @Composable () -> Unit) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) { header() }
    }
}
