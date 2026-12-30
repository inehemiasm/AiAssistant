package com.neo.chevere.data.agent.tools

import android.content.Context
import com.neo.chevere.R
import dagger.hilt.android.qualifiers.ApplicationContext

import com.neo.chevere.data.agent.AgentTool
import com.neo.chevere.data.agent.ToolResult
import com.neo.chevere.domain.McpAuthType
import com.neo.chevere.domain.McpServerConfig
import com.neo.chevere.domain.McpServerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** Minimal remote MCP client: negotiates a session, discovers tools, and confirms remote calls. */
class McpTool internal constructor(
    private val context: Context,
    private val serverRepository: McpServerRepository?,
    private val client: OkHttpClient
) : AgentTool {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        serverRepository: McpServerRepository
    ) : this(context, serverRepository, defaultClient())

    constructor(context: Context) : this(context, null, defaultClient())

    override val name = "mcp"
    override val description =
        "Connect to a saved or HTTPS MCP server. Use servers to list saved ones, list to discover tools, or call to run a tool."
    override val inputSchema =
        "action: servers, list, or call; server: saved server name (optional if endpoint is given); endpoint: HTTPS MCP URL (optional if server is given); tool: name for call; arguments: JSON object for call"

    override suspend fun execute(args: Map<String, String>): ToolResult {
        val rawAction = args["action"]?.trim()?.lowercase()
        val action = if (rawAction.isNullOrEmpty()) {
            if (args["endpoint"].isNullOrBlank() && args["server"].isNullOrBlank()) "servers" else "list"
        } else {
            rawAction
        }

        if (action == "servers") {
            val servers = serverRepository?.getEnabledServers().orEmpty()
            if (servers.isEmpty()) {
                return ToolResult.Success(
                    "No saved MCP servers are configured or enabled. You can add saved MCP servers in Settings -> MCP Servers or supply an HTTPS endpoint."
                )
            }
            val listing = servers.joinToString("\n") { server ->
                val host = runCatching { server.endpointUrl.toHttpUrl().host }.getOrElse {
                    server.endpointUrl.substringAfter("://").substringBefore("/")
                }
                val authInfo = when {
                    server.authType == McpAuthType.NONE -> "auth=NONE"
                    server.hasCredential -> "auth=${server.authType.name}, credentials stored"
                    else -> "auth=${server.authType.name}, missing credentials"
                }
                "- ${server.name}: $host ($authInfo)"
            }
            return ToolResult.Success("Saved MCP servers:\n$listing")
        }

        if (action !in setOf("list", "call")) return ToolResult.Error("Use servers, list, or call.")

        val serverArg = args["server"]?.trim()?.takeIf { it.isNotEmpty() }
        val endpointArg = args["endpoint"]?.trim()?.takeIf { it.isNotEmpty() }
        val savedServer: McpServerConfig?
        val endpoint: String
        val url: HttpUrl

        if (serverArg != null) {
            val matched = serverRepository?.findByNameOrEndpoint(serverArg)
                ?: return ToolResult.Error("Saved MCP server '$serverArg' not found or disabled.")
            val parsed = try {
                matched.endpointUrl.toHttpUrl()
            } catch (_: Exception) {
                return ToolResult.Error(context.getString(R.string.ui_invalid_mcp_url))
            }
            if (!parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
                return ToolResult.Error(context.getString(R.string.ui_use_https_without_credentials_in_the_url))
            }
            savedServer = matched
            endpoint = matched.endpointUrl
            url = parsed
        } else if (endpointArg != null) {
            val parsed = try {
                endpointArg.toHttpUrl()
            } catch (_: Exception) {
                return ToolResult.Error(context.getString(R.string.ui_invalid_mcp_url))
            }
            if (!parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
                return ToolResult.Error(context.getString(R.string.ui_use_https_without_credentials_in_the_url))
            }
            savedServer = serverRepository?.findByNameOrEndpoint(endpointArg)
            endpoint = endpointArg
            url = parsed
        } else {
            return ToolResult.Error(context.getString(R.string.ui_provide_an_https_mcp_endpoint))
        }

        val baseConfirmation = if (action == "call") {
            context.getString(
                R.string.ui_send_these_arguments_to_1_s_and_call_2_s_3_s_the_server_receives,
                url.host,
                args["tool"],
                args["arguments"] ?: "{}"
            )
        } else {
            context.getString(R.string.ui_connect_to_mcp_server_1_s_and_discover_its_tools, url)
        }
        val confirmationMessage = if (savedServer != null && savedServer.hasCredential) {
            "$baseConfirmation (using stored ${savedServer.authType.name} credentials for ${savedServer.name})"
        } else {
            baseConfirmation
        }

        return ToolResult.NeedsConfirmation(confirmationMessage) {
            val authHeader = savedServer?.let { serverRepository?.getDecryptedAuthHeader(it.id) }
            exchange(endpoint, action, args, authHeader)
        }
    }

    private suspend fun exchange(
        endpoint: String,
        action: String,
        args: Map<String, String>,
        authHeader: Pair<String, String>? = null
    ): ToolResult = withContext(Dispatchers.IO) {
        try {
            var session: String? = null
            var version: String? = null
            var nextId = 0
            fun rpc(method: String, params: JSONObject = JSONObject(), notification: Boolean = false): JSONObject {
                val id = ++nextId
                val payload = JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)
                if (!notification) payload.put("id", id)
                val request = Request.Builder().url(endpoint)
                    .header("Accept", "application/json, text/event-stream")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                authHeader?.let { (headerName, headerValue) -> request.header(headerName, headerValue) }
                session?.let { request.header("Mcp-Session-Id", it) }
                version?.let { request.header("MCP-Protocol-Version", it) }
                client.newCall(request.build()).execute().use { response ->
                    check(response.isSuccessful) { "MCP HTTP ${response.code}. Check the endpoint and server access requirements." }
                    response.header("Mcp-Session-Id")?.let { session = it }
                    if (notification) return JSONObject()
                    val body = response.body ?: error("Empty MCP response.")
                    val message = if (response.header("Content-Type").orEmpty().startsWith("text/event-stream")) {
                        val source = body.source()
                        var data = StringBuilder()
                        var size = 0
                        var found: JSONObject? = null
                        while (!source.exhausted()) {
                            val line = source.readUtf8LineStrict(1024 * 1024)
                            size += line.length
                            check(size <= 1024 * 1024) { "MCP response is too large." }
                            if (line.isEmpty()) {
                                if (data.isNotEmpty()) {
                                    val event = JSONObject(data.toString())
                                    if (event.optInt("id", -1) == id && (event.has("result") || event.has("error"))) { found = event; break }
                                }
                                data = StringBuilder()
                            } else if (line.startsWith("data:")) {
                                if (data.isNotEmpty()) data.append('\n')
                                data.append(line.removePrefix("data:").removePrefix(" "))
                            }
                        }
                        found ?: error("MCP stream ended before the response arrived.")
                    } else {
                        val source = body.source()
                        check(!source.request(1024 * 1024 + 1L)) { "MCP response is too large." }
                        JSONObject(source.readUtf8())
                    }
                    check(message.optString("jsonrpc") == "2.0" && message.optInt("id", -1) == id) { "Invalid MCP response." }
                    check(!message.has("error")) { "MCP error: ${message.optJSONObject("error")?.optString("message")}" }
                    return message.getJSONObject("result")
                }
            }
            val initialized = rpc("initialize", JSONObject()
                .put("protocolVersion", "2025-11-25").put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "Chevere").put("version", "1.0")))
            version = initialized.getString("protocolVersion")
            check(version in setOf("2025-11-25", "2025-06-18", "2025-03-26")) { "Unsupported MCP protocol version." }
            rpc("notifications/initialized", notification = true)
            check(initialized.optJSONObject("capabilities")?.has("tools") == true) { "Server does not support tools." }
            val tools = mutableListOf<JSONObject>()
            var cursor: String? = null
            var pages = 0
            do {
                check(++pages <= 20) { "Too many MCP tool pages." }
                val params = JSONObject()
                cursor?.let { params.put("cursor", it) }
                val page = rpc("tools/list", params)
                val entries = page.getJSONArray("tools")
                for (i in 0 until entries.length()) tools.add(entries.getJSONObject(i))
                check(tools.size <= 200) { "Server exposes too many tools." }
                val previous = cursor
                cursor = page.optString("nextCursor").takeIf { it.isNotBlank() }
                check(cursor == null || cursor != previous) { "Invalid MCP pagination." }
            } while (cursor != null)
            if (action == "list") ToolResult.Success(tools.joinToString("\n").take(24000))
            else {
                val tool = args["tool"] ?: error("Specify a tool name.")
                check(tools.any { it.getString("name") == tool }) { "Tool is not advertised by this server." }
                val result = rpc("tools/call", JSONObject().put("name", tool)
                    .put("arguments", JSONObject(args["arguments"] ?: "{}")))
                if (result.optBoolean("isError")) ToolResult.Error(result.toString().take(12000))
                else ToolResult.Success(result.toString().take(12000))
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { ToolResult.Error(e.message ?: "MCP connection failed.") }
    }

    private companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
