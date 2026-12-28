package com.neo.chevere.data.mcp

import com.neo.chevere.data.datasource.local.McpServerDao
import com.neo.chevere.data.datasource.local.McpServerEntity
import com.neo.chevere.domain.McpAuthType
import com.neo.chevere.domain.McpServerDraft
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMcpServerRepositoryTest {

    private class FakeMcpServerDao : McpServerDao {
        private val state = MutableStateFlow<Map<String, McpServerEntity>>(emptyMap())

        override fun observeAll(): Flow<List<McpServerEntity>> =
            state.map { map -> map.values.sortedBy { it.name.lowercase() } }

        override suspend fun getAll(): List<McpServerEntity> =
            state.value.values.sortedBy { it.name.lowercase() }

        override suspend fun getEnabled(): List<McpServerEntity> =
            state.value.values.filter { it.enabled }.sortedBy { it.name.lowercase() }

        override suspend fun getById(id: String): McpServerEntity? = state.value[id]

        override suspend fun upsert(entity: McpServerEntity) {
            state.value = state.value + (entity.id to entity)
        }

        override suspend fun updateEnabled(id: String, enabled: Boolean, updatedAt: Long): Int {
            val current = state.value[id] ?: return 0
            state.value = state.value + (id to current.copy(enabled = enabled, updatedAt = updatedAt))
            return 1
        }

        override suspend fun deleteById(id: String): Int {
            if (!state.value.containsKey(id)) return 0
            state.value = state.value - id
            return 1
        }
    }

    private class FakeMcpCredentialStore : McpCredentialStore {
        val secrets = mutableMapOf<String, String>()

        override suspend fun putSecret(serverId: String, secret: String) {
            secrets[serverId] = secret
        }

        override suspend fun getSecret(serverId: String): String? = secrets[serverId]

        override suspend fun deleteSecret(serverId: String) {
            secrets.remove(serverId)
        }
    }

    private fun createRepo(
        dao: FakeMcpServerDao = FakeMcpServerDao(),
        store: FakeMcpCredentialStore = FakeMcpCredentialStore()
    ): Triple<LocalMcpServerRepository, FakeMcpServerDao, FakeMcpCredentialStore> {
        return Triple(LocalMcpServerRepository(dao, store), dao, store)
    }

    @Test
    fun saveServer_noneAuth_persistsMetadataWithoutCredential() = runTest {
        val (repo, _, store) = createRepo()

        val result = repo.saveServer(
            McpServerDraft(
                name = "  Public Docs  ",
                endpointUrl = "  https://mcp.example.com/v1  ",
                authType = McpAuthType.NONE,
                authHeaderName = "X-Ignored",
                credential = "ignored-secret"
            )
        )

        assertTrue(result.isSuccess)
        val saved = result.getOrThrow()
        assertEquals("Public Docs", saved.name)
        assertEquals("https://mcp.example.com/v1", saved.endpointUrl)
        assertEquals(McpAuthType.NONE, saved.authType)
        assertEquals("", saved.authHeaderName)
        assertFalse(saved.hasCredential)
        assertTrue(saved.enabled)
        assertTrue(store.secrets.isEmpty())
        assertNull(repo.getDecryptedAuthHeader(saved.id))
        assertEquals(listOf(saved), repo.observeServers().first())
    }

    @Test
    fun saveServer_bearerToken_stripsDuplicateBearerPrefixAndResolvesHeader() = runTest {
        val (repo, _, store) = createRepo()

        val result = repo.saveServer(
            McpServerDraft(
                name = "GitHub MCP",
                endpointUrl = "https://api.githubcopilot.com/mcp/",
                authType = McpAuthType.BEARER_TOKEN,
                authHeaderName = "X-Custom",
                credential = "  Bearer ghp_secret_123  "
            )
        )

        assertTrue(result.isSuccess)
        val saved = result.getOrThrow()
        assertEquals(McpAuthType.BEARER_TOKEN, saved.authType)
        assertEquals("Authorization", saved.authHeaderName)
        assertTrue(saved.hasCredential)
        assertEquals("ghp_secret_123", store.secrets[saved.id])
        assertEquals("Authorization" to "Bearer ghp_secret_123", repo.getDecryptedAuthHeader(saved.id))
    }

    @Test
    fun getDecryptedAuthHeader_bearerPrefixInRawStore_avoidsDoublePrefix() = runTest {
        val (repo, _, store) = createRepo()
        val saved = repo.saveServer(
            McpServerDraft(
                name = "Preexisting",
                endpointUrl = "https://mcp.example.com/rpc",
                authType = McpAuthType.BEARER_TOKEN,
                credential = "tok_1"
            )
        ).getOrThrow()

        // Simulate legacy or externally written secret that already contains a Bearer prefix.
        store.putSecret(saved.id, "bearer tok_legacy")

        assertEquals("Authorization" to "Bearer tok_legacy", repo.getDecryptedAuthHeader(saved.id))
    }

    @Test
    fun saveServer_apiKeyHeader_persistsHeaderAndResolvesSecret() = runTest {
        val (repo, _, store) = createRepo()

        val saved = repo.saveServer(
            McpServerDraft(
                name = "Internal Tools",
                endpointUrl = "https://tools.internal.example/mcp",
                authType = McpAuthType.API_KEY_HEADER,
                authHeaderName = "  X-Api-Key  ",
                credential = "  key_999  "
            )
        ).getOrThrow()

        assertEquals(McpAuthType.API_KEY_HEADER, saved.authType)
        assertEquals("X-Api-Key", saved.authHeaderName)
        assertTrue(saved.hasCredential)
        assertEquals("key_999", store.secrets[saved.id])
        assertEquals("X-Api-Key" to "key_999", repo.getDecryptedAuthHeader(saved.id))
    }

    @Test
    fun saveServer_rejectsHttpAndEmbeddedUrlCredentials() = runTest {
        val (repo, _, _) = createRepo()

        val httpResult = repo.saveServer(
            McpServerDraft(name = "Plain HTTP", endpointUrl = "http://mcp.example.com")
        )
        assertTrue(httpResult.isFailure)

        val userInfoResult = repo.saveServer(
            McpServerDraft(name = "UserInfo", endpointUrl = "https://user:pass@mcp.example.com")
        )
        assertTrue(userInfoResult.isFailure)

        val usernameOnlyResult = repo.saveServer(
            McpServerDraft(name = "UserOnly", endpointUrl = "https://user@mcp.example.com")
        )
        assertTrue(usernameOnlyResult.isFailure)

        val invalidUrlResult = repo.saveServer(
            McpServerDraft(name = "Malformed", endpointUrl = "not a url")
        )
        assertTrue(invalidUrlResult.isFailure)
    }

    @Test
    fun saveServer_rejectsDuplicateNameInvalidNameInvalidHeaderAndMissingSecret() = runTest {
        val (repo, _, _) = createRepo()

        assertTrue(
            repo.saveServer(McpServerDraft(name = "   ", endpointUrl = "https://a.example")).isFailure
        )
        assertTrue(
            repo.saveServer(
                McpServerDraft(name = "a".repeat(49), endpointUrl = "https://a.example")
            ).isFailure
        )
        assertTrue(
            repo.saveServer(
                McpServerDraft(
                    name = "Bad Header",
                    endpointUrl = "https://a.example",
                    authType = McpAuthType.API_KEY_HEADER,
                    authHeaderName = "X Invalid Header!",
                    credential = "abc"
                )
            ).isFailure
        )
        assertTrue(
            repo.saveServer(
                McpServerDraft(
                    name = "Blank Header",
                    endpointUrl = "https://a.example",
                    authType = McpAuthType.API_KEY_HEADER,
                    authHeaderName = "   ",
                    credential = "abc"
                )
            ).isFailure
        )
        assertTrue(
            repo.saveServer(
                McpServerDraft(
                    name = "No Secret Bearer",
                    endpointUrl = "https://a.example",
                    authType = McpAuthType.BEARER_TOKEN,
                    credential = null
                )
            ).isFailure
        )
        assertTrue(
            repo.saveServer(
                McpServerDraft(
                    name = "Bearer Prefix Only",
                    endpointUrl = "https://a.example",
                    authType = McpAuthType.BEARER_TOKEN,
                    credential = "Bearer   "
                )
            ).isFailure
        )

        val first = repo.saveServer(
            McpServerDraft(name = "Linear", endpointUrl = "https://mcp.linear.app/sse")
        ).getOrThrow()

        val duplicate = repo.saveServer(
            McpServerDraft(name = "linear", endpointUrl = "https://other.example/mcp")
        )
        assertTrue(duplicate.isFailure)

        // Updating the same server ID with the same name is allowed.
        val updatedSame = repo.saveServer(
            McpServerDraft(id = first.id, name = "linear", endpointUrl = "https://mcp.linear.app/sse")
        )
        assertTrue(updatedSame.isSuccess)
    }

    @Test
    fun saveServer_updateWithoutCredential_preservesExistingSecret() = runTest {
        val (repo, _, store) = createRepo()

        val created = repo.saveServer(
            McpServerDraft(
                name = "Notion",
                endpointUrl = "https://mcp.notion.com/mcp",
                authType = McpAuthType.BEARER_TOKEN,
                credential = "secret_notion_1"
            )
        ).getOrThrow()

        val updated = repo.saveServer(
            McpServerDraft(
                id = created.id,
                name = "Notion Prod",
                endpointUrl = "https://mcp.notion.com/v2/mcp",
                authType = McpAuthType.BEARER_TOKEN,
                credential = null
            )
        ).getOrThrow()

        assertEquals(created.id, updated.id)
        assertEquals(created.createdAt, updated.createdAt)
        assertEquals("Notion Prod", updated.name)
        assertTrue(updated.hasCredential)
        assertEquals("secret_notion_1", store.secrets[created.id])
        assertEquals("Authorization" to "Bearer secret_notion_1", repo.getDecryptedAuthHeader(created.id))
    }

    @Test
    fun saveServer_switchingToNone_deletesStoredSecret() = runTest {
        val (repo, _, store) = createRepo()

        val created = repo.saveServer(
            McpServerDraft(
                name = "Auth Server",
                endpointUrl = "https://mcp.example.com",
                authType = McpAuthType.API_KEY_HEADER,
                authHeaderName = "X-Token",
                credential = "secret_val"
            )
        ).getOrThrow()
        assertNotNull(store.secrets[created.id])

        val downgraded = repo.saveServer(
            McpServerDraft(
                id = created.id,
                name = created.name,
                endpointUrl = created.endpointUrl,
                authType = McpAuthType.NONE
            )
        ).getOrThrow()

        assertFalse(downgraded.hasCredential)
        assertEquals("", downgraded.authHeaderName)
        assertNull(store.secrets[created.id])
        assertNull(repo.getDecryptedAuthHeader(created.id))
    }

    @Test
    fun findByNameOrEndpoint_matchesEnabledByIdNameOrUrlIgnoringTrailingSlashAndIgnoresDisabled() = runTest {
        val (repo, _, _) = createRepo()

        val alpha = repo.saveServer(
            McpServerDraft(
                name = "Alpha Server",
                endpointUrl = "https://alpha.example.com/mcp/",
                authType = McpAuthType.BEARER_TOKEN,
                credential = "alpha_tok",
                enabled = true
            )
        ).getOrThrow()

        val disabled = repo.saveServer(
            McpServerDraft(
                name = "Beta Server",
                endpointUrl = "https://beta.example.com/mcp",
                authType = McpAuthType.BEARER_TOKEN,
                credential = "beta_tok",
                enabled = false
            )
        ).getOrThrow()

        assertEquals(alpha, repo.findByNameOrEndpoint(alpha.id))
        assertEquals(alpha, repo.findByNameOrEndpoint("  alpha server "))
        assertEquals(alpha, repo.findByNameOrEndpoint("https://alpha.example.com/mcp"))
        assertEquals(alpha, repo.findByNameOrEndpoint("https://alpha.example.com/mcp/"))

        assertNull(repo.findByNameOrEndpoint(disabled.id))
        assertNull(repo.findByNameOrEndpoint("Beta Server"))
        assertNull(repo.findByNameOrEndpoint("https://beta.example.com/mcp"))
        assertNull(repo.getDecryptedAuthHeader(disabled.id))
        assertEquals(listOf(alpha), repo.getEnabledServers())
        assertEquals(2, repo.getAllServers().size)

        assertTrue(repo.setServerEnabled(disabled.id, true).isSuccess)
        assertEquals("Beta Server", repo.findByNameOrEndpoint("beta server")?.name)
        assertEquals("Authorization" to "Bearer beta_tok", repo.getDecryptedAuthHeader(disabled.id))
        assertTrue(repo.setServerEnabled("missing-id", false).isFailure)
    }

    @Test
    fun deleteServer_removesMetadataAndEncryptedSecret() = runTest {
        val (repo, dao, store) = createRepo()

        val saved = repo.saveServer(
            McpServerDraft(
                name = "Temp",
                endpointUrl = "https://temp.example.com/mcp",
                authType = McpAuthType.BEARER_TOKEN,
                credential = "temp_tok"
            )
        ).getOrThrow()

        assertTrue(repo.deleteServer(saved.id).isSuccess)
        assertNull(dao.getById(saved.id))
        assertNull(store.secrets[saved.id])
        assertTrue(repo.getAllServers().isEmpty())
    }
}
