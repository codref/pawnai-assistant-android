package com.pawnai.assistant.phonebridge

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class PhoneEventTest {
    @Test fun roundTripsThroughJson() {
        val e = PhoneEvent(EventKind.CALL, 1_700_000_000_000, "call:7", buildJsonObject { put("direction", "missed"); put("duration_s", 0) }, "missed call")
        assertThat(PhoneEvent.parse(e.toJson().toString())).isEqualTo(e)
    }

    @Test fun kindsMatchTheServerCategories() {
        assertThat(EventKind.entries.map { it.wire }).containsExactly("call", "sms", "notification", "location", "status", "trace", "place")
        assertThat(EventKind.of("sms")).isEqualTo(EventKind.SMS)
        assertThat(EventKind.of("nope")).isNull()
    }

    @Test fun malformedRowsAreDropped() {
        assertThat(PhoneEvent.parse("not json")).isNull()
        assertThat(PhoneEvent.parse("""{"kind":"weather","ts":1,"dedup_key":"x"}""")).isNull()
        assertThat(PhoneEvent.parse("""{"kind":"sms","dedup_key":"x"}""")).isNull()
    }
}
