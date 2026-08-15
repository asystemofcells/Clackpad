package com.clackpad.ime

import android.content.Context

/**
 * `foss` flavor stub for [InkRecognizer] — no ML Kit Digital Ink on this
 * store.
 *
 * The Digital Ink model can only ever download via ML Kit's
 * `RemoteModelManager`, which is itself Play-services-backed — so on a
 * Play-less device the real `play`-flavor implementation
 * (`app/src/play/kotlin/.../InkRecognizer.kt`) already degrades to
 * permanent, graceful failure today (see the verdict table in
 * `docs/ARCHITECTURE_NOTES.md` "Flavor design"). This stub keeps the exact
 * same public surface (`recognize`) so `HorizKeebService`'s `recognizeInk()`
 * bridge method needs zero changes, and always reports the same failure —
 * Draw mode's handwriting-to-text action simply never succeeds on this
 * store, exactly as it never succeeds on a Play-less `play` install.
 */
object InkRecognizer {
    fun recognize(
        @Suppress("UNUSED_PARAMETER") ctx: Context,
        @Suppress("UNUSED_PARAMETER") payload: String,
        @Suppress("UNUSED_PARAMETER") onResult: (String) -> Unit,
        onError: () -> Unit
    ) {
        onError()
    }
}
