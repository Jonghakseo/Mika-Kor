// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device.shell

import kotlinx.coroutines.flow.MutableStateFlow

/** Used in tests and before the real implementation is wired in: records calls; the state is set by the caller. [pairingResult] is the state after [startPairing]. */
class FakeBuiltinShellControl(
    initial: BuiltinShellStatus = BuiltinShellStatus.NotPaired,
    var pairingResult: BuiltinShellStatus = BuiltinShellStatus.Running,
    var retryResult: BuiltinShellStatus = BuiltinShellStatus.Running,
) : BuiltinShellControl {
    override val status = MutableStateFlow(initial)
    override val pairingDiscovery = MutableStateFlow<PairingDiscovery>(PairingDiscovery.Idle)
    val calls = mutableListOf<String>()
    override var shizukuStart: Boolean = false
    override var transport: ShellTransport = ShellTransport.Auto

    override fun selectTransport(transport: ShellTransport) {
        calls += "transport=$transport"
        this.transport = transport
    }

    override fun startDiscovery() {
        calls += "discover"
        if (pairingDiscovery.value == PairingDiscovery.Idle) pairingDiscovery.value = PairingDiscovery.Searching
    }

    override fun stopDiscovery() {
        calls += "stopDiscovery"
        pairingDiscovery.value = PairingDiscovery.Idle
    }

    override suspend fun startPairing(code: String, port: Int?) {
        calls += "pair $code" + (port?.let { " $it" } ?: "")
        status.value = BuiltinShellStatus.Connecting
        status.value = pairingResult
    }

    override suspend fun retry() {
        calls += "retry"
        status.value = BuiltinShellStatus.Connecting
        status.value = retryResult
    }

    /** Tests flip this flag directly and then call [pauseChanged] to simulate the persisted pause flag changing. */
    var pausedFlag = false

    override val paused: Boolean get() = pausedFlag

    override fun pauseChanged() {
        calls += if (pausedFlag) "pause" else "resume"
        status.value = if (pausedFlag) BuiltinShellStatus.Paused else retryResult
    }

    override suspend fun unpair() {
        calls += "unpair"
        status.value = BuiltinShellStatus.NotPaired
    }
}
