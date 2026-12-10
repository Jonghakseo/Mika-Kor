// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.setup

import com.wangzan101.mika.core.device.DeviceProfile
import com.wangzan101.mika.core.device.SystemSkin
import com.wangzan101.mika.core.device.VendorFamily
import com.wangzan101.mika.device.DeviceProfiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class DeveloperOptionsStart { AboutPhone, DeveloperOptions }

internal enum class DeveloperOptionsAction { TapVersion, EnableSwitch }

internal enum class WirelessSetupLayout { Standard, DetailsSwitch, DeveloperOptionsSwitch }

internal data class DeveloperOptionsProfile(
    val start: DeveloperOptionsStart,
    val intermediateLabels: Set<String> = emptySet(),
    val targetLabels: Set<String>,
    val action: DeveloperOptionsAction,
    val targetResourceNames: Set<String> = emptySet(),
    val maxVersionTaps: Int = 9,
    val wirelessLayout: WirelessSetupLayout = WirelessSetupLayout.DetailsSwitch,
)

/**
 * The Developer options entry point the system offers is chosen by ROM and major version. For recognized ROMs, assist only on checked major versions; other versions return null and the user does it manually;
 * unrecognized brands are tried with the stock Android (AOSP) settings pages, and when the tap can't be made the setup guide falls back to the manual steps.
 */
internal object DeveloperOptionsProfiles {
    private val buildNumberLabels = setOf("Build number", "版本号", "版本號", "版本號碼", "版本編號", "빌드번호", "빌드 번호")
    private val aosp = DeveloperOptionsProfile(
        start = DeveloperOptionsStart.AboutPhone,
        targetLabels = buildNumberLabels,
        action = DeveloperOptionsAction.TapVersion,
        targetResourceNames = setOf("build_number"),
        maxVersionTaps = 7,
        wirelessLayout = WirelessSetupLayout.Standard,
    )
    // Samsung One UI: "Build number" is in "Software information" under "About phone"
    private val oneUi = aosp.copy(intermediateLabels = setOf("Software information", "软件信息", "軟體資訊", "軟件資訊", "소프트웨어 정보"))
    private val hyperOs = DeveloperOptionsProfile(
        start = DeveloperOptionsStart.AboutPhone,
        targetLabels = setOf("OS version", "OS版本", "OS 版本"),
        action = DeveloperOptionsAction.TapVersion,
    )
    private val miui = DeveloperOptionsProfile(
        start = DeveloperOptionsStart.AboutPhone,
        targetLabels = setOf("MIUI version", "MIUI版本", "MIUI 版本"),
        action = DeveloperOptionsAction.TapVersion,
    )
    private val colorOs = DeveloperOptionsProfile(
        start = DeveloperOptionsStart.AboutPhone,
        intermediateLabels = setOf("Version", "Version information", "Version info", "版本信息", "版本資訊", "版本資料"),
        targetLabels = buildNumberLabels,
        action = DeveloperOptionsAction.TapVersion,
        targetResourceNames = setOf("build_number"),
    )
    private val magicOs = DeveloperOptionsProfile(
        start = DeveloperOptionsStart.AboutPhone,
        targetLabels = buildNumberLabels,
        action = DeveloperOptionsAction.TapVersion,
        targetResourceNames = setOf("build_number"),
    )
    private val originOs = DeveloperOptionsProfile(
        start = DeveloperOptionsStart.DeveloperOptions,
        targetLabels = setOf("Developer options", "开发者选项", "开发人员选项", "開發者選項", "開發人員選項", "개발자 옵션"),
        action = DeveloperOptionsAction.EnableSwitch,
        targetResourceNames = setOf("development_settings_title"),
    )

    suspend fun forDevice(): DeveloperOptionsProfile? = withContext(Dispatchers.IO) { forProfile(DeviceProfiles.current) }

    internal fun resolve(
        manufacturer: String,
        product: String,
        display: String,
        incremental: String,
        property: (String) -> String?,
    ): DeveloperOptionsProfile? = forProfile(DeviceProfile.resolve(manufacturer, null, product, display, incremental, property))

    internal fun forProfile(device: DeviceProfile): DeveloperOptionsProfile? {
        val major = device.skinMajor
        return when (device.family) {
            VendorFamily.Google -> aosp
            VendorFamily.Xiaomi -> when (device.skin) {
                SystemSkin.HyperOS -> hyperOs.takeIf { major.isIn(1..4) }
                SystemSkin.MIUI -> when (major) {
                    12 -> miui.copy(wirelessLayout = WirelessSetupLayout.DeveloperOptionsSwitch)
                    13, 14 -> miui
                    else -> null
                }
                else -> null
            }
            VendorFamily.Oplus -> when (device.skin) {
                SystemSkin.RealmeUI -> when (major) {
                    in 2..6 -> colorOs
                    7 -> colorOs.copy(wirelessLayout = WirelessSetupLayout.DeveloperOptionsSwitch)
                    else -> null
                }
                SystemSkin.ColorOS -> when (major) {
                    in 11..15 -> colorOs
                    16, 17 -> colorOs.copy(wirelessLayout = WirelessSetupLayout.DeveloperOptionsSwitch)
                    else -> null
                }
                // OxygenOS hasn't been checked yet, same as an unrecognized version: the user does it manually
                else -> null
            }
            VendorFamily.Honor -> magicOs.takeIf { device.skin == SystemSkin.MagicOS && major.isIn(7..11) }
            VendorFamily.Vivo -> originOs.takeIf { device.skin == SystemSkin.OriginOS && major.isIn(1..7) }
            VendorFamily.Samsung -> oneUi
            VendorFamily.Huawei, VendorFamily.Generic -> aosp
        }
    }

    private fun Int?.isIn(range: IntRange): Boolean = this != null && this in range
}
