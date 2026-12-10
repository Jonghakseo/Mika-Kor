// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.miniapp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Three sample mini apps for tests (design doc §17). Their only source is the examples of the built-in skill miniapp-authoring
 * (the three JSON files under `skills/miniapp-authoring/examples/`, each the miniapp_save arguments for one creation): the expense tracker copies the manifest in §6.2 as is,
 * the other two follow the same style; here only the manifest and the UI entry file are taken out.
 */
object MiniAppSamples {
    private val pretty = Json { prettyPrint = true }

    private fun example(name: String): JsonObject {
        val path = "skills/miniapp-authoring/examples/$name.json"
        val text = MiniAppSamples::class.java.classLoader.getResourceAsStream(path)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("missing resource $path")
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun manifest(e: JsonObject): String = pretty.encodeToString(JsonObject.serializer(), e.getValue("manifest").jsonObject)

    private fun ui(e: JsonObject): String = e.getValue("files").jsonArray.map { it.jsonObject }
        .single { it.getValue("path").jsonPrimitive.content == "ui/index.html" }.getValue("content").jsonPrimitive.content

    private val ledger = example("ledger")
    private val priceWatch = example("price-watch")
    private val parcel = example("parcel-codes")

    /** Expense tracker: records expenses, totals them by category, and records bank debit notifications automatically. */
    val LEDGER_JSON: String = manifest(ledger)
    val LEDGER_HTML: String = ui(ledger)

    /** Price watch (design doc §17, no. 2): records the items to watch, dispatches Mika on a schedule to check the current price and write it to the database; the UI plots the price trend. */
    val PRICE_WATCH_JSON: String = manifest(priceWatch)
    val PRICE_WATCH_HTML: String = ui(priceWatch)

    /** Pickup code board (design doc §17, no. 3): takes pickup codes out of parcel notifications, crossed off once collected. */
    val PARCEL_JSON: String = manifest(parcel)
    val PARCEL_HTML: String = ui(parcel)
}
