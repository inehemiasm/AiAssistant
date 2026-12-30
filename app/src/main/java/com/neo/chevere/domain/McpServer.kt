package com.neo.chevere.domain

/**
 * Supported HTTP authentication mechanisms for a saved remote MCP server.
 */
enum class McpAuthType {
    /** No authentication header is sent with requests. */
    NONE,

    /** Sends `Authorization: Bearer <token>` using the stored secret. */
    BEARER_TOKEN,

    /** Sends a custom header `<authHeaderName>: <key>` using the stored secret. */
    API_KEY_HEADER
}

/**
 * Persisted configuration metadata for a saved remote MCP server.
 *
 * Plaintext credentials are never included in this model; use [McpServerRepository.getDecryptedAuthHeader]
 * when executing an authenticated request.
 */
data class McpServerConfig(
    val id: String,
    val name: String,
    val endpointUrl: String,
    val authType: McpAuthType,
    val authHeaderName: String,
    val hasCredential: Boolean,
    val enabled: Boolean = true,
    val createdAt: Long,
    val updatedAt: Long
)

/**
 * Input payload used to create or update a saved remote MCP server configuration.
 *
 * When updating an existing server (`id != null`), leaving [credential] as `null` preserves
 * any previously stored secret, whereas providing a blank string clears it.
 */
data class McpServerDraft(
    val id: String? = null,
    val name: String,
    val endpointUrl: String,
    val authType: McpAuthType = McpAuthType.NONE,
    val authHeaderName: String = "",
    val credential: String? = null,
    val enabled: Boolean = true
)
