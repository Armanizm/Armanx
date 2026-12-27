package com.ayar.agent.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCoreTest {
    private fun feed(v: Vad, rms: Double, ms: Int): Vad.Result {
        var r = Vad.Result.CONTINUE
        var t = 0
        while (t < ms) { r = v.feed(rms, 30); t += 30; if (r != Vad.Result.CONTINUE) return r }
        return r
    }

    // ---------------------------------------------------------------- VAD

    @Test fun vad_ends_after_silence_following_speech() {
        val v = Vad(silenceMs = 1200)
        assertEquals(Vad.Result.CONTINUE, feed(v, 100.0, 300)) // calibration: quiet room
        assertEquals(Vad.Result.CONTINUE, feed(v, 3000.0, 900)) // speech
        assertTrue(v.started)
        assertEquals(Vad.Result.CONTINUE, feed(v, 100.0, 1100)) // a pause shorter than 1.2 s
        assertEquals(Vad.Result.END_OF_SPEECH, feed(v, 100.0, 200))
    }

    @Test fun vad_short_pause_inside_speech_does_not_end() {
        val v = Vad(silenceMs = 1200)
        feed(v, 100.0, 300); feed(v, 3000.0, 600)
        assertEquals(Vad.Result.CONTINUE, feed(v, 100.0, 900))
        assertEquals(Vad.Result.CONTINUE, feed(v, 3000.0, 300)) // speaking again resets the silence
        assertEquals(Vad.Result.CONTINUE, feed(v, 100.0, 1100))
        assertEquals(Vad.Result.END_OF_SPEECH, feed(v, 100.0, 200))
    }

    @Test fun vad_threshold_follows_noise_and_floor() {
        val quiet = Vad(); feed(quiet, 50.0, 300)
        assertEquals(350.0, quiet.threshold(), 0.01) // floor
        val noisy = Vad(); feed(noisy, 400.0, 300)
        assertEquals(1200.0, noisy.threshold(), 0.01) // 3 × noise
        // noise at 600 is not speech in a noisy room
        assertEquals(Vad.Result.CONTINUE, feed(noisy, 600.0, 600)); assertFalse(noisy.started)
    }

    @Test fun vad_click_is_not_speech_and_no_speech_times_out() {
        val v = Vad(noSpeechMs = 3000)
        feed(v, 100.0, 300)
        feed(v, 5000.0, 60) // a click shorter than minSpeechMs
        assertFalse(v.started)
        assertEquals(Vad.Result.NO_SPEECH, feed(v, 100.0, 3000))
    }

    @Test fun vad_silence_setting_changes_the_end() {
        val v = Vad(silenceMs = 800)
        feed(v, 100.0, 300); feed(v, 3000.0, 600)
        assertEquals(Vad.Result.END_OF_SPEECH, feed(v, 100.0, 840))
        assertEquals(listOf(800, 1200, 2000), Vad.SILENCE_CHOICES)
    }

    @Test fun vad_max_length() {
        val v = Vad(maxMs = 3000)
        feed(v, 100.0, 300)
        assertEquals(Vad.Result.MAX_LENGTH, feed(v, 3000.0, 3000))
    }

    @Test fun rms_of_pcm() {
        val b = ByteArray(4); b[0] = 0x10; b[1] = 0x27; b[2] = 0xF0.toByte(); b[3] = 0xD8.toByte() // +10000, -10000
        assertEquals(10000.0, pcmRms(b, 4), 0.5)
        assertEquals(0.0, pcmRms(ByteArray(0), 0), 0.0)
    }

    // ---------------------------------------------------------------- text cleaning

    private val code = "کد روی صفحه است."

    @Test fun clean_strips_markdown() {
        val t = "## عنوان\n**پررنگ** و *کج* و `ls -la`\n- مورد یک\n1. مورد دو\n> نقل قول\n[پیوند](https://x.ir) و https://example.com/a"
        val s = SpeechClean.forSpeech(t, code)
        assertEquals("عنوان\nپررنگ و کج و ls -la\nمورد یک\nمورد دو\nنقل قول\nپیوند و", s)
    }

    @Test fun clean_replaces_code_blocks_and_merges_them() {
        val t = "این کد:\n```kotlin\nfun a() = 1\n```\n```\nmore\n```\nتمام."
        val s = SpeechClean.forSpeech(t, code)
        assertEquals("این کد:\n$code\nتمام.", s.replace(" \n", "\n"))
        assertFalse(s.contains("fun a"))
        // an unclosed block (answer cut) is still hidden
        assertFalse(SpeechClean.forSpeech("ببین:\n```\nsecret()", code).contains("secret"))
    }

    @Test fun clean_skips_tool_lines_tables_and_think() {
        val t = "<think>فکر</think>جواب\n🔧 bash ls\n| a | b |\n|---|---|\n| 1 | 2 |"
        val s = SpeechClean.forSpeech(t, code)
        assertFalse(s.contains("bash")); assertFalse(s.contains("فکر")); assertFalse(s.contains("---"))
        assertTrue(s.startsWith("جواب"))
        assertTrue(s.contains("1، 2"))
    }

    @Test fun clean_keeps_snake_case_words() {
        assertEquals("run my_script now", SpeechClean.forSpeech("run `my_script` now", code))
    }

    @Test fun long_answer_cut_at_sentence() {
        val t = (1..200).joinToString(" ") { "جملهٔ شمارهٔ $it." }
        val s = SpeechClean.forSpeech(t, code, max = 300)
        assertTrue(s.length <= 300); assertTrue(s.endsWith("."))
    }

    @Test fun chunks_split_at_sentence_ends() {
        val t = "یک. دو؟ " + "سه ".repeat(100)
        val c = SpeechClean.chunks(t, 50)
        assertTrue(c.all { it.length <= 50 })
        assertEquals(t.replace(Regex("\\s+"), " ").trim(), c.joinToString(" "))
        assertTrue(SpeechClean.chunks("  ").isEmpty())
    }

    // ---------------------------------------------------------------- state machine

    @Test fun loop_listen_think_speak_listen() {
        val m = VoiceMachine(autoListen = true)
        assertEquals(listOf(VEffect.StartListening), m.on(VEvent.Start)); assertEquals(VState.LISTENING, m.state)
        assertEquals(listOf(VEffect.FinishListening), m.on(VEvent.SpeechEnd)); assertEquals(VState.TRANSCRIBING, m.state)
        assertEquals(listOf(VEffect.Send("سلام")), m.on(VEvent.Transcript(" سلام "))); assertEquals(VState.THINKING, m.state)
        assertEquals(listOf(VEffect.Speak("درود")), m.on(VEvent.AnswerDone("درود"))); assertEquals(VState.SPEAKING, m.state)
        assertEquals(listOf(VEffect.StartListening), m.on(VEvent.SpeakDone)); assertEquals(VState.LISTENING, m.state)
    }

    @Test fun no_auto_listen_goes_idle_then_tap_listens() {
        val m = VoiceMachine(autoListen = false)
        m.on(VEvent.Start); m.on(VEvent.SpeechEnd); m.on(VEvent.Transcript("x")); m.on(VEvent.AnswerDone("y"))
        assertTrue(m.on(VEvent.SpeakDone).isEmpty()); assertEquals(VState.IDLE, m.state)
        assertEquals(listOf(VEffect.StartListening), m.on(VEvent.Tap))
    }

    @Test fun tap_finishes_listening_and_interrupts_speaking() {
        val m = VoiceMachine()
        m.on(VEvent.Start)
        assertEquals(listOf(VEffect.FinishListening), m.on(VEvent.Tap))
        m.on(VEvent.Transcript("x")); m.on(VEvent.AnswerDone("y"))
        assertEquals(listOf(VEffect.StopSpeaking, VEffect.StartListening), m.on(VEvent.Tap))
        assertEquals(VState.LISTENING, m.state)
    }

    @Test fun empty_transcript_listens_again_and_no_speech_idles() {
        val m = VoiceMachine()
        m.on(VEvent.Start); m.on(VEvent.SpeechEnd)
        assertEquals(listOf(VEffect.StartListening), m.on(VEvent.Transcript("  ")))
        assertEquals(listOf(VEffect.CancelListening), m.on(VEvent.NoSpeech)); assertEquals(VState.IDLE, m.state)
    }

    @Test fun empty_answer_speaks_no_answer() {
        val m = VoiceMachine()
        m.on(VEvent.Start); m.on(VEvent.SpeechEnd); m.on(VEvent.Transcript("x"))
        assertEquals(listOf(VEffect.SpeakNoAnswer), m.on(VEvent.AnswerDone(null)))
    }

    @Test fun stop_from_any_state_closes_and_ignores_later_events() {
        val m = VoiceMachine()
        m.on(VEvent.Start)
        assertEquals(listOf(VEffect.CancelListening, VEffect.Close), m.on(VEvent.Stop)); assertEquals(VState.STOPPED, m.state)
        assertTrue(m.on(VEvent.Tap).isEmpty()); assertTrue(m.on(VEvent.AnswerDone("x")).isEmpty())
        val s = VoiceMachine(); s.on(VEvent.Start); s.on(VEvent.SpeechEnd); s.on(VEvent.Transcript("x")); s.on(VEvent.AnswerDone("y"))
        assertEquals(listOf(VEffect.StopSpeaking, VEffect.Close), s.on(VEvent.Stop))
    }

    @Test fun approval_pauses_and_tap_never_answers_it() {
        val m = VoiceMachine()
        m.on(VEvent.Start); m.on(VEvent.SpeechEnd); m.on(VEvent.Transcript("پاک کن"))
        assertEquals(listOf(VEffect.SpeakApprovalPrompt), m.on(VEvent.ApprovalAsked("p1")))
        assertEquals(VState.APPROVAL, m.state); assertEquals("p1", m.approvalId)
        assertTrue(m.on(VEvent.Tap).isEmpty()); assertEquals(VState.APPROVAL, m.state)
        assertTrue(m.on(VEvent.AnswerDone("x")).isEmpty()); assertEquals(VState.APPROVAL, m.state)
        assertTrue(m.on(VEvent.ApprovalAsked("p1")).isEmpty()) // the same request again: nothing new
        assertTrue(m.on(VEvent.ApprovalAnswered("other")).isEmpty())
        assertEquals(listOf(VEffect.StopSpeaking), m.on(VEvent.ApprovalAnswered("p1")))
        assertEquals(VState.THINKING, m.state)
        assertEquals(listOf(VEffect.Speak("y")), m.on(VEvent.AnswerDone("y")))
    }

    @Test fun approval_while_speaking_or_listening_stops_them() {
        val m = VoiceMachine()
        m.on(VEvent.Start)
        assertEquals(listOf(VEffect.CancelListening, VEffect.SpeakApprovalPrompt), m.on(VEvent.ApprovalAsked("a")))
        m.on(VEvent.ApprovalAnswered("a")); assertEquals(VState.THINKING, m.state)
        m.on(VEvent.AnswerDone("y"))
        assertEquals(listOf(VEffect.StopSpeaking, VEffect.SpeakApprovalPrompt), m.on(VEvent.ApprovalAsked("b")))
    }

    @Test fun error_goes_idle_with_message() {
        val m = VoiceMachine()
        m.on(VEvent.Start)
        assertEquals(listOf(VEffect.ShowError("x")), m.on(VEvent.Error("x"))); assertEquals(VState.IDLE, m.state)
    }

    // ---------------------------------------------------------------- fallbacks

    @Test fun stt_fallback_order() {
        assertEquals(VoiceFallback.Stt.WHISPER, VoiceFallback.stt(true, true))
        assertEquals(VoiceFallback.Stt.ANDROID, VoiceFallback.stt(false, true))
        assertEquals(VoiceFallback.Stt.NONE, VoiceFallback.stt(false, false))
    }

    @Test fun tts_fallback_order() {
        assertEquals(VoiceFallback.Tts.PIPER, VoiceFallback.tts("auto", "fa", true, false))
        assertEquals(VoiceFallback.Tts.ANDROID, VoiceFallback.tts("auto", "fa", false, false))
        assertEquals(VoiceFallback.Tts.ANDROID, VoiceFallback.tts("phone", "fa", true, true))
        assertEquals(VoiceFallback.Tts.ANDROID, VoiceFallback.tts("auto", "en", true, false))
        assertEquals(VoiceFallback.Tts.PIPER_EN, VoiceFallback.tts("auto", "en", true, true))
        assertEquals(1f / 1.2f, VoiceFallback.lengthScale(1.2f), 0.001f)
    }
}
