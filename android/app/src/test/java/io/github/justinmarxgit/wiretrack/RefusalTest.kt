package io.github.justinmarxgit.wiretrack

import io.github.justinmarxgit.wiretrack.data.Checklist
import io.github.justinmarxgit.wiretrack.data.Offline
import io.github.justinmarxgit.wiretrack.data.Refusal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which answers mean "try again later" for work waiting on the phone, and which mean "never". */
class RefusalTest {
    @Test fun aSessionOrServerProblemKeepsTheWork() {
        listOf(401 to "device_revoked", 401 to "token_expired", 403 to "restricted", 408 to "http_408", 429 to "rate_limited",
            500 to "http_500", 502 to "http_502", 503 to "storage_unavailable").forEach { (status, code) ->
            assertTrue("$status $code", Refusal.passes(status, code))
        }
    }

    @Test fun aRealRefusalDoesnt() {
        listOf(400 to "unsupported_type", 403 to "forbidden", 404 to "not_found", 409 to "status_needs", 413 to "too_large",
            422 to "invalid").forEach { (status, code) -> assertFalse("$status $code", Refusal.passes(status, code)) }
    }

    @Test fun whatWasTypedCanStillBeRead() {
        val change = Offline.Pending("1", "PATCH", "/api/tickets/x", JsonObject(mapOf("status" to JsonPrimitive("done"),
            "note" to JsonPrimitive("Replaced the breaker"))), "Change to a ticket")
        assertEquals("Replaced the breaker", change.text)
    }

    @Test fun changesFromTheLastVersionStillLoad() {
        val json = Json { ignoreUnknownKeys = true }
        val old = """{"id":"1","method":"POST","path":"/api/time","label":"Time entry","createdAt":5}"""
        assertEquals(null, json.decodeFromString<Offline.Pending>(old).account)
        assertEquals(null, json.decodeFromString<Offline.Problem>("""{"label":"a","message":"b","at":5}""").change)
    }

    @Test fun repeatsInsideRepeatsStayASensibleSize() {
        var block = """{"id":"s","type":"step","input":"check","label":"x"}"""
        repeat(8) { block = """{"id":"r$it","type":"repeat","times":{"value":50},"blocks":[$block]}""" }
        val r = Checklist.evaluate(Json.parseToJsonElement("[$block]") as JsonArray, JsonObject(emptyMap()), emptyMap())
        assertEquals(Checklist.MAX_ROWS, r.rows.size)
        assertFalse(r.complete)
    }
}
