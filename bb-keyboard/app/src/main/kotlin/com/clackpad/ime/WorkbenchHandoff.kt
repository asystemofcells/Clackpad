package com.clackpad.ime

/**
 * Clackpad ⟷ Haptics + Audio Workbench hand-off constants.
 *
 * This object mirrors an identically-shaped `WorkbenchHandoff` object maintained
 * in the Workbench's own repo (mbaliga/hnm_playground,
 * androidApp/src/main/kotlin/dev/hnm/workbench/android/WorkbenchHandoff.kt).
 * The two are independently-maintained copies in separate repos — there is no
 * shared Gradle module — so the literal string values below must match theirs
 * exactly. The Clackpad ⟷ Haptics + Audio Workbench integration contract is the
 * source of truth for these values (tracked as docs/CLACKPAD_CONTRACT.md in the
 * Workbench's own repo, not this one); change them here only in lockstep with
 * that document and the Workbench side.
 */
object WorkbenchHandoff {
    /** The Workbench app's applicationId. */
    const val PACKAGE = "dev.hnm.workbench.android"

    /** Fully-qualified Workbench activity Clackpad targets explicitly — never an
     *  implicit action match, so no <queries> entry is needed on this manifest. */
    const val ACTIVITY_CLASS = "dev.hnm.workbench.android.WorkbenchActivity"

    /** Launch action: Clackpad → Workbench, asking it to open pre-seeded for one role. */
    const val ACTION_DESIGN_HAPTIC = "dev.hnm.workbench.action.DESIGN_HAPTIC"

    /** String extra, required on launch: one of [VALID_ROLES]. */
    const val EXTRA_ROLE = "dev.hnm.workbench.extra.ROLE"

    /** String extra, required on launch: the caller's own package name
     *  (i.e. literally `packageName` at the call site — "com.clackpad.ime"). */
    const val EXTRA_SOURCE = "dev.hnm.workbench.extra.SOURCE"

    /** String extra on the Activity Result (round-trip hand-off, delivery
     *  mechanism (a)): the exported clackpad-haptic JSON payload, read by
     *  SettingsActivity.onActivityResult's REQ_HAPTIC_WORKBENCH case and
     *  handed to importHapticJson. */
    const val EXTRA_RESULT_JSON = "dev.hnm.workbench.extra.RESULT_JSON"

    /** MIME type for a standalone (ACTION_SEND / ACTION_VIEW) clackpad-haptic hand-off. */
    const val HAPTIC_MIME = "application/vnd.clackpad.haptic+json"

    /** Clackpad's own `HorizKeebService.vibrate(type)` vocabulary — the closed set
     *  of valid `role` values. The Workbench adopts this set verbatim. */
    val VALID_ROLES = setOf("key", "del", "action", "suggest", "swipe")
}
