package com.pawnai.assistant.skills.recording

import com.pawnai.assistant.sdk.AmbientCandidateInfo
import com.pawnai.assistant.sdk.AmbientControl
import com.pawnai.assistant.sdk.Invocation
import com.pawnai.assistant.sdk.Lang
import com.pawnai.assistant.sdk.RecorderControl
import com.pawnai.assistant.sdk.RecorderException
import com.pawnai.assistant.sdk.RecorderStatus
import com.pawnai.assistant.sdk.Services
import com.pawnai.assistant.sdk.SkillResult
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.sdk.Speech
import com.pawnai.assistant.skills.pawn.NoteSkill
import com.pawnai.assistant.testkit.FakeSkillContext
import com.pawnai.assistant.testkit.Fixtures
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class RecordingSkillTest {
    private class FakeRecorder : RecorderControl {
        override val status = MutableStateFlow(RecorderStatus())
        val notes = mutableListOf<String>()
        var flushed = 0
        var configured = true
        override suspend fun start(name: String?): RecorderStatus {
            if (!configured) throw RecorderException(RecorderException.Reason.NOT_CONFIGURED)
            if (status.value.recording) throw RecorderException(RecorderException.Reason.ALREADY_RECORDING)
            status.value = RecorderStatus(recording = true, label = name?.replace(' ', '-') ?: "super-cat")
            return status.value
        }
        override suspend fun stop(): RecorderStatus {
            if (!status.value.recording) throw RecorderException(RecorderException.Reason.NOT_RECORDING)
            status.value = status.value.copy(recording = false, elapsedSec = 754.0)
            return status.value
        }
        override suspend fun flush() { if (!status.value.recording) throw RecorderException(RecorderException.Reason.NOT_RECORDING); flushed++ }
        override suspend fun note(text: String) { if (!status.value.recording) throw RecorderException(RecorderException.Reason.NOT_RECORDING); notes += text }
    }

    private val rec = FakeRecorder()
    private val skill = RecordingSkill(rec)
    private val ctx = FakeSkillContext(services = Services.of(RecorderControl::class to rec))
    private fun said(r: SkillResult) = (r.speech as Speech.Text).text
    private suspend fun say(intent: String, slots: Map<String, Any> = emptyMap()) =
        said(skill.handle(Invocation("recording", intent, slots, Lang.IT, "", Invocation.Source.FAST_PATH), ctx))

    @Test fun fixtures() = Fixtures.assertFastPath(listOf(skill, NoteSkill()), Fixtures.resource("fixtures/recording.fixtures"))

    @Test fun aTake() = runTest {
        assertThat(say("recording.status")).isEqualTo("No, non sto registrando.")
        assertThat(say("recording.note", mapOf("text" to "x"))).isEqualTo("Non sto registrando: niente nota.")
        assertThat(say("recording.start", mapOf("name" to "weekly sync"))).isEqualTo("Registrazione avviata in weekly-sync.")
        assertThat(say("recording.start")).isEqualTo("Sto già registrando.")
        assertThat(say("recording.note", mapOf("text" to "chiamare Marco"))).isEqualTo("Nota aggiunta.")
        assertThat(say("recording.flush")).isEqualTo("Blocco salvato e in caricamento.")
        assertThat(say("recording.stop")).isEqualTo("Registrazione fermata dopo 12 minuti.")
        assertThat(rec.notes).containsExactly("chiamare Marco")
        assertThat(say("recording.flush")).isEqualTo("Non c'è niente da salvare.")
        rec.configured = false
        assertThat(say("recording.start")).isEqualTo("Il registratore non è configurato.")
    }

    @Test fun notesAreOursOnlyWhileRecordingAndTheQuickDropAlwaysWins() = runTest {
        val matcher = SkillRegistry(listOf(skill, NoteSkill())).matcher
        assertThat(matcher.match("aggiungi una nota chiamare Marco", Lang.IT)?.intent?.id).isNotEqualTo("recording.note")
        rec.start(null)
        val m = matcher.match("aggiungi una nota: chiamare Marco domani", Lang.IT)!!
        assertThat(m.intent.id).isEqualTo("recording.note")
        assertThat(m.slots["text"]).isEqualTo("chiamare marco domani")
        assertThat(matcher.match("prendi nota che il budget è approvato", Lang.IT)?.intent?.id).isEqualTo("recording.note")
        assertThat(matcher.match("nota: comprare il latte", Lang.IT)?.intent?.id).isEqualTo("note.drop")
    }

    @Test fun clockSpeaksLikeLinux() {
        assertThat(RecordingSkill.clock(3900.0, ctx)).isEqualTo("1 ore e 5 minuti")
        assertThat(RecordingSkill.clock(40.0, FakeSkillContext(lang = Lang.EN))).isEqualTo("40 seconds")
    }

    private class FakeAmbient : AmbientControl {
        override var enabled = false
        var open: AmbientCandidateInfo? = null
        val list = mutableListOf<AmbientCandidateInfo>()
        override suspend fun setEnabled(on: Boolean) { enabled = on }
        override fun current() = open
        override fun candidates() = list
        override fun discard(id: String) {
            check(list.firstOrNull { it.id == id }?.state != "published") { "already published" }
            if (open?.id == id) open = null
        }
        override fun cut() = open?.copy(state = "promoted", label = open?.label ?: "amb-261130-1000")?.also { open = null }
    }

    @Test fun ambientByVoice() = runTest {
        val amb = FakeAmbient()
        val s = RecordingSkill(rec, amb)
        suspend fun say(intent: String, slots: Map<String, Any> = emptyMap()) =
            said(s.handle(Invocation("recording", intent, slots, Lang.IT, "", Invocation.Source.FAST_PATH), FakeSkillContext()))
        assertThat(say("recording.ambient", mapOf("action" to "on"))).isEqualTo("Ascolto ambientale attivo: registro le conversazioni da solo.")
        assertThat(amb.enabled).isTrue()
        assertThat(say("recording.ambient_cut")).isEqualTo("Non c'è nessuna conversazione in corso.")
        assertThat(say("recording.ambient_discard")).isEqualTo("Non c'è nessuna conversazione da scartare.")
        amb.open = AmbientCandidateInfo("a", "listening", null)
        assertThat(say("recording.ambient_cut")).isEqualTo("Chiusa e inviata come amb-261130-1000.")
        amb.list += AmbientCandidateInfo("b", "published", "x")
        amb.open = AmbientCandidateInfo("b", "promoted", "x")
        assertThat(say("recording.ambient_discard")).isEqualTo("È già stata inviata, non posso più scartarla.")
        assertThat(say("recording.ambient", mapOf("action" to "off"))).isEqualTo("Ascolto ambientale spento.")
        assertThat(RecordingSkill(rec).handle(Invocation("recording", "recording.ambient", emptyMap(), Lang.IT, "", Invocation.Source.FAST_PATH), FakeSkillContext())
            .let(::said)).isEqualTo("L'ascolto ambientale non è configurato.")
    }
}
