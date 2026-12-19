package com.lanqi.weiassist.agent

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.lanqi.weiassist.core.Http
import com.lanqi.weiassist.core.SecureStore
import com.lanqi.weiassist.core.ToolResult
import com.lanqi.weiassist.core.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLConnection
import java.security.MessageDigest
import java.security.SecureRandom

/** One service the assistant can be connected to (an entry of `connectors.json`). */
data class ConnectorDef(
    val id: String,
    val name: String,
    /** "oauth": the user signs in with their account. "apikey": the user pastes a key (the service has no sign-in). */
    val kind: String,
    val authUrl: String,
    val tokenUrl: String,
    val scopes: List<String>,
    val scopeSeparator: String,
    val pkce: Boolean,
    /** How the token request proves the app: "body" (client_id and client_secret as fields) or "basic" (a header). */
    val clientAuth: String,
    /** The token request's body: "form" or "json". */
    val tokenFormat: String,
    val needsSecret: Boolean,
    val extraAuth: Map<String, String>,
    val apiBase: String,
    /** Hosts the connector's token may be sent to (a host and its subdomains). */
    val hosts: List<String>,
    val headers: Map<String, String>,
    val apiKeyHeader: String,
    val consoleUrl: String,
    val hint: String,
    /** False where an endpoint in the file is a best guess that the app could not check against the service's docs. */
    val verified: Boolean,
) {
    val isApiKey get() = kind == "apikey"

    fun allows(host: String) = hosts.any { host == it || host.endsWith(".$it") }

    companion object {
        fun parse(json: String): List<ConnectorDef> {
            val a = JSONObject(json).getJSONArray("connectors")
            fun strings(o: JSONObject?): Map<String, String> {
                if (o == null) return emptyMap()
                return o.keys().asSequence().associateWith { o.optString(it) }
            }
            return (0 until a.length()).map { i ->
                val c = a.getJSONObject(i)
                ConnectorDef(
                    id = c.getString("id"), name = c.getString("name"), kind = c.optString("kind", "oauth"),
                    authUrl = c.optString("authUrl"), tokenUrl = c.optString("tokenUrl"),
                    scopes = c.optJSONArray("scopes")?.let { s -> (0 until s.length()).map { s.getString(it) } }.orEmpty(),
                    scopeSeparator = c.optString("scopeSeparator", " "),
                    pkce = c.optBoolean("pkce"), clientAuth = c.optString("clientAuth", "body"),
                    tokenFormat = c.optString("tokenFormat", "form"), needsSecret = c.optBoolean("needsSecret"),
                    extraAuth = strings(c.optJSONObject("extraAuth")), apiBase = c.getString("apiBase"),
                    hosts = c.optJSONArray("hosts")?.let { s -> (0 until s.length()).map { s.getString(it) } }.orEmpty(),
                    headers = strings(c.optJSONObject("headers")), apiKeyHeader = c.optString("apiKeyHeader", "Authorization"),
                    consoleUrl = c.optString("consoleUrl"), hint = c.optString("hint"), verified = c.optBoolean("verified", true),
                )
            }.also { l -> require(l.map { it.id }.toSet().size == l.size) { "two connectors share an id" } }
        }
    }
}

/**
 * Connectors: the user signs in to a service (Google Drive, YouTube, Canva, Pinterest, …) from Settings, and the
 * assistant then calls that service's API as them (the `connector_request` tool).
 *
 * Sign-in is OAuth 2.0's authorization-code flow in the user's browser (with PKCE where the service supports it).
 * The browser comes back to a short-lived listener on 127.0.0.1 ([REDIRECT]), which every service's developer console
 * must list as a redirect URL; the user can also paste the address the browser ended on ([completeFromUrl]) if the
 * app was not there to hear it. The app has no client IDs of its own: the user registers a (free) app with each service
 * and gives its client ID (and secret) once. All of it, and the tokens, are kept encrypted ([SecureStore]); the tokens
 * never reach the model, only the responses of its calls.
 */
