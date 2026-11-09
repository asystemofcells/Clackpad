package xyz.mdhv.clackpad

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * item5-x1 — before this gap, [AppPrivacyRules.isNeverLearnApp] had ZERO
 * callers despite a comment in `SettingsActivity.buildPrivacy` (and the
 * section's own hint) asserting it was already wired from
 * `HorizKeebService`. This pins down the two predicates HorizKeebService's
 * `isNeverLearnField`/`computePrivateMode` actually compose:
 * `isNeverLearnField(ei) = isSensitiveField(ei) || isNeverLearnApp(ctx, pkg)`,
 * kept deliberately SEPARATE from `computePrivateMode` (which only consults
 * [AppPrivacyRules.isForceIncognitoApp]) — a user who ticks ONLY "Never learn
 * from this app" must not also lose clipboard capture, AI context or voice
 * dictation, which folding the two together would do.
 *
 * `isNeverLearnField`/`computePrivateMode` themselves are private members of
 * `HorizKeebService` (an `InputMethodService`) and, per this codebase's own
 * established pattern (see [InlineChipSizingTest]'s doc), are not exercised
 * directly by a JVM/Robolectric test — this file covers the one piece of
 * NEW logic item5-x1 actually adds: [AppPrivacyRules.isNeverLearnApp] itself,
 * and that it is independent of [AppPrivacyRules.isForceIncognitoApp].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppPrivacyRulesTest {

    @Test
    fun `neverLearn-only rule is reported by isNeverLearnApp`() {
        val ctx = RuntimeEnvironment.getApplication()
        AppPrivacyRules.addOrUpdateRule(ctx, AppPrivacyRule("com.example.chat", neverLearn = true, forceIncognito = false))
        assertTrue(AppPrivacyRules.isNeverLearnApp(ctx, "com.example.chat"))
    }

    @Test
    fun `neverLearn-only rule leaves isForceIncognitoApp false -- clipboard, AI and voice stay unaffected`() {
        val ctx = RuntimeEnvironment.getApplication()
        AppPrivacyRules.addOrUpdateRule(ctx, AppPrivacyRule("com.example.chat", neverLearn = true, forceIncognito = false))
        assertFalse(AppPrivacyRules.isForceIncognitoApp(ctx, "com.example.chat"))
    }

    @Test
    fun `sub-package of a neverLearn rule is also caught`() {
        val ctx = RuntimeEnvironment.getApplication()
        AppPrivacyRules.addOrUpdateRule(ctx, AppPrivacyRule("com.example", neverLearn = true, forceIncognito = false))
        assertTrue(AppPrivacyRules.isNeverLearnApp(ctx, "com.example.chat"))
    }

    @Test
    fun `an unrelated package is not caught`() {
        val ctx = RuntimeEnvironment.getApplication()
        AppPrivacyRules.addOrUpdateRule(ctx, AppPrivacyRule("com.example.chat", neverLearn = true, forceIncognito = false))
        assertFalse(AppPrivacyRules.isNeverLearnApp(ctx, "com.other.app"))
    }
}
