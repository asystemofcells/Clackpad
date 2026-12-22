package xyz.mdhv.clackpad

/**
 * What the Clackpad Pro section says while Google Play is being asked for the price, once it has answered, and when it
 * cannot answer (no Play Store, offline, or the product is not on sale on this account). Pure, so it is unit-tested.
 *
 * The price is only ever the one Play returned: showing a made-up figure would be wrong in every other currency, and a
 * button that says "Unlock" while nothing can be bought is a dead end.
 */
object ProOffer {
    enum class State { CONNECTING, READY, UNAVAILABLE }

    fun stateFor(price: String?, failed: Boolean): State = when {
        !price.isNullOrBlank() -> State.READY
        failed -> State.UNAVAILABLE
        else -> State.CONNECTING
    }

    fun button(state: State, price: String?): String = when (state) {
        State.READY -> "Unlock Clackpad Pro ($price, one-time)"
        State.CONNECTING -> "Asking Google Play for the price…"
        State.UNAVAILABLE -> "Try Google Play again"
    }

    /** The status line under the button; empty when there is nothing to say. A label, not help text (SettingsHelpGuardTest). */
    fun note(state: State): String = when (state) {
        State.UNAVAILABLE -> "Not on sale on this device right now"
        else -> ""
    }

    /** Restore's answer. [reached] is false when Play could not be asked at all. */
    fun restoreMessage(reached: Boolean, owned: Boolean): String = when {
        !reached -> "Couldn't reach Google Play. Try again in a moment."
        owned -> "Clackpad Pro restored."
        else -> "No Clackpad Pro purchase found on this Google account."
    }
}
