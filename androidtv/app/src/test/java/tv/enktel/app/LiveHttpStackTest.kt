package tv.enktel.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.player.LiveHttpStack

/** Which lines the experimental network stack may carry a channel on. */
class LiveHttpStackTest {

    @Test
    fun neverOnALineThatAllowsOneConnection() {
        assertFalse(LiveHttpStack.allowedOn(1))
    }

    @Test
    fun allowedWhereThereIsRoomOrThePanelDoesNotSay() {
        for (max in listOf(0, 2, 3, 5)) assertTrue(LiveHttpStack.allowedOn(max))
    }
}
