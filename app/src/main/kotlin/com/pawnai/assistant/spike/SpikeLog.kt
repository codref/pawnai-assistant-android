package com.pawnai.assistant.spike

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Probe output: shown on screen and mirrored to logcat (tag PawnSpike) for adb collection. */
object SpikeLog {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    fun i(msg: String) {
        Log.i("PawnSpike", msg)
        _lines.update { it + msg }
    }

    fun clear() = _lines.update { emptyList() }
}
