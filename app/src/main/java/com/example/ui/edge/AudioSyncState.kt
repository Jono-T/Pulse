package com.example.ui.edge

import com.example.engine.AudioKind
import com.example.engine.PlannedStep

/** Where "Sync to audio" is for the picked track. */
sealed interface AudioSyncUiState {
    data object Idle : AudioSyncUiState
    data class Working(val stage: String, val progress: Float? = null) : AudioSyncUiState
    data class Ready(
        val trackName: String,
        val durationMillis: Long,
        val kind: AudioKind,
        /** "Gemini", "Phrases + voice" or "Voice only": what decided the pace. */
        val source: String,
        /** Why a richer source wasn't used, if it wasn't. */
        val fallbackReason: String?,
        val cueCount: Int,
        val steps: List<PlannedStep>,
        /** Pace per step for the preview graph, 0..1. */
        val paceCurve: List<Pair<Long, Float>>,
        /** "phone" or "gemini", or null if there was no transcript. */
        val transcriptBy: String? = null,
        /** True if this came from a saved analysis rather than a fresh one. */
        val fromSaved: Boolean = false,
        /** Your own (imported or edited) pace plan, when that's what this is. The editor starts from it. */
        val ownPace: List<com.example.engine.AiPaceSegment>? = null
    ) : AudioSyncUiState
    data class Error(val message: String) : AudioSyncUiState
}
