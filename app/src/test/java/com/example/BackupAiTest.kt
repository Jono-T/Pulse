package com.example

import com.example.ai.BackupAiClient
import com.example.security.AiSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupAiTest {

    @Test
    fun onlyPlainHttpsHostsAreAccepted() {
        assertEquals("api.groq.com", AiSettings.validBackupHost("https://api.groq.com/openai/v1"))
        assertEquals("openrouter.ai", AiSettings.validBackupHost(" https://OpenRouter.ai/api/v1/ "))
        assertNull(AiSettings.validBackupHost("http://api.groq.com/openai/v1"))
        assertNull(AiSettings.validBackupHost("https://user:pw@api.groq.com/v1"))
        assertNull(AiSettings.validBackupHost("https://api.groq.com:8443/v1"))
        assertNull(AiSettings.validBackupHost("https://api.groq.com/v1?x=1"))
        assertNull(AiSettings.validBackupHost("not a url"))
    }

    @Test
    fun backupNeedsOnlineSwitchKeyAndModel() {
        val base = AiSettings(enabled = true, backupBaseUrl = "https://api.groq.com/openai/v1", backupApiKey = "k")
        assertFalse(base.backupChatUsable)
        assertTrue(base.copy(backupChatModel = "llama").backupChatUsable)
        assertTrue(base.copy(backupTranscribeModel = "whisper-large-v3").mayUploadAudio)
        assertFalse(base.copy(backupTranscribeModel = "whisper-large-v3", transcribeMode = AiSettings.TRANSCRIBE_PHONE).mayUploadAudio)
        assertFalse(base.copy(enabled = false, backupChatModel = "llama").canPlanOnline)
    }

    @Test
    fun readsVerboseJsonSegmentsOrFallsBackToText() {
        val c = BackupAiClient()
        val segs = c.parseTranscription(
            """{"text":"a. b.","segments":[{"start":3.0,"end":4.5,"text":" b "},{"start":0.5,"end":2,"text":"a"}]}""", 10_000
        )
        assertTrue(segs is BackupAiClient.TranscribeResult.Segments)
        segs as BackupAiClient.TranscribeResult.Segments
        assertEquals(listOf("a", "b"), segs.segments.map { it.text })
        assertEquals(500L, segs.segments[0].startMillis)
        val text = c.parseTranscription("""{"text":"Slow down. Now stop!"}""", 10_000)
        assertEquals(listOf("Slow down.", "Now stop!"), (text as BackupAiClient.TranscribeResult.TextOnly).pieces)
        assertTrue(c.parseTranscription("""{"text":""}""", 10_000) is BackupAiClient.TranscribeResult.Failed)
    }

    @Test
    fun readsChatPacePlanAndRefusals() {
        val c = BackupAiClient()
        val content = """{\"segments\":[{\"start_ms\":0,\"end_ms\":20000,\"phase\":\"build\",\"intensity\":0.5,\"note\":\"slow\"}]}"""
        val ok = c.parseChat("""{"choices":[{"message":{"content":"$content"},"finish_reason":"stop"}]}""", 20_000, "h")
        assertTrue(ok is BackupAiClient.PaceResult.Ok)
        val refused = c.parseChat("""{"choices":[{"message":{"content":"I can't help with that."},"finish_reason":"stop"}]}""", 20_000, "h")
        assertTrue(refused is BackupAiClient.PaceResult.Failed)
    }
}

class DeepgramAndOrderTest {
    @Test
    fun readsDeepgramUtterances() {
        val r = com.example.ai.DeepgramTranscriber().parse(
            """{"results":{"utterances":[{"start":4.2,"end":6,"transcript":"faster now"},{"start":1,"end":2.5,"transcript":"hi"}]}}""", 10_000
        )
        r as com.example.ai.DeepgramTranscriber.Result.Ok
        assertEquals(listOf("hi", "faster now"), r.segments.map { it.text })
        assertEquals(4_200L, r.segments[1].startMillis)
        assertTrue(com.example.ai.DeepgramTranscriber().parse("""{"results":{}}""", 1_000) is com.example.ai.DeepgramTranscriber.Result.Failed)
    }

    @Test
    fun chosenServiceGoesFirstAndOnlySetUpOnesCount() {
        val s = AiSettings(
            enabled = true, apiKey = "g", deepgramApiKey = "d",
            backupBaseUrl = "https://api.x.ai/v1", backupApiKey = "x", backupChatModel = "grok",
            transcribeProvider = AiSettings.PROVIDER_DEEPGRAM, paceProvider = AiSettings.PROVIDER_BACKUP
        )
        assertEquals(listOf("deepgram", "gemini"), s.transcriptionOrder)
        assertEquals(listOf("backup", "gemini"), s.paceOrder)
        assertEquals(listOf("deepgram"), s.copy(apiKey = "").transcriptionOrder)
        assertTrue(s.copy(enabled = false).transcriptionOrder.isEmpty())
    }
}

class BackupModelListTest {
    @Test
    fun readsOpenAiStyleModelList() {
        val ids = com.example.ai.BackupAiClient().parseModels(
            """{"data":[{"id":"z-model"},{"id":"openrouter/free"},{"id":"meta-llama/llama-3.3-70b-instruct:free"},{"id":"bad id"}]}"""
        )
        assertEquals(listOf("meta-llama/llama-3.3-70b-instruct:free", "openrouter/free", "z-model"), ids)
        assertTrue(com.example.ai.BackupAiClient().parseModels("nope").isEmpty())
    }
}
