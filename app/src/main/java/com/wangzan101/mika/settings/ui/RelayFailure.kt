// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings.ui

import com.wangzan101.mika.core.remote.RelayGateway

/** Why pairing failed: the gateway rejected the pairing code, the gateway rate-limited, or something else (couldn't connect, the gateway returned another error). */
enum class RelayFailure { PairingRejected, PairingRateLimited, Generic }

/**
 * Reasons the gateway states explicitly in the "Pair" step each get their own message: 401/403 with invalid_pairing_code means the pairing code was rejected, access_denied means pairing too often;
 * unable to connect, another gateway error, or an unexpected response all count as a generic failure. Failures of the switch, unpairing and similar actions always use the generic message and are unaffected.
 */
internal fun relayFailure(pairing: Boolean, e: Throwable): RelayFailure {
    val failure = e as? RelayGateway.Failure ?: return RelayFailure.Generic
    return when {
        !pairing -> RelayFailure.Generic
        failure.unauthorized -> RelayFailure.PairingRejected
        failure.rateLimited -> RelayFailure.PairingRateLimited
        else -> RelayFailure.Generic
    }
}
