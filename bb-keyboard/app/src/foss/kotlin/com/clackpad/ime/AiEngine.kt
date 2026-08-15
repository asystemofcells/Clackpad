package com.clackpad.ime

import android.content.Context

/**
 * `foss` flavor stub for [AiEngine] — no ML Kit GenAI / Smart Reply on this
 * store.
 *
 * Rewriting/Proofreading (AICore/Gemini Nano) and Smart Reply are all
 * Google-proprietary, Play-tied SDKs that F-Droid's inclusion policy
 * disallows; they are excluded from this flavor's dependency graph
 * entirely (see the verdict table in `docs/ARCHITECTURE_NOTES.md` "Flavor
 * design"). This class exists so `HorizKeebService`/`SettingsActivity` —
 * shared `src/main` code — need zero changes to their AI call sites: same
 * public surface as `app/src/play/kotlin/.../AiEngine.kt`
 * (`get`/`isSupported`/`checkSupport`/`rewrite`/`proofread`/`smartReply`),
 * always reporting "unsupported".
 *
 * This is not a functional regression for a Play-less user: `play`'s
 * `AiEngine` already reports unsupported (gracefully) on any chipset
 * without a real AICore, and `checkFeatureStatus()` is itself gated behind
 * Play-services-backed infra ML Kit needs internally. BYO-AI (`RemoteAi`)
 * and the downloadable local model (`LocalModelAi`, MediaPipe — no Play tie
 * at all) are unaffected in `foss` and remain the two ways to power AI
 * tools on this store; callers already try both before ever reaching this
 * class.
 */
class AiEngine private constructor(@Suppress("UNUSED_PARAMETER") appContext: Context) {

    fun rewrite(text: String, tone: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        onError("model unavailable on this device")
    }

    fun proofread(text: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        onError("model unavailable on this device")
    }

    fun smartReply(precedingText: String, onResult: (List<String>) -> Unit) {
        onResult(emptyList())
    }

    fun checkSupport(onResult: (Boolean) -> Unit) {
        onResult(false)
    }

    companion object {
        @Volatile private var instance: AiEngine? = null

        fun get(context: Context): AiEngine =
            instance ?: synchronized(this) {
                instance ?: AiEngine(context).also { instance = it }
            }

        /** Always false in this stub — no on-device GenAI/Smart Reply on this store. */
        fun isSupported(@Suppress("UNUSED_PARAMETER") context: Context): Boolean = false
    }
}
