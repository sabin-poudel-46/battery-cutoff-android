package com.batterycutoff.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerEngineTest {

    private fun dis(level: Int) = BatterySnapshot(level, charging = false)
    private fun chg(level: Int) = BatterySnapshot(level, charging = true)

    /** Feeds a sequence of readings and returns the decisions. */
    private fun run(threshold: Int, startArmed: Boolean, vararg readings: BatterySnapshot): Pair<List<Decision>, Boolean> {
        var armed = startArmed
        val out = readings.map { r -> TriggerEngine.evaluate(armed, threshold, r).also { armed = it.armed }.decision }
        return out to armed
    }

    @Test fun `21 does nothing, 20 fires`() {
        val (d, _) = run(20, true, dis(22), dis(21), dis(20))
        assertEquals(listOf(Decision.NONE, Decision.NONE, Decision.FIRE), d)
    }

    @Test fun `fires only once while staying at or below threshold`() {
        val (d, armed) = run(20, true, dis(20), dis(20), dis(19), dis(18), dis(5))
        assertEquals(1, d.count { it == Decision.FIRE })
        assertFalse(armed)
    }

    @Test fun `jump over the threshold still fires`() {
        val (d, _) = run(20, true, dis(25), dis(17))
        assertEquals(Decision.FIRE, d.last())
    }

    @Test fun `charging above threshold re-arms for next cycle`() {
        val (d, _) = run(20, true, dis(20), chg(20), chg(21), dis(21), dis(20))
        assertEquals(listOf(Decision.FIRE, Decision.NONE, Decision.REARMED, Decision.NONE, Decision.FIRE), d)
    }

    @Test fun `charging to exactly the threshold does not re-arm`() {
        val (d, armed) = run(20, true, dis(20), chg(20), dis(20), dis(19))
        assertEquals(listOf(Decision.FIRE, Decision.NONE, Decision.NONE, Decision.NONE), d)
        assertFalse(armed)
    }

    @Test fun `never fires while plugged in`() {
        val (d, armed) = run(20, true, chg(19), chg(10))
        assertTrue(d.all { it == Decision.NONE })
        assertTrue("still armed, so unplugging below threshold fires", armed)
        assertEquals(Decision.FIRE, TriggerEngine.evaluate(armed, 20, dis(10)).decision)
    }

    @Test fun `reboot below threshold after firing does not fire again`() {
        // `armed=false` was persisted before the reboot.
        val (d, _) = run(20, false, dis(18), dis(17))
        assertTrue(d.all { it == Decision.NONE })
    }

    @Test fun `reboot below threshold before firing does fire`() {
        val (d, _) = run(20, true, dis(18))
        assertEquals(listOf(Decision.FIRE), d)
    }

    @Test fun `enabling or changing threshold while below it does not fire immediately`() {
        assertFalse(TriggerEngine.armedForNewConfig(30, dis(25)))
        assertFalse(TriggerEngine.armedForNewConfig(30, dis(30)))
        assertTrue(TriggerEngine.armedForNewConfig(30, dis(31)))
        assertTrue(TriggerEngine.armedForNewConfig(20, null))
        // lowering the threshold below the current level arms it
        assertTrue(TriggerEngine.armedForNewConfig(10, dis(25)))
    }

    @Test fun `threshold 1 percent`() {
        val (d, _) = run(1, true, dis(2), dis(1), dis(0))
        assertEquals(listOf(Decision.NONE, Decision.FIRE, Decision.NONE), d)
    }

    @Test fun `threshold 100 fires on unplug at full and re-arms on charger at full`() {
        val (d, _) = run(100, false, chg(100), dis(100), dis(99), chg(99), chg(100), dis(100))
        assertEquals(
            listOf(Decision.REARMED, Decision.FIRE, Decision.NONE, Decision.NONE, Decision.REARMED, Decision.FIRE), d,
        )
    }
}
