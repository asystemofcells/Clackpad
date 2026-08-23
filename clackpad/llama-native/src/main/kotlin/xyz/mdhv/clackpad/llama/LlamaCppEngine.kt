package xyz.mdhv.clackpad.llama

import android.content.Context
import java.util.concurrent.Executors

/**
 * JNI bridge to the vendored llama.cpp build in this module's `src/main/cpp`
 * (see that directory's CMakeLists.txt for exactly which upstream commit is
 * built, and clackpad_llama_jni.cpp for the native side of every `native*`
 * call below).
 *
 * PORT NOTE: this is a deliberate adaptation of Nooz's own
 * `LlamaCppEngine` (a sibling app in the same owner's constellation, which
 * ships the same llama.cpp build for its own local-model feature), not a
 * byte-for-byte copy. Nooz's version confines every native call to a
 * `kotlinx.coroutines` single-thread dispatcher and exposes a `suspend fun`.
 * Clackpad has NO coroutines dependency anywhere in its codebase — every
 * other on-device AI call here (`LocalModelAi`, `AiEngine`) already uses a
 * raw background `Thread` + a callback, so this engine matches that
 * convention with a single-thread [java.util.concurrent.ExecutorService]
 * instead: the same "exactly one thread ever touches the native globals"
 * guarantee llama.cpp's C state needs, without adding a new build
 * dependency for one file.
 *
 * PRIVACY: every call here runs entirely on-device, on a model file the user
 * explicitly downloaded or imported. No prompt or output is logged,
 * persisted, or transmitted — nothing in this module touches the network at
 * all (see CMakeLists.txt's LLAMA_OPENSSL=OFF and the module-level kdoc).
 */
class LlamaCppEngine private constructor(context: Context) {
    private val nativeLibDir = context.applicationInfo.nativeLibraryDir
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "clackpad-llama").apply { isDaemon = true }
    }

    @Volatile private var backendReady = false
    @Volatile private var loadedModelPath: String? = null
    /** Null until the first real attempt (lazy — this module's whole point
     *  is to be a no-op cost on a device that never touches local GGUF
     *  models); `false` forever after the FIRST [UnsatisfiedLinkError],
     *  e.g. an armeabi-v7a device with no `libclackpad-llama.so` in the APK
     *  at all (this module is deliberately arm64-v8a-only — see
     *  build.gradle.kts). Never retried once false: a missing/incompatible
     *  native lib is a per-process fact, not a transient failure. */
    @Volatile private var nativeLibAvailable: Boolean? = null

    private external fun nativeInit(nativeLibDir: String)
    private external fun nativeLoad(modelPath: String): Int
    private external fun nativePrepare(): Int
    private external fun nativeProcessSystemPrompt(systemPrompt: String): Int
    private external fun nativeProcessUserPrompt(userPrompt: String, predictLength: Int): Int
    private external fun nativeGenerateNextToken(): String?
    private external fun nativeUnload()

    /** True once the native library has been confirmed loadable on this
     *  device/ABI — cheap to call repeatedly (memoized after the first real
     *  attempt, which only happens from [complete] on the executor thread,
     *  never eagerly). */
    fun isAvailable(): Boolean = nativeLibAvailable != false

    private fun ensureBackend(): Boolean {
        if (backendReady) return true
        if (nativeLibAvailable == false) return false
        return try {
            System.loadLibrary(LIBRARY_NAME)
            nativeInit(nativeLibDir)
            backendReady = true
            nativeLibAvailable = true
            true
        } catch (e: UnsatisfiedLinkError) {
            nativeLibAvailable = false
            false
        }
    }

    /** Loads [modelPath] only if it isn't already the resident model — repeated calls with the same path are cheap. */
    private fun ensureModel(modelPath: String): Boolean {
        if (!ensureBackend()) return false
        if (loadedModelPath == modelPath) return true
        if (loadedModelPath != null) nativeUnload()
        loadedModelPath = null
        if (nativeLoad(modelPath) != 0) return false
        if (nativePrepare() != 0) return false
        loadedModelPath = modelPath
        return true
    }

    /**
     * One-shot completion, run on this engine's single background thread.
     * [systemPrompt] + [userPrompt] in; [onResult] gets the model's full
     * reply, [onError] fires on any native-side failure (a corrupt/
     * unsupported-architecture GGUF, a decode error, an over-length prompt
     * the native side rejected, or no native library available at all on
     * this device/ABI). [onResult]/[onError] run on [callbackExecutor]
     * (default: the calling thread is NOT assumed — callers pass their own
     * main-thread poster, matching `LocalModelAi.run`'s `Handler(mainLooper)`
     * convention).
     *
     * Every call re-sends the system prompt first — Clackpad's two
     * capabilities (rewrite, complete) are each single-turn, never a
     * back-and-forth conversation, so there's no reason to keep, and every
     * reason not to keep, state from a previous call bleeding into the next.
     */
    fun complete(
        modelPath: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
        callbackExecutor: (Runnable) -> Unit,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        executor.execute {
            val result = runCatching {
                if (!ensureModel(modelPath)) return@runCatching null
                if (nativeProcessSystemPrompt(systemPrompt) != 0) return@runCatching null
                if (nativeProcessUserPrompt(userPrompt, maxTokens) != 0) return@runCatching null
                val out = StringBuilder()
                while (true) {
                    val piece = nativeGenerateNextToken() ?: break
                    out.append(piece)
                }
                out.toString().trim()
            }.getOrNull()
            callbackExecutor(Runnable {
                if (result.isNullOrBlank()) onError("local model inference failed or produced no output")
                else onResult(result)
            })
        }
    }

    /** Release the loaded model (e.g. after the user deletes or swaps it).
     *  Runs on the same single-thread executor as [complete] so it can never
     *  race a call already touching the native globals. */
    fun unload() {
        executor.execute {
            if (loadedModelPath != null) {
                runCatching { nativeUnload() }
                loadedModelPath = null
            }
        }
    }

    companion object {
        private const val LIBRARY_NAME = "clackpad-llama"

        @Volatile private var instance: LlamaCppEngine? = null

        /** One engine, one loaded model, for the process's lifetime — matches llama.cpp's own process-global native state. */
        fun getInstance(context: Context): LlamaCppEngine =
            instance ?: synchronized(this) {
                instance ?: LlamaCppEngine(context.applicationContext).also { instance = it }
            }
    }
}
