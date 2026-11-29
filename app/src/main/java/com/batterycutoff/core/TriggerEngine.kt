package com.batterycutoff.core

/** A single reading of the battery. */
data class BatterySnapshot(
    val level: Int,          // 0..100
    val charging: Boolean,   // plugged in or actively charging
    val statusText: String = "",
)

enum class Decision { NONE, FIRE, REARMED }

data class Evaluation(val armed: Boolean, val decision: Decision)

/**
 * Pure, side-effect-free trigger logic (unit tested in TriggerEngineTest).
 *
 * Rules:
 *  - The trigger is "armed" while the battery is above the threshold.
 *  - It fires once when an armed trigger sees level <= threshold while discharging.
 *    Using <= (not ==) means a jump from 23% straight to 18% still fires.
 *  - After firing it stays disarmed, no matter how many further updates arrive at or below
 *    the threshold, until the battery is charged back ABOVE the threshold.
 *  - While a charger is connected it never fires.
 *  - Threshold 100% is special: "above 100" is impossible, so it re-arms when charging at 100%.
 */
object TriggerEngine {

    fun shouldBeArmed(threshold: Int, s: BatterySnapshot): Boolean =
        s.level > threshold || (threshold >= 100 && s.charging && s.level >= 100)

    fun evaluate(armed: Boolean, threshold: Int, s: BatterySnapshot): Evaluation {
        if (shouldBeArmed(threshold, s)) {
            return Evaluation(true, if (armed) Decision.NONE else Decision.REARMED)
        }
        if (armed && !s.charging && s.level <= threshold) {
            return Evaluation(false, Decision.FIRE)
        }
        return Evaluation(armed, Decision.NONE)
    }

    /**
     * Armed state to use when monitoring is switched on or the threshold is changed.
     * If the battery is already at/below the new threshold we do NOT fire immediately
     * (that would power the phone off while you are still configuring it); the trigger
     * arms once the battery has been charged above the threshold.
     */
    fun armedForNewConfig(threshold: Int, s: BatterySnapshot?): Boolean =
        s == null || shouldBeArmed(threshold, s)
}
