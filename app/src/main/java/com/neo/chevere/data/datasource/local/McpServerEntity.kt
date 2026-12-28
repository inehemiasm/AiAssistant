package com.neo.chevere.data.datasource.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Room persistence entity for saved remote MCP server metadata.
 *
 * Credentials are stored separately in [com.neo.chevere.data.mcp.McpCredentialStore] and never in Room.
 */
@Entity(tableName = "mcp_servers")
data class McpServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val endpointUrl: String,
    val authType: String,
    val authHeaderName: String,
    val hasCredential: Boolean,
    val enabled: Boolean,
    val createdAt: Long,
    val updatedAt: Long
)
