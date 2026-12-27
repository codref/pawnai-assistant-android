package com.pawnai.assistant.player

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class FollowerTest {
    private val me = "device:phone"
    private val mine = Holder(me, "Phone")
    private val follower = Follower(me)
    private fun server(seq: Int, by: String = "p-web", at: String = "a", playing: Boolean = true, pos: Double = 0.0, holder: Holder? = mine) =
        queue("a", "b", "c", at = at, playing = playing).copy(commandSeq = seq, changedBy = by, positionS = pos, holder = holder)
    private fun here(key: String = "a", pos: Double = 10.0, playing: Boolean = true) = Local(key, "item-$key", pos, playing)

    @Test fun `a queue that was playing comes back paused at the same second`() {
        val step = follower.follow(Local(), server(4, by = me, pos = 84.0), first = true)
        assertThat(step.order).isEqualTo(Order.Load("a", 84.0, play = false))
        assertThat(step.report).isTrue()
        assertThat(step.queue.playing).isFalse()
    }

    @Test fun `another device's order is obeyed`() {
        follower.follow(here(), server(4), first = true)
        assertThat(follower.follow(here(), server(5, playing = false, pos = 10.0)).order).isEqualTo(Order.Adjust(play = false, seekToS = null))
        assertThat(follower.follow(here(), server(6, pos = 120.0)).order).isEqualTo(Order.Adjust(play = null, seekToS = 120.0))
        assertThat(follower.follow(here(), server(7, at = "c")).order).isEqualTo(Order.Load("c", 0.0, play = true))
    }

    @Test fun `without an order the player keeps its own place`() {
        follower.follow(here(), server(4), first = true)
        val step = follower.follow(here("b", pos = 33.0), server(4))
        assertThat(step.order).isEqualTo(Order.Keep)
        assertThat(step.queue.currentKey).isEqualTo("b")
        assertThat(step.queue.positionS).isEqualTo(33.0)
        assertThat(step.report).isTrue()
    }

    @Test fun `our own edit coming back changes nothing`() {
        follower.follow(here(), server(4), first = true)
        assertThat(follower.follow(here(pos = 40.0), server(5, by = me, pos = 0.0)).order).isEqualTo(Order.Keep)
    }

    @Test fun `when another device takes the sound this one stops`() {
        follower.follow(here(), server(4), first = true)
        assertThat(follower.follow(here(), server(5, holder = Holder("p-web", "Firefox"))).order).isEqualTo(Order.Unload)
        assertThat(follower.follow(Local(), server(6, holder = Holder("p-web", "Firefox"))).order).isEqualTo(Order.Keep)
    }

    @Test fun `our track removed elsewhere moves on without stopping`() {
        follower.follow(here(), server(4), first = true)
        val gone = server(4, at = "b", playing = false).let { s -> s.copy(entries = s.entries.drop(1)) }
        assertThat(follower.follow(here(), gone).order).isEqualTo(Order.Load("b", 0.0, play = true))
    }

    @Test fun `keys made here are paired with the server's`() {
        val alias = KeyAlias()
        val k1 = alias.fresh(); val k2 = alias.fresh(); val k3 = alias.fresh()
        fun q(key: String, item: String) = e(key).copy(itemId = item)
        assertThat(alias.local(k1)).isTrue()
        // The same song twice, and the server shuffled the rest.
        alias.learn(listOf(q(k1, "x"), q(k2, "y"), q(k3, "x")), listOf(q("s1", "x"), q("s2", "x"), q("s3", "y")))
        assertThat(listOf(k1, k2, k3).map(alias::serverKey)).containsExactly("s1", "s3", "s2")
        assertThat(alias.local(k1)).isFalse()
        val k4 = alias.fresh()
        alias.learn(listOf(q("s1", "x"), q(k4, "x")), listOf(q("s1", "x"), q("s9", "x")))
        assertThat(alias.serverKey(k4)).isEqualTo("s9")
    }
}
