package xyz.mdhv.clackpad

/**
 * A do-nothing [ToolsHost] for tests that put ONE tab view on a canvas at a size of their own
 * choosing (the AI card layout guard, the type-scale census) — no service, no board. Override what
 * a test needs; [capabilities] and [proUnlocked] are plain constructor knobs.
 */
open class FakeToolsHost(
    private val privateMode: Boolean = false,
    final override val proUnlocked: Boolean = true,
    private val aiAvailable: Boolean = true,
    private val translateTarget: String = "Spanish",
) : ToolsHost {
    override fun commitText(text: String) {}
    override fun commitPastedText(text: String) {}
    override fun vibrate(type: String) {}
    override fun openSettings() {}
    override fun openSettingsSection(section: String) {}
    override fun getSelectionInfo(): String = "{}"
    override fun textBeforeCursor(n: Int): String = "The quick brown fox jumps over the lazy dog."
    override fun textAfterCursor(n: Int): String = ""
    override fun speak(text: String) {}
    override fun clipHistory(): String = "[]"
    override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {}
    override fun clipDelete(id: String) {}
    override fun clipClear() {}
    override fun gifList(): String = "[]"
    override fun insertGif(name: String) {}
    override fun gifSearchOnline(query: String) {}
    override fun insertGifOnline(url: String) {}
    override fun stickerList(): String = "[]"
    override fun insertSticker(name: String) {}
    override fun saveStickerPng(bytes: ByteArray): String = ""
    override fun insertSignaturePng(bytes: ByteArray) {}
    override fun recognizeInk(payload: String) {}
    override fun aiSupported(): Boolean = aiAvailable
    override fun aiRewrite(text: String, tone: String) {}
    override fun aiComplete(context: String) {}
    override fun translateText(text: String) {}
    override fun autoTranslate(source: String) {}
    override fun addNeverCorrectWord(w: String) {}
    override fun learnedWords(): String = "{}"
    override fun saveLearnedWords(json: String) {}
    override fun startVoice() {}
    override fun holdVoiceStart() {}
    override fun holdVoiceStop() {}
    override fun setVoiceHoldMode(on: Boolean) {}
    override fun recoveryHistory(): String = "[]"
    override fun recoveryDelete(id: String) {}
    override fun recoveryClear() {}
    override fun setFloatMode(on: Boolean): String = "ok"
    override fun setFloatPreset(i: Int) {}
    override fun setOneHand(mult: Int, side: String) {}
    override fun setDictLang(v: String) {}
    override fun lastLang2(): String = ""
    override fun setLang2(v: String) {}
    override fun translateTargetLabel(): String = translateTarget
    override val capabilities: ToolsCapabilities
        get() = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = privateMode,
            aiAvailable = aiAvailable, onlineGifAllowed = true,
        )
}

/** A [ToolsTabEnv] at design-unit scale [scale] (px per du) for a tab view built outside a panel. */
class FakeToolsEnv(
    override val host: ToolsHost,
    override val scale: Float = 1f,
    override val navLayout: String = "hfixed",
) : ToolsTabEnv {
    override val theme: SkinTheme = SkinTheme()
    override fun closePanel() {}
    override fun switchTab(id: String) {}
}
