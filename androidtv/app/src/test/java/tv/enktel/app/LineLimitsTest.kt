package tv.enktel.app

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.net.LineLimits

class LineLimitsTest {

    private val now = 9_000_000L

    @After
    fun forget() = LineLimits.publish(0)

    @Test
    fun aRefusalRightAfterLettingGoMayMeanNothing() {
        LineLimits.publish(1)
        assertFalse("nothing was let go", LineLimits.mayStillBeCounted(now - 1_000_000))
        LineLimits.noteLetGo(now)
        assertTrue(LineLimits.mayStillBeCounted(now + 5_000))
        assertFalse("a panel has noticed by now", LineLimits.mayStillBeCounted(now + LineLimits.STILL_COUNTED_MS))
    }

    @Test
    fun aLineWithRoomIsNotRefusedForThat() {
        LineLimits.noteLetGo(now)
        for (cap in listOf(0, 3, 10)) {
            LineLimits.publish(cap)
            assertFalse("$cap connections", LineLimits.mayStillBeCounted(now + 1))
        }
    }
}
