package tv.enktel.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.player.TsSplice
import tv.enktel.app.player.TsSplice.Join

/**
 * However often a channel's connection breaks, what comes out is one stream:
 * nothing twice, nothing cut short, and a clock that only goes forward.
 */
class TsSpliceTest {

    private val tv = TsChannel()

    private fun TsSplice.play(bytes: ByteArray, atMs: Long = 0, chunk: Int = 4_000) {
        for (i in bytes.indices step chunk) feed(bytes, i, minOf(chunk, bytes.size - i), atMs)
    }

    private fun TsSplice.all(): ByteArray = ByteArray(available).also { take(it, 0, it.size) }

    @Test
    fun aHealthyChannelIsLeftAlone() {
        val s = TsSplice()
        s.play(tv.seconds(0..9))
        assertArrayEquals(tv.seconds(0..9), s.all())
        assertTrue(s.joinable)
    }

    @Test
    fun aPanelThatResendsItsLastSegmentIsJoinedAtTheNextPacket() {
        // Cut anywhere: in the middle of a picture, of a packet, of a sound.
        for (cut in listOf(0, 1, 100, 188, 5_000, 12_345, 30_001)) {
            val s = TsSplice()
            val first = tv.seconds(0..9)
            s.play(first.copyOf(first.size - cut))
            s.endOfConnection(0)
            s.resume(0)
            s.play(tv.seconds(5..14))
            assertEquals("cut $cut", Join.SAME_PACKET, s.lastJoin)
            assertArrayEquals("cut $cut", tv.seconds(0..14), s.all())
            assertEquals(0, s.clockJumps)
        }
    }

    @Test
    fun aPanelThatMakesThePacketsAnewIsJoinedAtThePicture() {
        val s = TsSplice()
        val first = tv.seconds(0..9)
        s.play(first.copyOf(first.size - 7_000))
        s.endOfConnection(0)
        s.resume(0)
        // The same pictures and sounds, with other counters.
        s.play(tv.seconds(5..14, countFrom = 7))
        assertEquals(Join.BY_CLOCK, s.lastJoin)
        assertEquals(0, s.clockJumps)
        val out = TsChannel.read(s.all())
        assertEquals("every picture, once and whole", tv.pictures(0..14), out.pictures)
        assertTrue("sound goes forward only: ${out.sounds}", out.sounds.zipWithNext().all { (a, b) -> b > a })
        assertTrue("at most one packet of sounds lost", out.sounds.zipWithNext().all { (a, b) -> b - a <= 2 * TsChannel.SOUND_STEP })
    }

    @Test
    fun aHoleBetweenTwoConnectionsIsClosed() {
        val s = TsSplice()
        s.play(tv.seconds(0..9))
        s.endOfConnection(0)
        s.resume(0)
        s.play(tv.seconds(70..75))
        assertEquals(Join.AFTER_A_GAP, s.lastJoin)
        val out = TsChannel.read(s.all())
        assertForward(out, joins = 1)
        // The last picture before a hole may be half a picture, and goes.
        assertEquals((10 + 6) * 25 - 1, out.stamps.size)
        assertEquals("70.0:9", out.pictures[10 * 25 - 1])
    }

    @Test
    fun afterAHoleThePictureStartsWithOneThatStandsByItself() {
        val s = TsSplice()
        s.play(tv.seconds(0..9))
        s.endOfConnection(0)
        s.resume(0)
        // From the middle of a second. The next whole picture comes at once.
        val half = tv.seconds(20..29).let { it.copyOfRange(188 * 50, it.size) }
        s.play(half)
        val out = TsChannel.read(s.all())
        assertEquals("21.0:9", out.pictures[10 * 25 - 1])
        assertForward(out, joins = 1)

        // And without one, it waits only a moment.
        s.endOfConnection(1_000)
        s.resume(1_000)
        val none = tv.seconds(40..40).let { it.copyOfRange(188 * 50, it.size) }
        for (i in none.indices step 188) s.feed(none, i, 188, 1_000 + i / 188 * 20L)
        assertFalse(s.isLooking)
        assertForward(TsChannel.read(s.all()), joins = 1)
    }

