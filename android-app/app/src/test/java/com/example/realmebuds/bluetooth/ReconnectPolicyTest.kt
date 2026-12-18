package com.example.realmebuds.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure-JVM tests for the bounded auto-reconnect schedule. */
class ReconnectPolicyTest {

    @Test
    fun backoff_doubles_caps_and_gives_up_at_60s() {
        assertEquals(5_000L, ReconnectPolicy.nextRetryDelay(0, 0))
        assertEquals(10_000L, ReconnectPolicy.nextRetryDelay(5_000, 5_000))
        assertEquals(20_000L, ReconnectPolicy.nextRetryDelay(15_000, 10_000))
        assertEquals(30_000L, ReconnectPolicy.nextRetryDelay(35_000, 20_000))
        assertEquals(30_000L, ReconnectPolicy.nextRetryDelay(55_000, 30_000))
        assertNull(ReconnectPolicy.nextRetryDelay(60_000, 30_000))
    }
}
