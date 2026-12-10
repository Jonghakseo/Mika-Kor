// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.device

import java.util.Locale

/**
 * Vendor family: several brands from the same company with the same system skin count as one family. Recognized by Build.MANUFACTURER, falling back to Build.BRAND;
 * if neither is recognized it is [Generic], using the generic (AOSP) approach. To add a brand: add it to the [names] of the corresponding family.
 */
enum class VendorFamily(vararg val names: String) {
    Google("google"),
    Xiaomi("xiaomi", "redmi", "poco"),
    Oplus("oppo", "oneplus", "realme"),
    Vivo("vivo", "iqoo"),
    Honor("honor"),
    Huawei("huawei"),
    Samsung("samsung"),
    Generic;

    /**
     * Muting the phone microphone during a call (Telecom setMuted) mutes the whole uplink, so even the audio the AI injects into the uplink can't go out, and the other party hears silence for the whole call.
     * On these models the phone microphone is not muted during AI calls; the generic approach still mutes it, so that sound around the phone doesn't go into the uplink.
     * Huawei (EMUI / HarmonyOS) is backed by real-device evidence. Since 2020 Honor runs MagicOS, which is not the same system as Huawei's; whether to add it is decided after confirming on an Honor test phone.
     */
    val callMuteSilencesInjectedUplink: Boolean get() = this == Huawei
}

/** System skin (the layer a vendor changes on top of Android); [label] is the name written into reports. */
enum class SystemSkin(val label: String) {
    HyperOS("HyperOS"),
    MIUI("MIUI"),
    ColorOS("ColorOS"),
    OxygenOS("OxygenOS"),
    RealmeUI("realme UI"),
    MagicOS("MagicOS"),
    OriginOS("OriginOS"),
    OneUI("One UI"),
    HarmonyOS("HarmonyOS"),
    EMUI("EMUI"),
}

/**
 * Device profile: vendor family, system skin name, skin version (raw) and major version. Inputs use only public information: Build fields and system properties,
 * read by the App and passed in (nothing here touches Android APIs). When the skin isn't recognized, [skin] is null and [family] decides; if the family isn't recognized either, it is [VendorFamily.Generic].
 * Every brand-specific adaptation (Developer options guidance, debugging security switch hints, call audio hints...) looks it up here instead of each keeping its own brand list.
 */
