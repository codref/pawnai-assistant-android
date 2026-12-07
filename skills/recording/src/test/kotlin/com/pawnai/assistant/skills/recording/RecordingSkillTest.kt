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
import com.pawnai.assistant.sdk.TakeOptions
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
        var options: TakeOptions? = null
        override suspend fun start(name: String?, options: TakeOptions): RecorderStatus {
            this.options = options
            return start(name)
        }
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

    @Test fun aLiveTakeAsksForPerChunkTranscription() = runTest {
        assertThat(say("recording.start", mapOf("name" to "standup", "live" to "true")))
            .isEqualTo("Registrazione in diretta avviata in standup: la trascrizione arriva mentre parlate.")
        assertThat(rec.options).isEqualTo(TakeOptions(live = true))
        rec.stop()
        rec.options = null
        say("recording.start")
        assertThat(rec.options).isNull()
    }

    @Test fun clockSpeaksLikeLinux() {
        assertThat(RecordingSkill.clock(3900.0, ctx)).isEqualTo("1 ore e 5 minuti")
        assertThat(RecordingSkill.clock(40.0, FakeSkillContext(lang = Lang.EN))).isEqualTo("40 seconds")
    }

    private class FakeAmbient : AmbientControl {
        override var enabled = false
        override var canUpload = true
        var open: AmbientCandidateInfo? = null
        val list = mutableListOf<AmbientCandidateInfo>()
        override suspend fun setEnabled(on: Boolean) { enabled = on }
        override fun current() = open
        override fun candidates() = list
        override fun discard(id: String) {
            check(list.firstOrNull { it.id == id }?.state != "published") { "already published" }
            if (open?.id == id) open = open?.copy(state = "discarded")
        }
        override fun cut() = open?.let { o ->
            if (o.state == "discarded") o else o.copy(state = "promoted", label = o.label ?: "amb-261130-1000")
        }?.also { open = null }
    }

    @Test fun statusMentionsAmbientListening() = runTest {
        val amb = FakeAmbient()
        val s = RecordingSkill(rec, amb)
        suspend fun status() = said(s.handle(Invocation("recording", "recording.status", emptyMap(), Lang.IT, "", Invocation.Source.FAST_PATH), FakeSkillContext()))
        assertThat(status()).isEqualTo("No, non sto registrando.")
        amb.enabled = true
        assertThat(status()).isEqualTo("Nessuna sessione, ma l'ascolto ambientale è attivo: aspetto una conversazione.")
        amb.open = AmbientCandidateInfo("a", "listening", null)
        assertThat(status()).isEqualTo("Nessuna sessione, ma l'ascolto ambientale sta registrando una conversazione.")
        rec.start(null)
        assertThat(status()).startsWith("Sì, registro da")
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
        assertThat(say("recording.ambient_cut")).isEqualTo("Chiusa, la invio come amb-261130-1000.")
        amb.open = AmbientCandidateInfo("a2", "listening", null)
        amb.canUpload = false
        assertThat(say("recording.ambient_cut"))
            .isEqualTo("Chiusa e tenuta sul telefono come amb-261130-1000: S3 non è configurato, quindi non l'ho inviata.")
        // discard, then cut: the discarded one is only closed, never "sent as null"
        amb.open = AmbientCandidateInfo("c", "listening", null)
        assertThat(say("recording.ambient_discard")).isEqualTo("Conversazione scartata.")
        assertThat(say("recording.ambient_discard")).isEqualTo("È già scartata.")
        assertThat(say("recording.ambient_cut")).isEqualTo("Era già scartata: non invio niente e ricomincio ad ascoltare.")
        amb.list += AmbientCandidateInfo("b", "published", "x")
        amb.open = AmbientCandidateInfo("b", "promoted", "x")
        assertThat(say("recording.ambient_discard")).isEqualTo("È già stata inviata, non posso più scartarla.")
        assertThat(say("recording.ambient", mapOf("action" to "off"))).isEqualTo("Ascolto ambientale spento.")
        assertThat(RecordingSkill(rec).handle(Invocation("recording", "recording.ambient", emptyMap(), Lang.IT, "", Invocation.Source.FAST_PATH), FakeSkillContext())
            .let(::said)).isEqualTo("L'ascolto ambientale non è configurato.")
    }
}
