package com.pawnai.assistant.edge

import com.pawnai.assistant.sdk.Skill
import com.pawnai.assistant.sdk.SkillRegistry
import com.pawnai.assistant.skills.clock.ClockSkill
import com.pawnai.assistant.skills.core.CoreSkill
import com.pawnai.assistant.skills.handsfree.HandsFreeSkill
import com.pawnai.assistant.skills.language.LanguageSkill
import com.pawnai.assistant.skills.media.MediaSkill
import com.pawnai.assistant.skills.pawn.NoteSkill
import com.pawnai.assistant.skills.pawn.PawnSkill
import com.pawnai.assistant.skills.phone.PhoneSkill
import com.pawnai.assistant.skills.places.PlacesSkill
import com.pawnai.assistant.skills.radio.RadioSkill
import com.pawnai.assistant.skills.recording.RecordingSkill
import com.pawnai.assistant.skills.timer.TimerSkill
import com.pawnai.assistant.testkit.Fixtures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import java.io.File

/**
 * Exports what the phone sends to `/v1/pawn/edge/intent` to `edge/build/intent-catalog.json`, so
 * pawnai's `scripts/eval_intents.py` measures models on the real prompt
 * (`scripts/export-intent-catalog.sh` copies it there), and checks the misheard test set against it.
 */
class IntentCatalogTest {
    /** Every shipped skill, in the app's order (AssistantEngine). Add new skills here. */
    private val skills: List<Skill> = listOf(
        CoreSkill(), ClockSkill(), TimerSkill(), HandsFreeSkill(), PhoneSkill(), PawnSkill(), NoteSkill(),
        LanguageSkill(), MediaSkill(), RadioSkill(), RecordingSkill(), PlacesSkill(),
    )
    private val misheard = Fixtures.resource("contracts/utterances/misheard.fixtures")

    @Test fun exportCatalog() {
        val catalog = buildJsonObject {
            put("system", RemoteToolSelector.systemPrompt(skills))
            put("schema", RemoteToolSelector.schema(skills))
            putJsonArray("intents") {
                for (i in RemoteToolSelector.exposed(skills)) addJsonObject {
                    put("id", i.id)
                    put("description", i.description)
                    putJsonArray("required") { i.slots.filter { it.required }.forEach { add(it.name) } }
                    putJsonObject("phrases") {
                        i.phrases.forEach { (lang, list) -> putJsonArray(lang.code) { list.forEach { add(JsonPrimitive(it)) } } }
                    }
                }
            }
        }
        File("build").mkdirs()
        File("build/intent-catalog.json").writeText(Json { prettyPrint = true }.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), catalog) + "\n")
    }

    @Test fun everyMisheardLabelIsAnIntentTheModelCanPick() {
        val ids = RemoteToolSelector.exposed(skills).map { it.id }.toSet()
        assertThat(misheard.mapNotNull { it.intent }.toSet() - ids).isEmpty()
        assertThat(misheard.groupBy { it.lang to it.utterance }.filterValues { it.size > 1 }.keys).isEmpty()
    }

    /** The fast path may miss these, but must not run something else. Prints today's baseline. */
    @Test fun fastPathNeverPicksTheWrongIntent() {
        val registry = SkillRegistry(skills)
        val got = misheard.associateWith { registry.matcher.match(it.utterance, it.lang)?.intent?.id }
        val missed = misheard.filter { it.intent != null && got[it] == null }
        val cued = missed.count { registry.cuedSkill(it.utterance, it.lang, exclude = setOf("pawn")) != null }
        println("misheard: ${misheard.count { it.intent != null }} commands, ${missed.size} miss the fast path, $cued of those have a cue")
        assertThat(got.filter { (f, id) -> id != null && id != f.intent }.map { (f, id) -> "${f.utterance}: $id, not ${f.intent ?: "-"}" }).isEmpty()
    }
}
