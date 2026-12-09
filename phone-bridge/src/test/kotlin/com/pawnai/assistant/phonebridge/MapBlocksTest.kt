package com.pawnai.assistant.phonebridge

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class MapBlocksTest {
    private val parking = """{"type":"map","title":"Car","device":"d1","points":[{"lat":45.07549,"lon":7.67823,"label":"Parking","kind":"parking"}]}"""

    @Test fun splitsTextAndMapBlocks() {
        val md = "Your car:\n```pawn-block\n$parking\n```\nBye"
        val segs = MapBlocks.split(md)
        assertThat(segs).hasSize(3)
        assertThat((segs[0] as ChatSegment.Text).md.trim()).isEqualTo("Your car:")
        val block = (segs[1] as ChatSegment.Map).block
        assertThat(block).isEqualTo(MapBlock("Car", "d1", null, null, listOf(MapPoint(45.07549, 7.67823, "Parking", "parking"))))
        assertThat((segs[2] as ChatSegment.Text).md.trim()).isEqualTo("Bye")
    }

    @Test fun keepsOtherBlocksAndBrokenJsonAsText() {
        val table = "```pawn-block\n{\"type\":\"table\",\"rows\":[]}\n```"
        assertThat(MapBlocks.split(table)).containsExactly(ChatSegment.Text(table))
        assertThat(MapBlocks.split("```pawn-block\n{nope\n```").single()).isInstanceOf(ChatSegment.Text::class.java)
        assertThat(MapBlocks.split("plain")).containsExactly(ChatSegment.Text("plain"))
    }

    @Test fun traceNeedsADeviceAndPointsMustBeValid() {
        assertThat(MapBlocks.parse("""{"type":"map","trace":{"from":"2026-12-08T00:00:00Z"}}""")).isNull()
        assertThat(MapBlocks.parse("""{"type":"map","device":"d","trace":{"from":"2026-12-08T00:00:00Z","to":null}}"""))
            .isEqualTo(MapBlock(device = "d", from = "2026-12-08T00:00:00Z"))
        assertThat(MapBlocks.parse("""{"type":"map","points":[{"lat":"45","lon":7},{"lat":95,"lon":7}]}""")).isNull()
    }
}
