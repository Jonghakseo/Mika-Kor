// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.settings.ui

import com.wangzan101.mika.core.remote.RelayGateway
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

/**
 * On pairing failure, "the pairing code is invalid or expired" is shown only when the gateway explicitly rejects the pairing code; everything else is a generic failure.
 * Failures of the switch and of unpairing don't start blaming the pairing code just because the gateway returns 401/403.
 */
class RelayFailureTest {
    private val rejected = RelayGateway.Failure(unauthorized = true)
    private val unreachable = RelayGateway.Failure()
    private val other = IOException("storage unavailable")

    @Test fun rejectedPairingCodeIsItsOwnReason() {
        assertEquals(RelayFailure.PairingRejected, relayFailure(pairing = true, rejected))
    }

    @Test fun gatewayAndNetworkTroubleStayGeneric() {
        assertEquals(RelayFailure.Generic, relayFailure(pairing = true, unreachable))
        assertEquals(RelayFailure.Generic, relayFailure(pairing = true, other))
    }

    @Test fun onlyPairingCanBeReportedAsARejectedCode() {
        assertEquals(RelayFailure.Generic, relayFailure(pairing = false, rejected))
        assertEquals(RelayFailure.Generic, relayFailure(pairing = false, unreachable))
        assertEquals(RelayFailure.Generic, relayFailure(pairing = false, other))
    }

    /** When the gateway rate-limits, the thing to do is wait a minute: a reason of its own, not falling into the generic hint that sends people to check the address, network and pairing code. */
    @Test fun rateLimitedPairingIsItsOwnReason() {
        assertEquals(RelayFailure.PairingRateLimited, relayFailure(pairing = true, RelayGateway.Failure(rateLimited = true)))
    }

    @Test fun rateLimitingIsOnlyReportedWhilePairing() {
        assertEquals(RelayFailure.Generic, relayFailure(pairing = false, RelayGateway.Failure(rateLimited = true)))
    }
}
