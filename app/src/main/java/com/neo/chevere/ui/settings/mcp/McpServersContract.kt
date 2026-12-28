package com.neo.chevere.ui.settings.mcp

import com.neo.chevere.domain.McpAuthType

/**
 * UI representation of a saved remote MCP server configuration.
 *
 * Plaintext credentials are never held in UI models.
 */
data class McpServerUiModel(
    val id: String,
    val name: String,
    val endpointUrl: String,
    val host: String,
    val authType: McpAuthType,
    val authHeaderName: String,
    val hasCredential: Boolean,
    val enabled: Boolean
)

/**
 * Content state for the saved MCP servers list screen.
 */
sealed interface McpServersContentState {
    /** Initial database load is in progress. */
    data object Loading : McpServersContentState

    /** No MCP servers have been configured yet. */
    data object Empty : McpServersContentState

    /** At least one saved MCP server is available to display. */
    data class Populated(val servers: List<McpServerUiModel>) : McpServersContentState
}

/**
 * Modal editor state for adding or updating a remote MCP server.
 */
sealed interface McpServerEditorState {
    /** Editor dialog is dismissed. */
    data object Closed : McpServerEditorState

    /** Editor dialog is open for creating (`editingId == null`) or editing a server. */
    data class Open(
        val editingId: String? = null,
        val name: String = "",
        val endpointUrl: String = "",
        val authType: McpAuthType = McpAuthType.NONE,
        val authHeaderName: String = "X-API-Key",
        val credentialInput: String = "",
        val hasExistingCredential: Boolean = false,
        val errorMessage: String? = null,
        val isSaving: Boolean = false
    ) : McpServerEditorState
}

/**
 * Root MVI state for [McpServersScreen].
 */
data class McpServersState(
    val content: McpServersContentState = McpServersContentState.Loading,
    val editor: McpServerEditorState = McpServerEditorState.Closed,
    val deleteConfirmationTarget: McpServerUiModel? = null,
    val statusMessage: String? = null
)

/**
 * User actions dispatched from [McpServersScreen] to [McpServersViewModel].
 */
sealed interface McpServersIntent {
    /** Opens the modal dialog to add a new MCP server. */
    data object OpenAddDialog : McpServersIntent

    /** Opens the modal dialog prefilled for editing [server]. */
    data class OpenEditDialog(val server: McpServerUiModel) : McpServersIntent

    /** Closes the add/edit dialog without saving changes. */
    data object DismissDialog : McpServersIntent

    /** Updates the server display name in the open editor. */
    data class UpdateName(val value: String) : McpServersIntent

    /** Updates the HTTPS endpoint URL in the open editor. */
    data class UpdateEndpointUrl(val value: String) : McpServersIntent

    /** Updates the selected [McpAuthType] in the open editor. */
    data class UpdateAuthType(val authType: McpAuthType) : McpServersIntent

    /** Updates the custom API key header name in the open editor. */
    data class UpdateAuthHeaderName(val value: String) : McpServersIntent

    /** Updates the secret token/key draft input in the open editor. */
    data class UpdateCredentialInput(val value: String) : McpServersIntent

    /** Validates and persists the open server draft via [com.neo.chevere.domain.McpServerRepository]. */
    data object SaveServer : McpServersIntent

    /** Enables or disables a saved MCP server. */
    data class ToggleServerEnabled(val serverId: String, val enabled: Boolean) : McpServersIntent

    /** Requests confirmation before deleting [server] and its stored credentials. */
    data class RequestDeleteServer(val server: McpServerUiModel) : McpServersIntent

    /** Cancels the pending delete confirmation dialog. */
    data object CancelDeleteServer : McpServersIntent

    /** Confirms permanent deletion of the pending target server. */
    data object ConfirmDeleteServer : McpServersIntent

    /** Clears the active status snackbar message after display. */
    data object DismissStatusMessage : McpServersIntent
}
