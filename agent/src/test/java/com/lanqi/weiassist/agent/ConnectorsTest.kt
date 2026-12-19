package com.lanqi.weiassist.agent

import com.lanqi.weiassist.core.ToolResult
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorsTest {
    @Test fun `the bundled connectors are well formed`() {
        val all = Connectors.load()
        assertTrue(all.map { it.id }.containsAll(listOf("google_drive", "youtube", "canva", "pinterest", "wps", "picsart")))
        all.forEach { d ->
            assertTrue(d.id, d.apiBase.startsWith("https://"))
            // Relative URLs start at the API base, so its host must be one the connector may talk to.
            assertTrue(d.id, d.allows(java.net.URI(d.apiBase).host))
            if (d.isApiKey) assertTrue(d.id, d.apiKeyHeader.isNotBlank() && d.apiKeyHeader != "Authorization")
            else {
                assertTrue(d.id, d.authUrl.startsWith("https://") && d.tokenUrl.startsWith("https://"))
                assertTrue(d.id, d.clientAuth in setOf("body", "basic"))
                assertTrue(d.id, d.tokenFormat in setOf("form", "json"))
            }
        }
    }

    @Test fun `a connector's token only goes to its own hosts`() {
        val drive = Connectors.load().first { it.id == "google_drive" }
        assertTrue(drive.allows("www.googleapis.com"))
        assertTrue(drive.allows("docs.googleapis.com"))
        assertFalse(drive.allows("evilgoogleapis.com"))
        assertFalse(drive.allows("googleapis.com.evil.example"))
    }

    @Test fun `only a call that changes something is shown to the user first`() {
        fun needs(vararg p: Pair<String, Any>) = Connectors.needsConfirmation(JSONObject().apply { p.forEach { (k, v) -> put(k, v) } })
        assertFalse(needs())
        assertFalse(needs("method" to "get"))
        assertFalse(needs("method" to "HEAD"))
        assertTrue(needs("method" to "DELETE"))
        assertTrue(needs("method" to "POST"))
        assertFalse(needs("method" to "POST", "read_only" to true))
        assertTrue(needs("method" to "DELETE", "read_only" to false))
    }

    private fun router(answer: String, sent: MutableList<String>, asked: MutableList<JSONObject>): ToolRouter {
        val s = SessionSummary("s", "t", false, SessionStatus.Running, 0, 0, termux = false)
        return ToolRouter(
            summary = { s },
            gate = { true },
            phone = { _, _, _ -> "" },
            bash = { _, _, _, _ -> "" },
            bashKill = { _, _ -> },
            bashPeek = { _, _, _ -> null },
            bashDetached = { _, _, _, _ -> },
            sendFile = { _, _, _ -> true to "" },
            supervisor = { _, _, _ -> "" },
            ask = { _, _, q -> asked += q; ToolResult(answer) },
            connectors = { _, name, a -> sent += "$name ${a.optString("method", "GET")}"; ToolResult("done") },
        )
    }

    @Test fun `connector tools exist only once a service is connected`() {
        val s = SessionSummary("s", "t", false, SessionStatus.Running, 0, 0, termux = false)
        try {
            ToolCatalog.connectors = { false }
            assertFalse(ToolCatalog.forSession(s).any { it.name == "connector_request" })
            ToolCatalog.connectors = { true }
            val names = ToolCatalog.forSession(s).map { it.name }
            assertTrue(names.containsAll(listOf("connectors_list", "connector_request")))
            val sup = SessionSummary("sup", "t", false, SessionStatus.Running, 0, 0, supervisor = true)
            assertFalse("the supervisor manages sessions only", ToolCatalog.forSession(sup).any { it.name.startsWith("connector") })
        } finally { ToolCatalog.connectors = { false } }
    }

    @Test fun `a change waits for the user's yes, a read does not`() = runBlocking {
        ToolCatalog.connectors = { true }
        try {
            val sent = mutableListOf<String>(); val asked = mutableListOf<JSONObject>()
            val no = router("Q: x\nA: Don't allow", sent, asked)
            val del = JSONObject().put("connector", "google_drive").put("method", "DELETE").put("url", "/files/1")
            assertTrue(no.call("s", "c1", "connector_request", del).isError)
            assertTrue("nothing was sent", sent.isEmpty())
            assertEquals(1, asked.size)

            val yes = router("Q: x\nA: Allow", sent, asked)
            assertEquals("done", yes.call("s", "c2", "connector_request", del).text)
            assertEquals(listOf("connector_request DELETE"), sent)

            val read = JSONObject().put("connector", "google_drive").put("url", "/files")
            assertEquals("done", no.call("s", "c3", "connector_request", read).text)
            assertEquals("a GET is not asked about", 2, asked.size)
            assertEquals("done", no.call("s", "c4", "connectors_list", JSONObject()).text)
        } finally { ToolCatalog.connectors = { false } }
    }
}
