package io.github.justinmarxgit.wiretrack

import io.github.justinmarxgit.wiretrack.data.Look
import io.github.justinmarxgit.wiretrack.data.merge
import io.github.justinmarxgit.wiretrack.ui.FilterField
import io.github.justinmarxgit.wiretrack.ui.ago
import io.github.justinmarxgit.wiretrack.ui.itemQuery
import io.github.justinmarxgit.wiretrack.ui.ticketQuery
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the phone and the desktop share: ticket views, filters and the look, all kept in one piece on the server. */
class SharedChoicesTest {
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun aViewSavedOnTheDesktopSurvivesAChangeOnThePhone() {
        val server = obj("""{"ticket_views":[{"name":"New","filters":{}}],"look":{"theme":"dark"},"ticket_columns":["due"]}""")
        val phone = obj("""{"ticket_views":[],"look":{"theme":"light"}}""")
        val merged = merge(server, phone, setOf("look"))
        assertEquals(obj("""{"ticket_views":[{"name":"New","filters":{}}],"look":{"theme":"light"},"ticket_columns":["due"]}"""), merged)
    }

    @Test fun resettingTheLookRemovesItOnTheServerToo() {
        assertFalse("look" in merge(obj("""{"look":{"theme":"dark"},"plan":{}}"""), obj("{}"), setOf("look")))
    }

    @Test fun listsMeanTheSameAsOnTheDesktop() {
        // As in apiQuery in the server's web/tickets.js
        assertEquals(true, ticketQuery(emptyMap()).open)
        assertEquals(true, ticketQuery(mapOf("assignee" to "me")).open)
        assertNull(ticketQuery(mapOf("due" to "overdue")).open)
        assertEquals(false, ticketQuery(mapOf("status" to "closed")).open)
        ticketQuery(mapOf("status" to "any")).let { assertNull(it.open); assertNull(it.status) }
        ticketQuery(mapOf("status" to "waiting")).let { assertNull(it.open); assertEquals("waiting", it.status) }
        ticketQuery(mapOf("assignee" to "sent")).let { assertTrue(it.sentToMe); assertEquals("", it.assignee) }
        ticketQuery(mapOf("assignee" to "following")).let { assertTrue(it.following); assertEquals("", it.assignee) }
    }

    @Test fun inventoryFiltersSavedBeforeStillWork() {
        val q = itemQuery(mapOf("quick" to "Low", "category_id" to "a,b", "q" to "cable"))
        assertEquals("true", q["low"]); assertEquals("a,b", q["category_id"]); assertEquals("cable", q["q"]); assertNull(q["status"])
        assertEquals("allocated", itemQuery(mapOf("quick" to "Allocated"))["status"])
        assertNull(itemQuery(mapOf("quick" to "Gone"))["status"])
    }

    @Test fun aFilterSaysWhatIsChosen() {
        val f = FilterField("priority", "Priority", listOf("high" to "High", "urgent" to "Urgent"), multi = true)
        assertEquals("High, Urgent", f.text("high,urgent"))
        assertNull(f.text(null)); assertNull(f.text(""))
    }

    @Test fun timesReadLikeOnTheDesktop() {
        val now = java.time.ZonedDateTime.parse("2026-12-29T12:00:00+02:00")
        assertEquals("Just now", ago("2026-12-29T10:00:00Z", now))
        assertEquals("5 min ago", ago("2026-12-29T09:55:00Z", now))
        assertEquals("08:30", ago("2026-12-29T06:30:00Z", now))
        assertEquals("Yesterday 23:30", ago("2026-12-28T21:30:00Z", now))
        assertEquals("3 Jan 2025", ago("2025-01-03T09:00:00Z", now))
    }

    @Test fun theTabsAreTheDesktopsFive() {
        assertEquals(listOf("tickets", "plan", "sites", "inventory", "time"), Look.DEFAULT_TABS)
    }
}
