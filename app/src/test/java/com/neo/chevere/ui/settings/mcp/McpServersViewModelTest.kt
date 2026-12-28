package com.neo.chevere.ui.settings.mcp

import com.neo.chevere.domain.McpAuthType
import com.neo.chevere.domain.McpServerConfig
import com.neo.chevere.domain.McpServerDraft
import com.neo.chevere.domain.McpServerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class McpServersViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var fakeRepository: FakeMcpServerRepository
    private lateinit var viewModel: McpServersViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeRepository = FakeMcpServerRepository()
        viewModel = McpServersViewModel(fakeRepository)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun observeServers_transitionsFromLoadingToEmptyAndPopulated() {
        assertEquals(McpServersContentState.Loading, viewModel.uiState.value.content)

        runTest(testDispatcher) {
            advanceUntilIdle()
            assertEquals(McpServersContentState.Empty, viewModel.uiState.value.content)

        fakeRepository.emitServers(
            listOf(
                McpServerConfig(
                    id = "srv-1",
                    name = "GitHub MCP",
                    endpointUrl = "https://api.githubcopilot.com/mcp/",
                    authType = McpAuthType.BEARER_TOKEN,
                    authHeaderName = "Authorization",
                    hasCredential = true,
                    enabled = true,
                    createdAt = 100L,
                    updatedAt = 100L
                )
            )
        )
        advanceUntilIdle()

        val populated = viewModel.uiState.value.content as McpServersContentState.Populated
        assertEquals(1, populated.servers.size)
        val server = populated.servers.single()
        assertEquals("GitHub MCP", server.name)
        assertEquals("api.githubcopilot.com", server.host)
        assertTrue(server.hasCredential)
        assertTrue(server.enabled)
        }
    }

    @Test
    fun addServer_succeeds_closesDialog_andSetsStatusMessage() = runTest(testDispatcher) {
        advanceUntilIdle()

        viewModel.onIntent(McpServersIntent.OpenAddDialog)
        viewModel.onIntent(McpServersIntent.UpdateName("Context7"))
        viewModel.onIntent(McpServersIntent.UpdateEndpointUrl("https://mcp.context7.com/mcp"))
        viewModel.onIntent(McpServersIntent.UpdateAuthType(McpAuthType.API_KEY_HEADER))
        viewModel.onIntent(McpServersIntent.UpdateAuthHeaderName("X-API-Key"))
        viewModel.onIntent(McpServersIntent.UpdateCredentialInput("secret-123"))
        viewModel.onIntent(McpServersIntent.SaveServer)
        advanceUntilIdle()

        assertEquals(McpServerEditorState.Closed, viewModel.uiState.value.editor)
        assertEquals("Saved Context7", viewModel.uiState.value.statusMessage)
        val savedDraft = fakeRepository.savedDrafts.single()
        assertNull(savedDraft.id)
        assertEquals("Context7", savedDraft.name)
        assertEquals("https://mcp.context7.com/mcp", savedDraft.endpointUrl)
        assertEquals(McpAuthType.API_KEY_HEADER, savedDraft.authType)
        assertEquals("X-API-Key", savedDraft.authHeaderName)
        assertEquals("secret-123", savedDraft.credential)

        val populated = viewModel.uiState.value.content as McpServersContentState.Populated
        assertEquals(1, populated.servers.size)
        assertEquals("mcp.context7.com", populated.servers.single().host)

        viewModel.onIntent(McpServersIntent.DismissStatusMessage)
        assertNull(viewModel.uiState.value.statusMessage)
    }

    @Test
    fun saveServer_validationFailure_surfacesErrorWithoutClosingDialog() = runTest(testDispatcher) {
        advanceUntilIdle()
        fakeRepository.nextSaveError = IllegalArgumentException("MCP endpoint must use HTTPS.")

        viewModel.onIntent(McpServersIntent.OpenAddDialog)
        viewModel.onIntent(McpServersIntent.UpdateName("Local Test"))
        viewModel.onIntent(McpServersIntent.UpdateEndpointUrl("http://example.com/mcp"))
        viewModel.onIntent(McpServersIntent.SaveServer)
        advanceUntilIdle()

        val editor = viewModel.uiState.value.editor as McpServerEditorState.Open
        assertFalse(editor.isSaving)
        assertEquals("MCP endpoint must use HTTPS.", editor.errorMessage)
        assertEquals("Local Test", editor.name)
        assertEquals(McpServersContentState.Empty, viewModel.uiState.value.content)

        // Subsequent edit clears errorMessage
        viewModel.onIntent(McpServersIntent.UpdateEndpointUrl("https://example.com/mcp"))
        val updatedEditor = viewModel.uiState.value.editor as McpServerEditorState.Open
        assertNull(updatedEditor.errorMessage)
    }

    @Test
    fun editServer_withBlankCredentialInput_passesNullCredentialToPreserveSecret() = runTest(testDispatcher) {
        val existing = McpServerConfig(
            id = "srv-edit",
            name = "Private MCP",
            endpointUrl = "https://mcp.internal.example/sse",
            authType = McpAuthType.BEARER_TOKEN,
            authHeaderName = "Authorization",
            hasCredential = true,
            enabled = false,
            createdAt = 100L,
            updatedAt = 100L
        )
        fakeRepository.emitServers(listOf(existing))
        advanceUntilIdle()

        val uiServer = (viewModel.uiState.value.content as McpServersContentState.Populated)
            .servers
            .single()

        viewModel.onIntent(McpServersIntent.OpenEditDialog(uiServer))
        val opened = viewModel.uiState.value.editor as McpServerEditorState.Open
        assertEquals("srv-edit", opened.editingId)
        assertEquals("", opened.credentialInput)
        assertTrue(opened.hasExistingCredential)

        viewModel.onIntent(McpServersIntent.UpdateName("Private MCP Renamed"))
        viewModel.onIntent(McpServersIntent.SaveServer)
        advanceUntilIdle()

        assertEquals(McpServerEditorState.Closed, viewModel.uiState.value.editor)
        assertEquals("Updated Private MCP Renamed", viewModel.uiState.value.statusMessage)
        val draft = fakeRepository.savedDrafts.single()
        assertEquals("srv-edit", draft.id)
        assertEquals("Private MCP Renamed", draft.name)
        assertNull(draft.credential)
        assertFalse(draft.enabled)

        val updated = (viewModel.uiState.value.content as McpServersContentState.Populated)
            .servers
            .single()
        assertTrue(updated.hasCredential)
    }

    @Test
    fun toggleEnabledAndDeleteServer_updateStateCleanly() = runTest(testDispatcher) {
        val existing = McpServerConfig(
            id = "srv-del",
            name = "Temp Server",
            endpointUrl = "https://temp.example.com/mcp",
            authType = McpAuthType.NONE,
            authHeaderName = "",
            hasCredential = false,
            enabled = true,
            createdAt = 100L,
            updatedAt = 100L
        )
        fakeRepository.emitServers(listOf(existing))
        advanceUntilIdle()

        viewModel.onIntent(McpServersIntent.ToggleServerEnabled("srv-del", enabled = false))
        advanceUntilIdle()

        val disabled = (viewModel.uiState.value.content as McpServersContentState.Populated)
            .servers
            .single()
        assertFalse(disabled.enabled)

        viewModel.onIntent(McpServersIntent.RequestDeleteServer(disabled))
        assertNotNull(viewModel.uiState.value.deleteConfirmationTarget)

        viewModel.onIntent(McpServersIntent.CancelDeleteServer)
        assertNull(viewModel.uiState.value.deleteConfirmationTarget)
        assertTrue(viewModel.uiState.value.content is McpServersContentState.Populated)

        viewModel.onIntent(McpServersIntent.RequestDeleteServer(disabled))
        viewModel.onIntent(McpServersIntent.ConfirmDeleteServer)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.deleteConfirmationTarget)
        assertEquals(McpServersContentState.Empty, viewModel.uiState.value.content)
        assertEquals("Deleted Temp Server", viewModel.uiState.value.statusMessage)
    }

    private class FakeMcpServerRepository : McpServerRepository {
        private val serversFlow = MutableStateFlow<List<McpServerConfig>>(emptyList())
        private val secrets = mutableMapOf<String, String>()

        val savedDrafts = mutableListOf<McpServerDraft>()
        var nextSaveError: Throwable? = null

        fun emitServers(servers: List<McpServerConfig>) {
            serversFlow.value = servers.sortedBy { it.name.lowercase() }
        }

        override fun observeServers(): Flow<List<McpServerConfig>> = serversFlow.asStateFlow()

        override suspend fun getAllServers(): List<McpServerConfig> = serversFlow.value

        override suspend fun getEnabledServers(): List<McpServerConfig> =
            serversFlow.value.filter { it.enabled }

        override suspend fun findByNameOrEndpoint(query: String): McpServerConfig? {
            val trimmed = query.trim()
            return getEnabledServers().firstOrNull {
                it.id == trimmed ||
                    it.name.equals(trimmed, ignoreCase = true) ||
                    it.endpointUrl.trimEnd('/') == trimmed.trimEnd('/')
            }
        }

        override suspend fun getDecryptedAuthHeader(serverId: String): Pair<String, String>? {
            val server = serversFlow.value.firstOrNull { it.id == serverId && it.enabled } ?: return null
            val secret = secrets[serverId] ?: return null
            return when (server.authType) {
                McpAuthType.NONE -> null
                McpAuthType.BEARER_TOKEN -> "Authorization" to "Bearer $secret"
                McpAuthType.API_KEY_HEADER -> server.authHeaderName to secret
            }
        }

        override suspend fun saveServer(draft: McpServerDraft): Result<McpServerConfig> {
            savedDrafts.add(draft)
            nextSaveError?.let { error ->
                nextSaveError = null
                return Result.failure(error)
            }

            val id = draft.id ?: "srv-${serversFlow.value.size + 1}"
            val existing = serversFlow.value.firstOrNull { it.id == id }
            val hasCredential = when (draft.authType) {
                McpAuthType.NONE -> {
                    secrets.remove(id)
                    false
                }
                McpAuthType.BEARER_TOKEN, McpAuthType.API_KEY_HEADER -> {
                    when {
                        draft.credential == null -> existing?.hasCredential ?: false
                        draft.credential.isBlank() -> {
                            secrets.remove(id)
                            false
                        }
                        else -> {
                            secrets[id] = draft.credential
                            true
                        }
                    }
                }
            }

            val now = 200L
            val saved = McpServerConfig(
                id = id,
                name = draft.name.trim(),
                endpointUrl = draft.endpointUrl.trim(),
                authType = draft.authType,
                authHeaderName = draft.authHeaderName,
                hasCredential = hasCredential,
                enabled = draft.enabled,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now
            )

            val next = serversFlow.value.filterNot { it.id == id } + saved
            emitServers(next)
            return Result.success(saved)
        }

        override suspend fun setServerEnabled(serverId: String, enabled: Boolean): Result<Unit> {
            val target = serversFlow.value.firstOrNull { it.id == serverId }
                ?: return Result.failure(NoSuchElementException("MCP server not found."))
            val updated = target.copy(enabled = enabled, updatedAt = 300L)
            emitServers(serversFlow.value.filterNot { it.id == serverId } + updated)
            return Result.success(Unit)
        }

        override suspend fun deleteServer(serverId: String): Result<Unit> {
            secrets.remove(serverId)
            emitServers(serversFlow.value.filterNot { it.id == serverId })
            return Result.success(Unit)
        }
    }
}
