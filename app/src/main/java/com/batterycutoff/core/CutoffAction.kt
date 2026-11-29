package com.batterycutoff.core

enum class Requirement { NONE, ACCESSIBILITY, SHIZUKU, ROOT, ANY }

enum class CutoffAction(
    val title: String,
    val description: String,
    val requirement: Requirement,
) {
    AUTO(
        "Automatic power off (recommended)",
        "Uses the strongest method that is set up: Shizuku → root → tap \"Power off\" via Accessibility. Falls back to locking the screen.",
        Requirement.ANY,
    ),
    POWER_OFF_ACCESSIBILITY(
        "Power off: tap \"Power off\" in the power menu",
        "No root. Opens the power menu and taps Power off for you. Works on most phones; some brands use a slider or extra confirmation.",
        Requirement.ACCESSIBILITY,
    ),
    POWER_OFF_SHIZUKU(
        "Power off: real shutdown via Shizuku",
        "No root. A true shutdown command run with ADB-level rights. Needs the Shizuku app running (re-start it after every reboot on non-rooted phones).",
        Requirement.SHIZUKU,
    ),
    POWER_OFF_ROOT(
        "Power off: real shutdown via root",
        "Most reliable. Only for rooted phones (Magisk, KernelSU, …).",
        Requirement.ROOT,
    ),
    LOCK_SCREEN(
        "Lock the screen",
        "Turns the screen off and locks the phone. Does not shut down.",
        Requirement.ACCESSIBILITY,
    ),
    POWER_MENU(
        "Open the power menu",
        "Shows the power menu so you can choose Power off yourself.",
        Requirement.ACCESSIBILITY,
    ),
    ALERT_ONLY(
        "Alert only",
        "Loud notification only. Needs no special permission.",
        Requirement.NONE,
    );

    val isShutdown get() = this in setOf(AUTO, POWER_OFF_ACCESSIBILITY, POWER_OFF_SHIZUKU, POWER_OFF_ROOT)
}