    @Test
    fun aSourceThatStartsItsClockAgainIsFollowed() {
        for (jump in listOf(-3_000L, -20L, 25L, 3_600L, 40_000L)) {
            val s = TsSplice()
            s.play(tv.seconds(100_000..100_009))
            s.play(tv.seconds(100_010..100_019, shift = jump * 90_000))
            val out = TsChannel.read(s.all())
            assertForward(out)
            assertEquals("jump of $jump s", 20 * 25, out.stamps.size)
            assertEquals("sound and picture stay together after a jump of $jump s", out.stamps.last() - tv.stamp(100_019, 24), out.sounds.last() - tv.lastSound(100_019))
        }
    }

    @Test
    fun soundThatArrivesBeforeThePictureFollowsItsClock() {
        for (id in listOf(0xC0, 0xBD)) for (jump in listOf(-3_000L, -20L, 25L, 40_000L)) {
            val tv = TsChannel(soundId = id, soundFirst = true)
            val s = TsSplice()
            s.play(tv.seconds(100_000..100_009))
            s.play(tv.seconds(100_010..100_019, shift = jump * 90_000))
            s.play(tv.seconds(100_020..100_029))
            val out = TsChannel.read(s.all())
            val steps = out.stamps.zipWithNext { a, b -> b - a }
            assertTrue("$id $jump: ${steps.filter { it != 3_600L }}", steps.all { it in 1..18_000 })
            val sound = out.sounds.zipWithNext { a, b -> b - a }
            assertTrue("$id $jump: ${sound.filter { it != TsChannel.SOUND_STEP }}", sound.all { it in 1..30_000 })
            assertTrue("$id $jump: hardly any sound is lost: ${out.sounds.size}", out.sounds.size >= 30 * 9 - 4)
            assertTrue("together at the end", out.stamps.last() - out.sounds.last() in 0..20_000)
        }
    }

    @Test
    fun soundThatStartsLateIsNotAJump() {
        val quiet = TsChannel(soundId = 0xBD)
        val s = TsSplice()
        s.play(quiet.seconds(0..4))
        // No sound for a minute, then the same clock goes on.
        s.play(quiet.seconds(5..64).let { b ->
            b.indices.step(188).filter { ((b[it + 1].toInt() and 0x1F) shl 8 or (b[it + 2].toInt() and 0xFF)) != 0x101 }
                .flatMap { b.copyOfRange(it, it + 188).asIterable() }.toByteArray()
        })
        s.play(quiet.seconds(65..69))
        val out = TsChannel.read(s.all())
        assertEquals(0, s.clockJumps)
        assertEquals(quiet.lastSound(69), out.sounds.last())
        assertEquals(quiet.stamp(69, 24), out.stamps.last())
    }

    @Test
    fun aClockThatGoesRoundIsNotAJump() {
        val s = TsSplice()
        val shift = (1L shl 33) - tv.stamp(5, 0)
        s.play(tv.seconds(0..9, shift = shift))
        assertEquals(0, s.clockJumps)
        assertArrayEquals(tv.seconds(0..9, shift = shift), s.all())
    }

    @Test
    fun aNewConnectionWithAClockOfItsOwnIsFollowed() {
        val s = TsSplice()
        s.play(tv.seconds(5_000..5_009))
        s.endOfConnection(0)
        s.resume(0)
        s.play(tv.seconds(5_010..5_019, shift = -4_900L * 90_000, countFrom = 3))
        assertEquals(Join.AFTER_A_GAP, s.lastJoin)
        assertForward(TsChannel.read(s.all()), joins = 1)
    }

