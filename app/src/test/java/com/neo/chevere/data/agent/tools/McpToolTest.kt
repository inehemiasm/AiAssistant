package com.neo.chevere.data.agent.tools

import android.app.Application
import com.neo.chevere.data.agent.ToolResult
import com.neo.chevere.domain.McpAuthType
import com.neo.chevere.domain.McpServerConfig
import com.neo.chevere.domain.McpServerRepository
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class McpToolTest {

    private val context = RuntimeEnvironment.getApplication()

    private fun sampleServer(
        id: String = "srv-1",
        name: String = "GitHub",
        endpointUrl: String = "https://api.githubcopilot.com/mcp/",
        authType: McpAuthType = McpAuthType.BEARER_TOKEN,
        authHeaderName: String = "Authorization",
        hasCredential: Boolean = true,
        enabled: Boolean = true
    ) = McpServerConfig(
        id = id,
        name = name,
        endpointUrl = endpointUrl,
        authType = authType,
        authHeaderName = authHeaderName,
        hasCredential = hasCredential,
        enabled = enabled,
        createdAt = 1000L,
        updatedAt = 1000L
    )

    @Test
    fun serversActionListsSavedEnabledServersWithoutSecrets() = runTest {
        val repo = mock<McpServerRepository>()
        whenever(repo.getEnabledServers()).thenReturn(
            listOf(
                sampleServer(
                    id = "srv-1",
                    name = "PublicDocs",
                    endpointUrl = "https://docs.example.com/mcp",
                    authType = McpAuthType.NONE,
                    authHeaderName = "",
                    hasCredential = false
                ),
                sampleServer(
                    id = "srv-2",
                    name = "GitHub",
                    endpointUrl = "https://api.githubcopilot.com/mcp/",
                    authType = McpAuthType.BEARER_TOKEN,
                    authHeaderName = "Authorization",
                    hasCredential = true
                ),
                sampleServer(
                    id = "srv-3",
                    name = "Internal",
                    endpointUrl = "https://tools.internal.example/mcp",
                    authType = McpAuthType.API_KEY_HEADER,
                    authHeaderName = "X-Api-Key",
                    hasCredential = true
                )
            )
        )

        val tool = McpTool(context, repo)
        val explicitResult = tool.execute(mapOf("action" to "servers")) as ToolResult.Success
        val defaultResult = tool.execute(emptyMap()) as ToolResult.Success

        listOf(explicitResult.data, defaultResult.data).forEach { output ->
            assertTrue(output.contains("PublicDocs"))
            assertTrue(output.contains("docs.example.com"))
            assertTrue(output.contains("NONE"))
            assertTrue(output.contains("GitHub"))
            assertTrue(output.contains("api.githubcopilot.com"))
            assertTrue(output.contains("BEARER_TOKEN"))
            assertTrue(output.contains("Internal"))
            assertTrue(output.contains("tools.internal.example"))
            assertTrue(output.contains("API_KEY_HEADER"))
            assertFalse(output.contains("ghp_"))
            assertFalse(output.contains("Bearer "))
        }
        verify(repo, never()).getDecryptedAuthHeader(any())
    }

    @Test
    fun serversActionHandlesEmptyListGracefully() = runTest {
        val repo = mock<McpServerRepository>()
        whenever(repo.getEnabledServers()).thenReturn(emptyList())

        val result = McpTool(context, repo).execute(mapOf("action" to "servers"))

        assertTrue(result is ToolResult.Success)
        val message = (result as ToolResult.Success).data
        assertTrue(message.contains("No saved MCP servers"))
        assertTrue(message.contains("Settings -> MCP Servers"))
    }

    @Test
    fun listActionWithSavedServerReturnsConfirmationWithoutLeakingSecret() = runTest {
        val repo = mock<McpServerRepository>()
        val server = sampleServer()
        whenever(repo.findByNameOrEndpoint("GitHub")).thenReturn(server)
        whenever(repo.getDecryptedAuthHeader(server.id)).thenReturn("Authorization" to "Bearer ghp_super_secret_token")

        val result = McpTool(context, repo).execute(
            mapOf("action" to "list", "server" to "GitHub")
        )

        assertTrue(result is ToolResult.NeedsConfirmation)
        val confirmation = (result as ToolResult.NeedsConfirmation).message
        assertTrue(confirmation.contains("api.githubcopilot.com"))
        assertTrue(confirmation.contains("BEARER_TOKEN"))
        assertTrue(confirmation.contains("GitHub"))
        assertFalse(confirmation.contains("ghp_super_secret_token"))
        verify(repo, never()).getDecryptedAuthHeader(any())
    }

    @Test
    fun unknownOrDisabledServerReturnsError() = runTest {
        val repo = mock<McpServerRepository>()
        whenever(repo.findByNameOrEndpoint("DisabledServer")).thenReturn(null)

        val result = McpTool(context, repo).execute(
            mapOf("action" to "list", "server" to "DisabledServer")
        )

        assertTrue(result is ToolResult.Error)
        assertTrue((result as ToolResult.Error).message.contains("not found or disabled"))
    }

    @Test
    fun rawHttpsEndpointWorksAndRejectsHttpOrEmbeddedCredentials() = runTest {
        val tool = McpTool(context)

        val httpError = tool.execute(mapOf("endpoint" to "http://example.com/mcp", "action" to "list"))
        assertTrue(httpError is ToolResult.Error)

        val credsError = tool.execute(mapOf("endpoint" to "https://user:pass@example.com/mcp", "action" to "list"))
        assertTrue(credsError is ToolResult.Error)

        val userOnlyError = tool.execute(mapOf("endpoint" to "https://user@example.com/mcp", "action" to "list"))
        assertTrue(userOnlyError is ToolResult.Error)

        val valid = tool.execute(mapOf("endpoint" to "https://example.com/mcp", "action" to "list"))
        assertTrue(valid is ToolResult.NeedsConfirmation)
    }

    @Test
    fun confirmingSavedServerCallInjectsAuthHeaderIntoRpcRequests() = runTest {
        val repo = mock<McpServerRepository>()
        val server = sampleServer()
        whenever(repo.findByNameOrEndpoint("GitHub")).thenReturn(server)
        whenever(repo.getDecryptedAuthHeader(server.id)).thenReturn("Authorization" to "Bearer ghp_secret_999")

        val recordedAuthHeaders = mutableListOf<String?>()
        val client = mockMcpClient(recordedAuthHeaders)

        val tool = McpTool(context, repo, client)
        val pending = tool.execute(
            mapOf(
                "action" to "call",
                "server" to "GitHub",
                "tool" to "list_repos",
                "arguments" to "{}"
            )
        ) as ToolResult.NeedsConfirmation

        verify(repo, never()).getDecryptedAuthHeader(any())

        val finalResult = pending.onConfirm()
        assertTrue(finalResult is ToolResult.Success)
        assertTrue((finalResult as ToolResult.Success).data.contains("ok"))
        verify(repo).getDecryptedAuthHeader(server.id)
        assertTrue(recordedAuthHeaders.isNotEmpty())
        assertTrue(recordedAuthHeaders.all { it == "Bearer ghp_secret_999" })
    }

    @Test
    fun rawEndpointMatchingSavedServerUsesStoredCustomApiKeyHeader() = runTest {
        val repo = mock<McpServerRepository>()
        val server = sampleServer(
            id = "srv-api",
            name = "CustomApi",
            endpointUrl = "https://mcp.custom.example/rpc",
            authType = McpAuthType.API_KEY_HEADER,
            authHeaderName = "X-Api-Key",
            hasCredential = true
        )
        whenever(repo.findByNameOrEndpoint("https://mcp.custom.example/rpc")).thenReturn(server)
        whenever(repo.getDecryptedAuthHeader(server.id)).thenReturn("X-Api-Key" to "key_secret_42")

        val recordedCustomHeaders = mutableListOf<String?>()
        val client = mockMcpClient(recordedCustomHeaders, headerName = "X-Api-Key")

        val tool = McpTool(context, repo, client)
        val pending = tool.execute(
            mapOf(
                "action" to "list",
                "endpoint" to "https://mcp.custom.example/rpc"
            )
        ) as ToolResult.NeedsConfirmation

        assertTrue(pending.message.contains("API_KEY_HEADER"))
        assertTrue(pending.message.contains("CustomApi"))
        assertFalse(pending.message.contains("key_secret_42"))

        val finalResult = pending.onConfirm()
        assertTrue(finalResult is ToolResult.Success)
        assertEquals(listOf("key_secret_42", "key_secret_42", "key_secret_42"), recordedCustomHeaders)
    }

    private fun mockMcpClient(
        recordedHeaders: MutableList<String?>,
        headerName: String = "Authorization"
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                recordedHeaders.add(request.header(headerName))

                val bodyBuffer = Buffer()
                request.body?.writeTo(bodyBuffer)
                val rpcReq = JSONObject(bodyBuffer.readUtf8())
                val method = rpcReq.getString("method")
                val id = rpcReq.optInt("id", -1)

                val responseJson = when (method) {
                    "initialize" -> JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", id)
                        .put(
                            "result",
                            JSONObject()
                                .put("protocolVersion", "2025-11-25")
                                .put("capabilities", JSONObject().put("tools", JSONObject()))
                        )
                    "notifications/initialized" -> JSONObject()
                    "tools/list" -> JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", id)
                        .put(
                            "result",
                            JSONObject().put(
                                "tools",
                                JSONArray().put(JSONObject().put("name", "list_repos"))
                            )
                        )
                    "tools/call" -> JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", id)
                        .put("result", JSONObject().put("status", "ok"))
                    else -> error("Unexpected method: $method")
                }

                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/json")
                    .body(responseJson.toString().toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
    }
}
