// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.mcp

import com.wangzan101.mika.core.remote.RemoteAccess
import kotlinx.serialization.json.Json
import com.wangzan101.mika.core.remote.RemoteTaskApi
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Computer connection over USB: the computer turns it on with adb, it listens only on this phone's loopback, and the computer connects in through `adb forward`.
 * This is the contract with the computer: the content of the connection info file and the script run on the computer. Both use only commands present in stock Android sh and toybox.
 */
object McpUsb {
    /** Connection info file name, kept in the app's external files directory: from Android 11 other apps cannot read it; the computer reads it as shell over USB debugging. */
    const val INFO_FILE = "mcp-usb.json"

    /** File name of the script run on the computer, kept next to the "Start from a computer" script. */
    const val SCRIPT = "connect-computer.sh"

    private val pretty = Json { prettyPrint = true }

    /**
     * Connection info: the address and request headers the MCP client on the computer has to fill in, plus the port forward to run first.
     * [boot] is the ID of this boot (the same as `settings get global boot_count` reads in a shell); the script uses it to tell that the file is not a stale one left from a previous boot.
     */
    fun info(port: Int, token: String, boot: String): String = pretty.encodeToString(
        kotlinx.serialization.json.JsonObject.serializer(),
        buildJsonObject {
            put("api_version", 1)
            put("api_url", "http://127.0.0.1:$port${RemoteTaskApi.ROOT}")
            put("transport", "streamable-http")
            put("url", "http://127.0.0.1:$port${McpRpc.PATH}")
            putJsonObject("headers") { put("Authorization", "Bearer $token") }
            put("token", token)
            put("port", port)
            put("forward", forward(port))
            put("boot", boot)
        },
    ) + "\n"

    /** Command on the computer that forwards a local port to the phone's loopback port; run it again after replugging the cable. */
    fun forward(port: Int) = "adb forward tcp:$port tcp:$port"

    /**
     * Script the computer runs over USB debugging (`adb shell sh <scriptPath>`, with `off` appended to turn it off). It carries no password or token and can stay there.
     * Turn on: first run the "Start from a computer" script [helperScript] once (starts the phone helper if it is not running, otherwise just says so),
     * then as shell start Mika's foreground service [component] with action [onAction], wait until this boot's connection info file [infoPath] is written, and print it.
     * Turn off: start the same service with action [offAction], and wait until the connection info file is deleted (the token is invalidated with it).
     * It does not run unless it is shell: the service only accepts callers holding shell-level permissions, and ordinary apps cannot start it.
     */
    fun script(scriptPath: String, helperScript: String, infoPath: String, component: String, onAction: String, offAction: String, port: Int): String {
        val again = "adb shell sh $scriptPath"
        return """
            |#!/system/bin/sh
            |# Written by Mika. Lets AI tools on a computer use Mika over USB: $again   (turn off: $again off)
            |if [ "${'$'}(id -u)" != "2000" ]; then
            |  echo "Run this from a computer over USB: $again"
            |  exit 1
            |fi
            |info=${quote(infoPath)}
            |if [ "${'$'}1" = "off" ]; then
            |  out=${'$'}(am start-foreground-service -n ${quote(component)} -a ${quote(offAction)} 2>&1)
            |  case "${'$'}out" in *rror*|*xception*) echo "${'$'}out"; exit 1 ;; esac
            |  i=0
            |  while [ -f "${'$'}info" ]; do
            |    i=${'$'}((i + 1))
            |    if [ ${'$'}i -gt 10 ]; then echo "Mika did not confirm. Open Mika > Settings > Computer access (MCP) and turn off USB there."; exit 1; fi
            |    sleep 1
            |  done
            |  echo "Computer access over USB is off. The old token no longer works."
            |  exit 0
            |fi
            |if [ -f ${quote(helperScript)} ]; then
            |  sh ${quote(helperScript)} || echo "Phone control is not ready yet; tasks that operate apps wait until it is."
            |fi
            |boot=${'$'}(settings get global boot_count 2>/dev/null)
            |out=${'$'}(am start-foreground-service -n ${quote(component)} -a ${quote(onAction)} 2>&1)
            |case "${'$'}out" in *rror*|*xception*) echo "${'$'}out"; echo "Is Mika installed and up to date?"; exit 1 ;; esac
            |i=0
            |until grep -q "\"boot\": *\"${'$'}boot\"" "${'$'}info" 2>/dev/null; do
            |  i=${'$'}((i + 1))
            |  if [ ${'$'}i -gt 15 ]; then echo "Mika did not open the connection. Open Mika > Settings > Computer access (MCP) to see why, then run this again."; exit 1; fi
            |  sleep 1
            |done
            |echo "Computer access over USB is on. On the computer, run: ${forward(port)}"
            |echo "Then add this MCP server (Streamable HTTP) to your AI tool:"
            |cat "${'$'}info"
            |""".trimMargin()
    }

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
