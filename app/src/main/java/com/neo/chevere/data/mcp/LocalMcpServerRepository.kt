package com.neo.chevere.data.mcp

import com.neo.chevere.data.datasource.local.McpServerDao
import com.neo.chevere.data.datasource.local.McpServerEntity
import com.neo.chevere.domain.McpAuthType
import com.neo.chevere.domain.McpServerConfig
import com.neo.chevere.domain.McpServerDraft
import com.neo.chevere.domain.McpServerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [McpServerRepository] backed by Room for metadata and [McpCredentialStore] for encrypted secrets.
 */
@Singleton
class LocalMcpServerRepository @Inject constructor(
    private val dao: McpServerDao,
    private val credentialStore: McpCredentialStore
) : McpServerRepository {

    override fun observeServers(): Flow<List<McpServerConfig>> = dao.observeAll()
        .map { entities -> entities.map { it.toDomain() } }
        .flowOn(Dispatchers.IO)

    override suspend fun getAllServers(): List<McpServerConfig> = withContext(Dispatchers.IO) {
        dao.getAll().map { it.toDomain() }
    }

    override suspend fun getEnabledServers(): List<McpServerConfig> = withContext(Dispatchers.IO) {
        dao.getEnabled().map { it.toDomain() }
    }

    override suspend fun findByNameOrEndpoint(query: String): McpServerConfig? = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext null

        val enabled = dao.getEnabled().map { it.toDomain() }
        enabled.firstOrNull { it.id == trimmed }
            ?: enabled.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
            ?: enabled.firstOrNull {
                it.endpointUrl.trim().trimEnd('/') == trimmed.trimEnd('/')
            }
    }

    override suspend fun getDecryptedAuthHeader(serverId: String): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            val entity = dao.getById(serverId) ?: return@withContext null
            if (!entity.enabled) return@withContext null

            val authType = entity.parsedAuthType()
            if (authType == McpAuthType.NONE) return@withContext null

            val rawSecret = credentialStore.getSecret(serverId)?.trim()
            if (rawSecret.isNullOrBlank()) return@withContext null

            when (authType) {
                McpAuthType.NONE -> null
                McpAuthType.BEARER_TOKEN -> {
                    val token = stripBearerPrefix(rawSecret)
                    if (token.isEmpty()) null else BEARER_HEADER_NAME to "$BEARER_PREFIX$token"
                }
                McpAuthType.API_KEY_HEADER -> {
                    val headerName = entity.authHeaderName.trim()
                    if (headerName.isEmpty()) null else headerName to rawSecret
                }
            }
        }

    override suspend fun saveServer(draft: McpServerDraft): Result<McpServerConfig> =
        withContext(Dispatchers.IO) {
            try {
                val trimmedName = draft.name.trim()
                if (trimmedName.length !in 1..MAX_NAME_LENGTH) {
                    return@withContext Result.failure(
                        IllegalArgumentException("Server name must be between 1 and $MAX_NAME_LENGTH characters.")
                    )
                }

                val trimmedEndpoint = draft.endpointUrl.trim()
                val parsedUrl = try {
                    trimmedEndpoint.toHttpUrl()
                } catch (e: IllegalArgumentException) {
                    return@withContext Result.failure(
                        IllegalArgumentException("Enter a valid HTTPS MCP endpoint URL.", e)
                    )
                }
                if (!parsedUrl.isHttps || parsedUrl.username.isNotEmpty() || parsedUrl.password.isNotEmpty()) {
                    return@withContext Result.failure(
                        IllegalArgumentException("MCP endpoint must use HTTPS without embedded URL credentials.")
                    )
                }

                val serverId = draft.id?.trim()?.takeIf { it.isNotEmpty() }
                    ?: UUID.randomUUID().toString()
                val existing = dao.getById(serverId)

                val hasDuplicateName = dao.getAll().any {
                    it.id != serverId && it.name.equals(trimmedName, ignoreCase = true)
                }
                if (hasDuplicateName) {
                    return@withContext Result.failure(
                        IllegalArgumentException("An MCP server named \"$trimmedName\" already exists.")
                    )
                }

                val normalizedHeaderName = when (draft.authType) {
                    McpAuthType.NONE -> ""
                    McpAuthType.BEARER_TOKEN -> BEARER_HEADER_NAME
                    McpAuthType.API_KEY_HEADER -> {
                        val header = draft.authHeaderName.trim()
                        if (header.isEmpty() || !HEADER_NAME_REGEX.matches(header)) {
                            return@withContext Result.failure(
                                IllegalArgumentException("API key header name must contain only letters, digits, or hyphens.")
                            )
                        }
                        header
                    }
                }

                val hasCredential = when (draft.authType) {
                    McpAuthType.NONE -> {
                        credentialStore.deleteSecret(serverId)
                        false
                    }
                    McpAuthType.BEARER_TOKEN, McpAuthType.API_KEY_HEADER -> {
                        val rawDraftCredential = draft.credential
                        if (existing == null && rawDraftCredential.isNullOrBlank()) {
                            return@withContext Result.failure(
                                IllegalArgumentException("Provide a token or API key for the selected authentication type.")
                            )
                        }
                        if (rawDraftCredential != null) {
                            val trimmedCredential = rawDraftCredential.trim()
                            val normalizedSecret = if (draft.authType == McpAuthType.BEARER_TOKEN) {
                                stripBearerPrefix(trimmedCredential)
                            } else {
                                trimmedCredential
                            }
                            if (normalizedSecret.isEmpty()) {
                                if (existing == null) {
                                    return@withContext Result.failure(
                                        IllegalArgumentException("Provide a token or API key for the selected authentication type.")
                                    )
                                }
                                credentialStore.deleteSecret(serverId)
                                false
                            } else {
                                credentialStore.putSecret(serverId, normalizedSecret)
                                true
                            }
                        } else {
                            existing?.hasCredential ?: false
                        }
                    }
                }

                val now = System.currentTimeMillis()
                val entity = McpServerEntity(
                    id = serverId,
                    name = trimmedName,
                    endpointUrl = trimmedEndpoint,
                    authType = draft.authType.name,
                    authHeaderName = normalizedHeaderName,
                    hasCredential = hasCredential,
                    enabled = draft.enabled,
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now
                )
                dao.upsert(entity)
                Result.success(entity.toDomain())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    override suspend fun setServerEnabled(serverId: String, enabled: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val updated = dao.updateEnabled(
                    id = serverId,
                    enabled = enabled,
                    updatedAt = System.currentTimeMillis()
                )
                if (updated == 0) {
                    Result.failure(NoSuchElementException("MCP server not found."))
                } else {
                    Result.success(Unit)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    override suspend fun deleteServer(serverId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            credentialStore.deleteSecret(serverId)
            dao.deleteById(serverId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun McpServerEntity.parsedAuthType(): McpAuthType {
        return runCatching { McpAuthType.valueOf(authType) }.getOrDefault(McpAuthType.NONE)
    }

    private fun McpServerEntity.toDomain(): McpServerConfig {
        return McpServerConfig(
            id = id,
            name = name,
            endpointUrl = endpointUrl,
            authType = parsedAuthType(),
            authHeaderName = authHeaderName,
            hasCredential = hasCredential,
            enabled = enabled,
            createdAt = createdAt,
            updatedAt = updatedAt
        )
    }

    private fun stripBearerPrefix(value: String): String {
        return value.replaceFirst(BEARER_PREFIX_REGEX, "").trim()
    }

    private companion object {
        const val MAX_NAME_LENGTH = 48
        const val BEARER_HEADER_NAME = "Authorization"
        const val BEARER_PREFIX = "Bearer "
        val BEARER_PREFIX_REGEX = Regex("^Bearer(?:\\s+|$)", RegexOption.IGNORE_CASE)
        val HEADER_NAME_REGEX = Regex("^[A-Za-z0-9-]+$")
    }
}