class Connectors(
    app: Context,
    /** Show a page in the user's browser. */
    private val openUrl: (String) -> Unit,
    private val defs: List<ConnectorDef> = load(),
) {
    /** What Settings shows of one connector. Secrets and tokens stay inside. */
    data class Status(
        val def: ConnectorDef,
        val clientId: String,
        val hasSecret: Boolean,
        val hasKey: Boolean,
        val connected: Boolean,
        /** The browser is open, and the app waits for it to come back. */
        val waiting: Boolean,
        val error: String?,
    )

    private data class Saved(
        val clientId: String = "", val clientSecret: String = "",
        val accessToken: String = "", val refreshToken: String = "", val expiresAt: Long = 0, val apiKey: String = "",
    )

    private class Pending(val id: String, val verifier: String, val state: String)

    private val store = SecureStore(app, "connectors")
    private val lock = Any()
    private val flow = Mutex()
    private var pending: Pending? = null
    private val waitingFor = MutableStateFlow<String?>(null)
    private val errors = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _status = MutableStateFlow(snapshot())
    val status: StateFlow<List<Status>> = _status.asStateFlow()

    val all: List<ConnectorDef> get() = defs

    fun anyConnected(): Boolean = _status.value.any { it.connected }

    // -- what is saved ------------------------------------------------------------------------------------------

    private fun loadAll(): Map<String, Saved> = synchronized(lock) {
        val o = runCatching { JSONObject(store.read() ?: "{}") }.getOrDefault(JSONObject())
        o.keys().asSequence().associateWith { k ->
            o.getJSONObject(k).let {
                Saved(it.optString("clientId"), it.optString("clientSecret"), it.optString("accessToken"),
                    it.optString("refreshToken"), it.optLong("expiresAt"), it.optString("apiKey"))
            }
        }
    }

    private fun update(id: String, change: (Saved) -> Saved) {
        synchronized(lock) {
            val m = loadAll().toMutableMap()
            m[id] = change(m[id] ?: Saved())
            val o = JSONObject()
            m.forEach { (k, s) ->
                o.put(k, JSONObject().put("clientId", s.clientId).put("clientSecret", s.clientSecret)
                    .put("accessToken", s.accessToken).put("refreshToken", s.refreshToken)
                    .put("expiresAt", s.expiresAt).put("apiKey", s.apiKey))
            }
            store.write(o.toString())
        }
        publish()
    }

    private fun isConnected(d: ConnectorDef, s: Saved) = if (d.isApiKey) s.apiKey.isNotBlank() else s.accessToken.isNotBlank()

    private fun snapshot(): List<Status> {
        val saved = loadAll()
        val w = waitingFor.value
        val e = errors.value
        return defs.map { d ->
            val s = saved[d.id] ?: Saved()
            Status(d, s.clientId, s.clientSecret.isNotBlank(), s.apiKey.isNotBlank(), isConnected(d, s), w == d.id, e[d.id])
        }
    }

    private fun publish() { _status.value = snapshot() }

    private fun fail(id: String, message: String?) {
        errors.value = if (message == null) errors.value - id else errors.value + (id to message)
        publish()
    }

    // -- settings -----------------------------------------------------------------------------------------------

    /** The app the user registered with the service. A blank secret keeps the one saved. */
    fun saveCredentials(id: String, clientId: String, clientSecret: String) {
        update(id) { it.copy(clientId = clientId.trim(), clientSecret = clientSecret.trim().ifEmpty { it.clientSecret }) }
        fail(id, null)
    }

    fun saveApiKey(id: String, key: String) {
        update(id) { it.copy(apiKey = key.trim()) }
        fail(id, null)
    }

    /** Sign out: the tokens go; the registered app stays, so signing in again is one tap. */
    fun disconnect(id: String) {
        update(id) { it.copy(accessToken = "", refreshToken = "", expiresAt = 0, apiKey = "") }
        fail(id, null)
    }

    // -- sign-in ------------------------------------------------------------------------------------------------

    /**
     * Open the service's sign-in page and wait for the browser to come back with a code; then trade it for tokens.
     * The problem is shown in Settings ([Status.error]), not thrown.
     */
    suspend fun connect(id: String) {
        val d = defs.firstOrNull { it.id == id } ?: return
        if (d.isApiKey) return
        val s = loadAll()[id] ?: Saved()
        if (s.clientId.isBlank() || (d.needsSecret && s.clientSecret.isBlank())) {
            fail(id, "Save the client ID${if (d.needsSecret) " and secret" else ""} first."); return
        }
        if (!flow.tryLock()) { fail(id, "Another sign-in is still open."); return }
        try {
            fail(id, null)
            waitingFor.value = id; publish()
            val verifier = random(48)
            val state = random(16)
            pending = Pending(id, verifier, state)
            val url = Uri.parse(d.authUrl).buildUpon().apply {
                appendQueryParameter("response_type", "code")
                appendQueryParameter("client_id", s.clientId)
                appendQueryParameter("redirect_uri", REDIRECT)
                appendQueryParameter("state", state)
                if (d.scopes.isNotEmpty()) appendQueryParameter("scope", d.scopes.joinToString(d.scopeSeparator))
                if (d.pkce) {
                    appendQueryParameter("code_challenge", challenge(verifier))
                    appendQueryParameter("code_challenge_method", "S256")
                }
                d.extraAuth.forEach { (k, v) -> appendQueryParameter(k, v) }
            }.build().toString()
            val got = withContext(Dispatchers.IO) {
                awaitRedirect(deadline = System.currentTimeMillis() + SIGN_IN_MS, active = { isActive }) { openUrl(url) }
            }
            if (got == null) { fail(id, "No answer from the browser. Paste the address it ended on below, or try again."); return }
            finish(d, got, verifier, state)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(id, e.message ?: e.javaClass.simpleName)
        } finally {
            waitingFor.value = null; publish(); flow.unlock()
        }
    }

    /** The browser could not reach the app: the user pastes the address it ended on (…/callback?code=…&state=…). */
    suspend fun completeFromUrl(id: String, text: String) {
        val d = defs.firstOrNull { it.id == id } ?: return
        val p = pending?.takeIf { it.id == id }
        if (p == null) { fail(id, "Start the sign-in first, then paste the address."); return }
        try {
            val uri = Uri.parse(text.trim())
            val params = uri.queryParameterNames.associateWith { uri.getQueryParameter(it).orEmpty() }
            finish(d, params, p.verifier, p.state)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(id, e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun finish(d: ConnectorDef, params: Map<String, String>, verifier: String, state: String) {
        params["error"]?.let { throw IOException("${d.name}: ${params["error_description"] ?: it}") }
        if (params["state"] != state) throw IOException("The answer did not match this sign-in (state). Try again.")
        val code = params["code"].orEmpty().ifEmpty { throw IOException("The answer had no code.") }
        val form = linkedMapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to REDIRECT)
        if (d.pkce) form["code_verifier"] = verifier
        takeTokens(d, tokenRequest(d, form))
        pending = null
        fail(d.id, null)
    }

    /** The tokens in a token response (some services wrap them in "data"). */
    private fun takeTokens(d: ConnectorDef, r: JSONObject) {
        val j = if (r.has("access_token")) r else r.optJSONObject("data") ?: r
        val access = j.optString("access_token")
        if (access.isBlank()) throw IOException("${d.name} sent no access token: ${r.toString().take(200)}")
        val life = j.optLong("expires_in", 0)
        update(d.id) {
            it.copy(
                accessToken = access,
                refreshToken = j.optString("refresh_token").ifEmpty { it.refreshToken },
                expiresAt = if (life > 0) System.currentTimeMillis() + life * 1000 else 0,
            )
        }
    }

    private suspend fun tokenRequest(d: ConnectorDef, fields: Map<String, String>): JSONObject {
        val s = loadAll()[d.id] ?: Saved()
        val form = LinkedHashMap(fields)
        val req = Request.Builder().url(d.tokenUrl).header("Accept", "application/json")
        if (d.clientAuth == "basic") req.header("Authorization", Credentials.basic(s.clientId, s.clientSecret))
        else {
            form["client_id"] = s.clientId
            if (s.clientSecret.isNotBlank()) form["client_secret"] = s.clientSecret
        }
        val body: RequestBody = if (d.tokenFormat == "json") JSONObject(form as Map<*, *>).toString().toRequestBody(JSON)
        else FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
        return Http.with(30_000, 30_000).newCall(req.post(body).build()).await { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException("${d.name} refused the sign-in (HTTP ${r.code}): ${text.take(300)}")
            JSONObject(text)
        }
    }

    /** Trade the refresh token for a new access token. False when there is none, or the service refused it. */
    private suspend fun refresh(d: ConnectorDef): Boolean {
        val s = loadAll()[d.id] ?: return false
        if (s.refreshToken.isBlank()) return false
        return try {
            takeTokens(d, tokenRequest(d, mapOf("grant_type" to "refresh_token", "refresh_token" to s.refreshToken)))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    // -- the tools ----------------------------------------------------------------------------------------------

    /** The header that proves who is asking (refreshing the token first if it is about to run out); null if not connected. */
    private suspend fun credential(d: ConnectorDef): Pair<String, String>? {
        var s = loadAll()[d.id] ?: return null
        if (d.isApiKey) return s.apiKey.takeIf { it.isNotBlank() }?.let { d.apiKeyHeader to it }
        if (s.accessToken.isBlank()) return null
        if (s.expiresAt > 0 && System.currentTimeMillis() > s.expiresAt - 60_000 && refresh(d)) s = loadAll()[d.id] ?: return null
        return "Authorization" to "Bearer ${s.accessToken}"
    }

    suspend fun call(name: String, args: JSONObject, workspace: File): ToolResult = when (name) {
        "connectors_list" -> ToolResult(list())
        "connector_request" -> try {
            request(args, workspace)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult("The request failed: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
        else -> ToolResult("No connector tool $name.", isError = true)
    }

    private fun list(): String {
        val s = _status.value
        val on = s.filter { it.connected }
        if (on.isEmpty()) return "No service is connected. Tell the user they can connect Google Drive, YouTube, Canva, Pinterest and more in Settings → Connectors."
        return buildString {
            append("Connected (use the id as `connector`):\n")
            on.forEach { append("- ${it.def.id}: ${it.def.name}. Relative URLs start at ${it.def.apiBase}. ${it.def.hint}\n") }
            val off = s.filter { !it.connected }
            if (off.isNotEmpty()) append("Not connected (the user can connect them in Settings → Connectors): ${off.joinToString { it.def.name }}.")
        }.trim()
    }

    private fun err(text: String) = ToolResult(text, isError = true)

    private class Out(val code: Int, val result: ToolResult)

    private suspend fun request(a: JSONObject, ws: File): ToolResult {
        val id = a.optString("connector")
        val d = defs.firstOrNull { it.id == id } ?: return err("Unknown connector \"$id\". Call connectors_list for the ids.")
        credential(d) ?: return err("${d.name} is not connected. Ask the user to connect it in Settings → Connectors.")
        val method = a.optString("method", "GET").uppercase().ifBlank { "GET" }
        if (method !in METHODS) return err("method must be one of ${METHODS.joinToString()}.")

        val raw = a.optString("url").trim()
        if (raw.isEmpty()) return err("Give a url: a path under ${d.apiBase}, or a full https URL.")
        val full = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else d.apiBase.trimEnd('/') + "/" + raw.trimStart('/')
        var url = full.toHttpUrlOrNull() ?: return err("That is not a valid URL: $raw")
        if (url.scheme != "https" || !d.allows(url.host)) return err("${d.name} requests may only go to https on ${d.hosts.joinToString()} (and subdomains).")
        a.optJSONObject("query")?.let { q ->
            url = url.newBuilder().apply { q.keys().forEach { k -> addQueryParameter(k, q.opt(k).toString()) } }.build()
        }

        val upload = a.optString("upload_from").takeIf { it.isNotBlank() }?.let { p ->
            inside(ws, p)?.takeIf { it.isFile } ?: return err("upload_from: no file $p in this session's folder.")
        }
        if (upload != null && upload.length() > MAX_BYTES) return err("upload_from: the file is larger than ${MAX_BYTES / 1_000_000} MB.")
        val saveTo = a.optString("save_to").takeIf { it.isNotBlank() }?.let { p ->
            inside(ws, p) ?: return err("save_to must stay inside this session's folder.")
        }
        val type = a.optString("content_type").takeIf { it.isNotBlank() }
        val bodyText = a.optString("body").takeIf { it.isNotEmpty() }
        val jsonBody = a.optJSONObject("json")
        val extra = a.optJSONObject("headers")
        val maxChars = a.optInt("max_chars", 20_000).coerceIn(1_000, 100_000)

        fun build(auth: Pair<String, String>): Request {
            val body: RequestBody? = when {
                upload != null -> upload.asRequestBody((type ?: URLConnection.guessContentTypeFromName(upload.name) ?: "application/octet-stream").toMediaTypeOrNull())
                jsonBody != null -> jsonBody.toString().toRequestBody(JSON)
                bodyText != null -> bodyText.toRequestBody((type ?: if (bodyText.trimStart().let { it.startsWith("{") || it.startsWith("[") }) "application/json" else "text/plain").toMediaTypeOrNull())
                method in NEEDS_BODY -> ByteArray(0).toRequestBody()
                else -> null
            }
            return Request.Builder().url(url).apply {
                d.headers.forEach { (k, v) -> header(k, v) }
                if (extra != null) extra.keys().forEach { k -> if (k.lowercase() !in BLOCKED_HEADERS && !k.equals(d.apiKeyHeader, true)) header(k, extra.optString(k)) }
                header(auth.first, auth.second)
            }.method(method, if (method == "GET" || method == "HEAD") null else body).build()
        }

        suspend fun send(): Out {
            val auth = credential(d) ?: return Out(401, err("${d.name} is not connected."))
            return Http.with(30_000, 120_000).newCall(build(auth)).await { r -> read(r, saveTo, maxChars) }
        }

        var out = send()
        if (out.code == 401 && !d.isApiKey && refresh(d)) out = send()
        if (out.code == 401 && !d.isApiKey) out = Out(401, ToolResult("${out.result.text}\n(The sign-in may have expired: the user can connect ${d.name} again in Settings → Connectors.)", isError = true))
        return out.result
    }

    /** A path in the session's folder; null if it leads out of it. */
    private fun inside(root: File, path: String): File? {
        val base = root.canonicalFile
        val f = File(path).let { if (it.isAbsolute) it else File(base, path) }.canonicalFile
        return f.takeIf { it.path.startsWith(base.path + File.separator) }
    }

    private fun read(r: Response, saveTo: File?, maxChars: Int): Out {
        var head = "HTTP ${r.code} ${r.message}".trim()
        r.header("Location")?.let { head += "\nLocation: $it" }
        r.header("Retry-After")?.let { head += "\nRetry-After: $it" }
        val ct = r.header("Content-Type").orEmpty()
        val body = r.body ?: return Out(r.code, ToolResult(head, isError = !r.isSuccessful))
        if (saveTo != null && r.isSuccessful) {
            saveTo.parentFile?.mkdirs()
            var n = 0L
            body.byteStream().use { input ->
                saveTo.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val k = input.read(buf)
                        if (k < 0) break
                        n += k
                        if (n > MAX_BYTES) { out.close(); saveTo.delete(); throw IOException("The download is larger than ${MAX_BYTES / 1_000_000} MB; it was dropped.") }
                        out.write(buf, 0, k)
                    }
                }
            }
            return Out(r.code, ToolResult("$head\nSaved $n bytes ($ct) to ${saveTo.name} in this session's folder."))
        }
        val textual = ct.isEmpty() || "json" in ct || ct.startsWith("text/") || "xml" in ct || "javascript" in ct || "urlencoded" in ct
        if (!textual) return Out(r.code, ToolResult("$head\nBinary content ($ct, ${body.contentLength()} bytes), not shown. Repeat the request with save_to to keep it.", isError = !r.isSuccessful))
        val bytes = java.io.ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (bytes.size() < TEXT_BYTES) {
                val k = input.read(buf)
                if (k < 0) break
                bytes.write(buf, 0, k)
            }
        }
        val text = bytes.toString(Charsets.UTF_8.name())
        val shown = if (text.length > maxChars) text.take(maxChars) + "\n… (cut: ${text.length - maxChars} more characters; narrow the request with fields, query or page size)" else text
        return Out(r.code, ToolResult(if (shown.isEmpty()) head else "$head\n$shown", isError = !r.isSuccessful))
    }

    // -- the browser's way back ---------------------------------------------------------------------------------

    /**
     * Listen on 127.0.0.1 for the redirect and answer it with a small page. Returns the query's parameters, or null
     * after [deadline] or when the coroutine is cancelled. [started] runs once the port is open (so the browser
     * cannot come back before anyone listens).
     */
    private fun awaitRedirect(deadline: Long, active: () -> Boolean, started: () -> Unit): Map<String, String>? {
        val ss = ServerSocket()
        try {
            ss.reuseAddress = true
            try {
                ss.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT))
            } catch (e: IOException) {
                throw IOException("Port $PORT is busy: close the other sign-in and try again.")
            }
            ss.soTimeout = 1000
            started()
            while (active() && System.currentTimeMillis() < deadline) {
                val sock = try { ss.accept() } catch (e: SocketTimeoutException) { continue }
                sock.use { s ->
                    s.soTimeout = 5000
                    val line = runCatching { s.getInputStream().bufferedReader().readLine() }.getOrNull() ?: return@use
                    val target = line.split(" ").getOrNull(1) ?: return@use
                    val uri = Uri.parse("http://127.0.0.1$target")
                    if (uri.path != "/callback" || uri.queryParameterNames.isEmpty()) { reply(s, "404 Not Found", "Not found."); return@use }
                    reply(s, "200 OK", PAGE)
                    return uri.queryParameterNames.associateWith { uri.getQueryParameter(it).orEmpty() }
                }
            }
            return null
        } finally {
            runCatching { ss.close() }
        }
    }

    private fun reply(s: java.net.Socket, status: String, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        runCatching {
            s.getOutputStream().apply {
                write("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                write(bytes)
                flush()
            }
        }
    }

    private fun random(bytes: Int): String =
        Base64.encodeToString(ByteArray(bytes).also { SecureRandom().nextBytes(it) }, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun challenge(verifier: String): String =
        Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    companion object {
        const val PORT = 53682
        /** The redirect URL to list in each service's developer console. */
        const val REDIRECT = "http://127.0.0.1:$PORT/callback"
        private const val SIGN_IN_MS = 180_000L
        private const val MAX_BYTES = 100_000_000L
        private const val TEXT_BYTES = 1_000_000
        private val JSON = "application/json".toMediaTypeOrNull()
        private val METHODS = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
        private val NEEDS_BODY = setOf("POST", "PUT", "PATCH")
        private val BLOCKED_HEADERS = setOf("authorization", "proxy-authorization", "host", "cookie", "content-length")
        private const val PAGE = "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">" +
            "<title>SuiAssist</title><body style=\"font-family:sans-serif;text-align:center;padding:3em 1em\">" +
            "<h2>Connected</h2><p>You can close this page and go back to SuiAssist.</p>" +
            "<p><a href=\"weiassist://signed-in\">Back to SuiAssist</a></p></body>"

        fun load(): List<ConnectorDef> = ConnectorDef.parse(
            checkNotNull(Connectors::class.java.getResourceAsStream("connectors.json")) { "connectors.json is missing" }
                .use { String(it.readBytes(), Charsets.UTF_8) },
        )

        /**
         * Whether a `connector_request` changes something on the user's account, so the user is asked first: every
         * method but GET and HEAD, unless the model says the call only looks something up (a search or a list sent as a POST).
         */
        fun needsConfirmation(args: JSONObject): Boolean {
            val m = args.optString("method", "GET").uppercase().ifBlank { "GET" }
            return m != "GET" && m != "HEAD" && !args.optBoolean("read_only")
        }
    }
}
