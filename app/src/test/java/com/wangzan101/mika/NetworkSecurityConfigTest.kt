// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guard for the network security config: self-hosted services on a company intranet connect directly thanks to these two declarations (cleartext http + user-installed CAs);
 * removing either one degrades to "encrypted endpoints that only trust system certificates", and the case in #361 can no longer connect.
 */
class NetworkSecurityConfigTest {

    private fun baseConfig(): Element {
        val file = File("src/main/res/xml/network_security_config.xml")
        assertTrue("network security config not found from ${File(".").absolutePath}", file.exists())
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val configs = doc.getElementsByTagName("base-config")
        assertEquals("expected exactly one base-config", 1, configs.length)
        return configs.item(0) as Element
    }

    /** Model services users run themselves on this phone or the local network mostly have only http; without this they all fail to connect. */
    @Test
    fun cleartextStaysPermitted() {
        assertEquals("true", baseConfig().getAttribute("cleartextTrafficPermitted"))
    }

    /**
     * Self-hosted endpoints signed by a company's internal CA (GPUStack/vLLM and the like) depend entirely on the user CA entry: once anchors are declared explicitly, the system by default
     * no longer accepts user certificates, and ordinary users without root cannot install into the system trust store. Installing a CA requires the user to act in system settings.
     */
    @Test
    fun trustAnchorsIncludeUserInstalledCertificates() {
        val anchors = baseConfig().getElementsByTagName("certificates")
        val sources = (0 until anchors.length).map { (anchors.item(it) as Element).getAttribute("src") }
        assertEquals(setOf("system", "user"), sources.toSet())
    }
}
