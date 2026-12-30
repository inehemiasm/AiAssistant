package com.neo.chevere.domain

import kotlinx.coroutines.flow.Flow

/**
 * Persistence boundary for saved remote MCP server configurations and their encrypted credentials.
 *
 * Callers never interact with Room entities, Android Keystore primitives, or HTTP transport details.
 */
interface McpServerRepository {
    /** Observes all saved MCP server configurations ordered by name. */
    fun observeServers(): Flow<List<McpServerConfig>>

    /** Returns all saved MCP server configurations ordered by name. */
    suspend fun getAllServers(): List<McpServerConfig>

    /** Returns all enabled MCP server configurations ordered by name. */
    suspend fun getEnabledServers(): List<McpServerConfig>

    /**
     * Finds an enabled MCP server matching [query] by exact ID, case-insensitive name,
     * or exact endpoint URL (ignoring trailing slashes).
     */
    suspend fun findByNameOrEndpoint(query: String): McpServerConfig?

    /**
     * Resolves the decrypted `(headerName, headerValue)` pair for [serverId], or `null` if the
     * server does not exist, is disabled, uses [McpAuthType.NONE], or has no stored secret.
     */
    suspend fun getDecryptedAuthHeader(serverId: String): Pair<String, String>?

    /** Validates and saves a new or existing MCP server configuration and its optional credential. */
    suspend fun saveServer(draft: McpServerDraft): Result<McpServerConfig>

    /** Enables or disables an existing saved MCP server without altering its other fields. */
    suspend fun setServerEnabled(serverId: String, enabled: Boolean): Result<Unit>

    /** Deletes an MCP server configuration and permanently removes any associated stored credential. */
    suspend fun deleteServer(serverId: String): Result<Unit>
}