    @Test
    fun aConnectionThatStaysBehindIsTakenInTheEnd() {
        val s = TsSplice()
        s.play(tv.seconds(0..29))
        s.all()
        s.endOfConnection(0)
        s.resume(0)
        // Another server, 25 seconds behind, sending at the speed of the broadcast.
        for (n in 5..20) s.play(tv.seconds(n..n, countFrom = 5), atMs = (n - 5) * 1_000L)
        assertEquals(Join.BEHIND, s.lastJoin)
        val out = TsChannel.read(s.all())
        assertTrue("shown again rather than nothing", out.stamps.size > 200)
        assertForward(out)
        assertTrue(out.stamps.first() > tv.stamp(29, 24))
    }

    @Test
    fun aSlowLineIsGivenTimeToCatchUp() {
        val s = TsSplice()
        s.play(tv.seconds(0..29))
        s.all()
        s.endOfConnection(0)
        s.resume(0)
        // Fifteen old seconds, at twice the speed they were broadcast.
        for (n in 15..31) s.play(tv.seconds(n..n), atMs = (n - 15) * 500L)
        assertEquals(Join.SAME_PACKET, s.lastJoin)
        assertArrayEquals(tv.seconds(30..31), s.all())
    }

    @Test
    fun aPanelThatOnlyRepeatsItselfGivesNothing() {
        val s = TsSplice()
        s.play(tv.seconds(0..9))
        s.all()
        repeat(20) {
            s.endOfConnection(0)
            s.resume(0)
            s.play(tv.seconds(0..9))
            assertEquals("round $it", 0, s.available)
        }
        s.play(tv.seconds(10..10))
        assertArrayEquals(tv.seconds(10..10), s.all())
    }

    @Test
    fun manyBreaksInARowLoseNothing() {
        val s = TsSplice()
        val whole = java.io.ByteArrayOutputStream()
        s.play(tv.seconds(0..9).let { it.copyOf(it.size - 333) })
        whole.write(s.all())
        for (n in 1..500) {
            s.endOfConnection(0)
            s.resume(0)
            val next = tv.seconds(n * 7 - 3..n * 7 + 9)
            s.play(next.copyOf(next.size - (n * 971) % 20_000))
            whole.write(s.all())
        }
        s.endOfConnection(0)
        s.resume(0)
        s.play(tv.seconds(3_500..3_510))
        whole.write(s.all())
        assertArrayEquals(tv.seconds(0..3_510), whole.toByteArray())
    }

    @Test
    fun somethingElseGoesThroughUntouched() {
        val page = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n".toByteArray()
        val s = TsSplice()
        s.play(page)
        s.endOfConnection(0)
        assertArrayEquals(page, s.all())
        assertFalse(s.joinable)
    }

    @Test
    fun aWebPageInPlaceOfTheChannelIsNoticed() {
        val s = TsSplice()
        s.play(tv.seconds(0..4))
        s.all()
        s.endOfConnection(0)
        s.resume(0)
        s.play(ByteArray(3_000) { 'x'.code.toByte() })
        assertTrue(s.strange)
        assertEquals(0, s.available)
        // And the channel itself is still taken when it comes back.
        s.endOfConnection(0)
        s.resume(0)
        s.play(tv.seconds(0..6))
        assertArrayEquals(tv.seconds(5..6), s.all())
    }

    @Test
    fun aChannelThatMovesToOtherPacketIdsIsNoticed() {
        val s = TsSplice()
        s.play(tv.seconds(0..4))
        assertFalse(s.rearranged)
        val moved = TsChannel(videoPid = 0x300, soundPid = 0x301)
        for (n in 5..60) s.play(moved.seconds(n..n), atMs = n * 1_000L)
        assertTrue(s.rearranged)
    }

    private fun assertForward(out: TsChannel.Read, joins: Int = 0) {
        val steps = out.stamps.zipWithNext { a, b -> b - a }
        val others = steps.filter { it != 3_600L }
        assertTrue("the clock goes forward, a picture at a time: ${others.take(5)}", others.size <= joins && others.all { it == 7_200L })
        assertTrue("so does the sound: ${out.sounds.zipWithNext { a, b -> b - a }.toSet()}", out.sounds.zipWithNext().all { (a, b) -> b - a in 1..18_000 })
    }
}
