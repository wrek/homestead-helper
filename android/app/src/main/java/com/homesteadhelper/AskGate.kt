package com.homesteadhelper

/**
 * The away-ask gate and its wording (v3.74, 2026-12-30,
 * the user's Pi-witness rule). Pure logic, no Android
 * dependencies, so the gating can be unit-tested off
 * the device.
 *
 * The ask exists for one situation: the cabin needs
 * heat and this phone's session to the heater just
 * failed. Its wording states exactly that — the
 * session failure as itself — and never a presence
 * claim about phones or anyone being home. (The
 * v3.73 wording, "no phone in range", reported the
 * phone's own radio outcome as a presence fact; the user
 * received it on the phone in his hand, in the house,
 * with the heater running under the phone's control.)
 *
 * The Pi-witness gate: while the Pi on site hears the
 * house (its witness fact fresh in the feed), the ask
 * is suppressed. Phone absence is a control question,
 * not a presence fact, while the Pi hears the house —
 * and a start-need with no phone contact is a fact
 * for the stand-in chain, not an absence alarm.
 */
object AskGate {

    fun shouldRaise(
        loopOn: Boolean,
        truthF: Double?,
        bandLow: Double,
        truthAgeMs: Long?,
        staleMs: Long,
        alreadyPending: Boolean,
        witnessFresh: Boolean
    ): Boolean {
        if (!loopOn) return false
        if (alreadyPending) return false
        if (witnessFresh) return false
        if (truthF == null || truthAgeMs == null) return false
        if (truthAgeMs > staleMs) return false
        if (truthF > bandLow) return false
        return true
    }

    fun reason(): String =
        "Cabin below the band and this phone could not " +
            "reach the heater just now."

    fun title(): String =
        "Cabin heater: start wanted, could not reach heater"

    fun body(truthF: Double, bandLow: Double): String =
        String.format(
            "The cabin is at %.0f °F, below the %.0f °F " +
                "band, and this phone could not reach the " +
                "heater just now, so it could not light it. " +
                "A start will be possible when this phone " +
                "can reach the heater again; your tap on " +
                "the Heater tab is the yes.",
            truthF, bandLow
        )
}
