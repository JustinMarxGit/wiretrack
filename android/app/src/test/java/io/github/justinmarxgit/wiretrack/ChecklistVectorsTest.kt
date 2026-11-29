package io.github.justinmarxgit.wiretrack

import io.github.justinmarxgit.wiretrack.data.Checklist
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The same test cases the server's engine runs (shared/checklist-vectors). */
class ChecklistVectorsTest {
    private fun vectors(): List<Pair<String, JsonObject>> {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "shared/checklist-vectors") }.first { it.isDirectory }
        return dir.listFiles { f -> f.extension == "json" }!!.sorted().flatMap { f ->
            Json.parseToJsonElement(f.readText()).jsonArray.map { "${f.nameWithoutExtension}: ${it.jsonObject["name"]!!.jsonPrimitive.content}" to it.jsonObject }
        }
    }

    @Test
    fun everySharedCaseAgreesWithTheServer() {
        val cases = vectors()
        assertTrue("found the shared cases", cases.size >= 20)
        val failures = mutableListOf<String>()
        for ((name, case) in cases) {
            val blocks = case["template"]!!.jsonObject["blocks"] as JsonArray
            if ("errors" in case) {
                val got = Checklist.validate(blocks).map { it.code }.toSortedSet().toList()
                val want = case["errors"]!!.jsonArray.map { it.jsonPrimitive.content }.sorted()
                if (got != want) failures += "$name: errors $got, expected $want"
                continue
            }
            val problems = Checklist.validate(blocks)
            if (problems.isNotEmpty()) failures += "$name: unexpected problems ${problems.map { it.code }}"
            val answers = case["answers"]!!.jsonObject.toMap()
            val r = Checklist.evaluate(blocks, case["item"]!!.jsonObject, answers)
            val want = case["visible"]!!.jsonArray.map { it.jsonPrimitive.content }
            if (r.visible != want) failures += "$name: visible ${r.visible}, expected $want"
            if (r.complete != case["complete"]!!.jsonPrimitive.boolean) failures += "$name: complete ${r.complete}"
        }
        assertEquals(failures.joinToString("\n"), 0, failures.size)
    }
}
