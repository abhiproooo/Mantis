package com.mantis.animation.mcp

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

/**
 * Minimal MCP server: JSON-RPC 2.0 over HTTP, the subset a tool client needs.
 *
 * It speaks `initialize`, `ping`, `tools/list` and `tools/call`, is stateless
 * (no session id), and answers with plain JSON. The server binds every
 * interface so a desktop client on the same network can reach the phone, and
 * every request must carry the pairing token as `Authorization: Bearer …`
 * (or `?token=` on the URL) unless the token is empty.
 *
 * The tool implementations live in [MantisTools] and do all engine work on the
 * UI thread; this class only does sockets and JSON-RPC.
 */
class McpServer(
    private val port: Int,
    private val token: String,
    private val tools: MantisTools
) {
    private var socket: ServerSocket? = null
    private var thread: Thread? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    /** Last error, shown in the settings screen when start fails. */
    @Volatile
    var lastError: String? = null
        private set

    fun start(): Boolean {
        if (isRunning) return true
        return try {
            val server = ServerSocket(port)
            socket = server
            isRunning = true
            lastError = null
            thread = Thread {
                while (isRunning) {
                    try {
                        val client = server.accept()
                        handleClient(client)
                    } catch (e: SocketException) {
                        break // socket closed by stop()
                    } catch (t: Throwable) {
                        lastError = t.message ?: t.javaClass.simpleName
                    }
                }
            }.apply {
                name = "mantis-mcp"
                isDaemon = true
                start()
            }
            true
        } catch (t: Throwable) {
            isRunning = false
            lastError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    fun stop() {
        isRunning = false
        runCatching { socket?.close() }
        socket = null
        thread = null
    }

    private fun handleClient(client: Socket) {
        client.use { c ->
            c.soTimeout = 15_000
            val input = BufferedInputStream(c.getInputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val target = parts[1]
            var contentLength = 0
            var authorization = ""
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val name = line.substring(0, colon).trim().lowercase()
                val value = line.substring(colon + 1).trim()
                when (name) {
                    "content-length" -> contentLength = value.toIntOrNull() ?: 0
                    "authorization" -> authorization = value
                }
            }
            val body = readBody(input, contentLength)
            val out = c.getOutputStream()

            if (!authorized(authorization, target)) {
                respond(out, 401, JSONObject().put("error", "unauthorized").toString())
                return
            }
            if (method != "POST") {
                // No server-initiated messages, so there is no SSE stream to
                // open; the spec allows 405 for GET in that case.
                respond(out, 405, JSONObject()
                    .put("error", "POST JSON-RPC to this URL; no event stream is offered")
                    .toString())
                return
            }
            val message = try {
                JSONObject(body)
            } catch (t: Throwable) {
                respond(out, 200, errorResponse(null, -32700, "parse error").toString())
                return
            }
            val response = try {
                dispatch(message)
            } catch (t: Throwable) {
                errorResponse(message.opt("id"), -32603,
                    t.message ?: t.javaClass.simpleName)
            }
            if (response == null) {
                // A notification: no JSON-RPC reply, just an accepted status.
                respond(out, 202, "")
            } else {
                respond(out, 200, response.toString())
            }
        }
    }

    private fun authorized(header: String, target: String): Boolean {
        if (token.isEmpty()) return true
        if (header == "Bearer $token") return true
        val query = target.substringAfter('?', "")
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq) == "token" && pair.substring(eq + 1) == token)
                return true
        }
        return false
    }

    /** Handles one JSON-RPC message; null means "notification, no reply". */
    private fun dispatch(message: JSONObject): JSONObject? {
        val method = message.optString("method", "")
        val params = message.optJSONObject("params") ?: JSONObject()
        if (!message.has("id")) return null // notification (initialized, cancelled…)
        val id = message.opt("id")
        return when (method) {
            "initialize" -> result(id, JSONObject()
                // Echo the client's version so old and new clients both work.
                .put("protocolVersion",
                    params.optString("protocolVersion", "2025-06-18"))
                .put("capabilities", JSONObject().put("tools", JSONObject()))
                .put("serverInfo", JSONObject().put("name", "mantis").put("version", "1.0.0")))
            "ping" -> result(id, JSONObject())
            "tools/list" -> result(id, JSONObject().put("tools", tools.describe()))
            "tools/call" -> {
                val name = params.optString("name", "")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                try {
                    val text = tools.call(name, args)
                    result(id, JSONObject()
                        .put("content", JSONArray().put(
                            JSONObject().put("type", "text").put("text", text)))
                        .put("isError", false))
                } catch (t: Throwable) {
                    result(id, JSONObject()
                        .put("content", JSONArray().put(JSONObject()
                            .put("type", "text")
                            .put("text", t.message ?: t.javaClass.simpleName)))
                        .put("isError", true))
                }
            }
            else -> errorResponse(id, -32601, "unknown method $method")
        }
    }

    private fun result(id: Any?, value: JSONObject): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("result", value)

    private fun errorResponse(id: Any?, code: Int, message: String): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
            .put("error", JSONObject().put("code", code).put("message", message))

    private fun respond(out: OutputStream, code: Int, body: String) {
        val reason = when (code) {
            200 -> "OK"
            202 -> "Accepted"
            401 -> "Unauthorized"
            405 -> "Method Not Allowed"
            else -> "Error"
        }
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb.last() == '\r') sb.deleteCharAt(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
        }
    }

    private fun readBody(input: InputStream, length: Int): String {
        if (length <= 0) return ""
        val data = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(data, read, length - read)
            if (n < 0) break
            read += n
        }
        return String(data, 0, read, Charsets.UTF_8)
    }
}

/** Keeps one server alive across activity recreations. */
object McpHost {
    var server: McpServer? = null
    /** Set by the editor while it is visible, so MCP edits show up live. */
    var editorRefresh: (() -> Unit)? = null
}