data class DeviceProfile(
    val family: VendorFamily,
    val skin: SystemSkin? = null,
    val skinVersion: String? = null,
    val skinMajor: Int? = null,
) {
    /** The ROM line in the report: `Xiaomi, HyperOS OS2.0.5 (major 2)`; writes `skin unknown` when the skin isn't recognized. */
    val rom: String
        get() {
            val s = skin ?: return "${family.name}, skin unknown"
            val version = skinVersion?.let { " $it" }.orEmpty()
            val major = skinMajor?.let { " (major $it)" }.orEmpty()
            return "${family.name}, ${s.label}$version$major"
        }

    companion object {
        val Generic = DeviceProfile(VendorFamily.Generic)

        private const val HYPER_OS = "ro.mi.os.version.name"
        private const val MIUI = "ro.miui.ui.version.name"
        private const val REALME_UI = "ro.build.version.realmeui"
        private const val OXYGEN_OS = "ro.oxygen.version"
        private const val ORIGIN_OS = "ro.vivo.os.build.display.id"
        private const val ONE_UI = "ro.build.version.oneui"
        private const val HARMONY_OS = "hw_sc.build.platform.version"
        private const val EMUI = "ro.build.version.emui"

        private val colorOsProperties = listOf(
            "ro.build.version.oplusrom.display",
            "ro.product.version",
            "ro.build.version.oplusrom",
            "ro.build.version.opporom",
        )
        private val magicOsProperties = listOf(
            "ro.honor.version.magic",
            "ro.build.version.magic",
            "ro.build.magic.version",
            "ro.build.version.magicos",
        )
        private val versionPrefix = Regex("""^(?:V|OS)?\s*([0-9]{1,2})(?:$|[.\s_-])""", RegexOption.IGNORE_CASE)
        private val originOcean = Regex("""^OriginOS[\s_-]+Ocean(?:$|[.\s_-])""", RegexOption.IGNORE_CASE)

        /** Only recognizes the vendor family and reads no system properties, so it can be called anywhere. The official emulator (product is sdk_gphone.../sdk_phone...) counts as Google. */
        fun family(manufacturer: String?, brand: String?, product: String? = null): VendorFamily {
            val p = product?.trim().orEmpty()
            if (p.startsWith("sdk_gphone") || p.startsWith("sdk_phone")) return VendorFamily.Google
            for (name in listOf(manufacturer, brand)) {
                val n = name?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty) ?: continue
                VendorFamily.entries.firstOrNull { n in it.names }?.let { return it }
            }
            return VendorFamily.Generic
        }

        /**
         * Recognizes the vendor family, then the skin and version from that family's system properties and Build.DISPLAY. [property] is only read for the recognized family; returns null when unreadable.
         * Reading system properties starts a process, so call this on a background thread.
         */
        fun resolve(
            manufacturer: String?,
            brand: String?,
            product: String?,
            display: String,
            incremental: String,
            property: (String) -> String?,
        ): DeviceProfile {
            val family = family(manufacturer, brand, product)
            fun value(name: String): String? = property(name)?.trim()?.takeIf(String::isNotEmpty)
            fun skin(skin: SystemSkin, version: String, major: Int?) = DeviceProfile(family, skin, version, major)
            val none = DeviceProfile(family)

            return when (family) {
                VendorFamily.Xiaomi -> {
                    val hyper = value(HYPER_OS) ?: display.namedVersion("HyperOS")
                    if (hyper != null) return skin(SystemSkin.HyperOS, hyper, major(hyper, "HyperOS"))
                    val miui = value(MIUI) ?: display.namedVersion("MIUI") ?: return none
                    skin(SystemSkin.MIUI, miui, major(miui, "MIUI") ?: major(incremental, "MIUI"))
                }
                VendorFamily.Oplus -> {
                    val realme = value(REALME_UI) ?: display.namedVersion("RealmeUI")
                    if (realme != null) return skin(SystemSkin.RealmeUI, realme, major(realme, "RealmeUI"))
                    val oxygen = value(OXYGEN_OS) ?: display.namedVersion("OxygenOS")
                    if (oxygen != null) return skin(SystemSkin.OxygenOS, oxygen, major(oxygen, "OxygenOS"))
                    val color = colorOsProperties.firstNotNullOfOrNull(::value) ?: display.namedVersion("ColorOS") ?: return none
                    skin(SystemSkin.ColorOS, color, major(color, "ColorOS"))
                }
                VendorFamily.Honor -> {
                    val magic = magicOsProperties.firstNotNullOfOrNull(::value) ?: display.namedVersion("MagicOS") ?: return none
                    skin(SystemSkin.MagicOS, magic, major(magic, "MagicOS"))
                }
                VendorFamily.Vivo -> {
                    val origin = value(ORIGIN_OS)?.namedVersion("OriginOS") ?: display.namedVersion("OriginOS") ?: return none
                    skin(SystemSkin.OriginOS, origin, if (originOcean.containsMatchIn(origin)) 2 else major(origin, "OriginOS"))
                }
                VendorFamily.Samsung -> {
                    // ro.build.version.oneui looks like 60101: major * 10000 + minor * 100 + patch
                    val code = value(ONE_UI)?.toIntOrNull() ?: return none
                    skin(SystemSkin.OneUI, "${code / 10000}.${code / 100 % 100}", code / 10000)
                }
                VendorFamily.Huawei -> {
                    value(HARMONY_OS)?.let { return skin(SystemSkin.HarmonyOS, it, major(it, "HarmonyOS")) }
                    val emui = value(EMUI) ?: return none
                    skin(SystemSkin.EMUI, emui, major(emui, "EmotionUI"))
                }
                VendorFamily.Google, VendorFamily.Generic -> none
            }
        }

        private fun String.namedVersion(prefix: String): String? = trim().takeIf { it.startsWith(prefix, ignoreCase = true) }

        private fun major(raw: String?, romName: String): Int? {
            val version = raw?.trim() ?: return null
            val number = if (version.startsWith(romName, ignoreCase = true)) {
                version.drop(romName.length).trimStart(' ', '_', '-')
            } else {
                version
            }
            return versionPrefix.find(number)?.groupValues?.get(1)?.toIntOrNull()
        }
    }
}
