package com.neo.chevere.ui.settings.mcp

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.neo.chevere.domain.McpAuthType
import com.neo.chevere.domain.McpServerConfig
import com.neo.chevere.domain.McpServerDraft
import com.neo.chevere.domain.McpServerRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel for managing saved remote MCP servers and their encrypted credentials.
 */
@HiltViewModel
class McpServersViewModel @Inject constructor(
    private val repository: McpServerRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(McpServersState())
    val uiState: StateFlow<McpServersState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.observeServers().collect { servers ->
                val uiModels = servers.map { it.toUiModel() }
                _uiState.update { state ->
                    state.copy(
                        content = if (uiModels.isEmpty()) {
                            McpServersContentState.Empty
                        } else {
                            McpServersContentState.Populated(uiModels)
                        }
                    )
                }
            }
        }
    }

    /** Processes an [McpServersIntent] emitted by the UI. */
    fun onIntent(intent: McpServersIntent) {
        when (intent) {
            McpServersIntent.OpenAddDialog -> {
                _uiState.update { it.copy(editor = McpServerEditorState.Open()) }
            }

            is McpServersIntent.OpenEditDialog -> {
                _uiState.update {
                    it.copy(
                        editor = McpServerEditorState.Open(
                            editingId = intent.server.id,
                            name = intent.server.name,
                            endpointUrl = intent.server.endpointUrl,
                            authType = intent.server.authType,
                            authHeaderName = intent.server.authHeaderName.ifBlank { DEFAULT_API_KEY_HEADER },
                            credentialInput = "",
                            hasExistingCredential = intent.server.hasCredential
                        )
                    )
                }
            }

            McpServersIntent.DismissDialog -> {
                _uiState.update { it.copy(editor = McpServerEditorState.Closed) }
            }

            is McpServersIntent.UpdateName -> {
                updateOpenEditor { it.copy(name = intent.value) }
            }

            is McpServersIntent.UpdateEndpointUrl -> {
                updateOpenEditor { it.copy(endpointUrl = intent.value) }
            }

            is McpServersIntent.UpdateAuthType -> {
                updateOpenEditor { editor ->
                    val headerName = if (
                        intent.authType == McpAuthType.API_KEY_HEADER &&
                        editor.authHeaderName.isBlank()
                    ) {
                        DEFAULT_API_KEY_HEADER
                    } else {
                        editor.authHeaderName
                    }
                    editor.copy(
                        authType = intent.authType,
                        authHeaderName = headerName
                    )
                }
            }

            is McpServersIntent.UpdateAuthHeaderName -> {
                updateOpenEditor { it.copy(authHeaderName = intent.value) }
            }

            is McpServersIntent.UpdateCredentialInput -> {
                updateOpenEditor { it.copy(credentialInput = intent.value) }
            }

            McpServersIntent.SaveServer -> saveCurrentDraft()

            is McpServersIntent.ToggleServerEnabled -> {
                viewModelScope.launch {
                    repository.setServerEnabled(intent.serverId, intent.enabled)
                        .onFailure { throwable ->
                            _uiState.update {
                                it.copy(
                                    statusMessage = throwable.message ?: "Could not update MCP server."
                                )
                            }
                        }
                }
            }

            is McpServersIntent.RequestDeleteServer -> {
                _uiState.update { it.copy(deleteConfirmationTarget = intent.server) }
            }

            McpServersIntent.CancelDeleteServer -> {
                _uiState.update { it.copy(deleteConfirmationTarget = null) }
            }

            McpServersIntent.ConfirmDeleteServer -> confirmDeleteTarget()

            McpServersIntent.DismissStatusMessage -> {
                _uiState.update { it.copy(statusMessage = null) }
            }
        }
    }

    private fun saveCurrentDraft() {
        val currentState = _uiState.value
        val editor = currentState.editor as? McpServerEditorState.Open ?: return
        if (editor.isSaving) return

        val existingEnabled = (currentState.content as? McpServersContentState.Populated)
            ?.servers
            ?.firstOrNull { it.id == editor.editingId }
            ?.enabled
            ?: true

        val credential = if (
            editor.editingId != null &&
            editor.credentialInput.isBlank() &&
            editor.hasExistingCredential
        ) {
            null
        } else {
            editor.credentialInput
        }

        val draft = McpServerDraft(
            id = editor.editingId,
            name = editor.name,
            endpointUrl = editor.endpointUrl,
            authType = editor.authType,
            authHeaderName = if (editor.authType == McpAuthType.API_KEY_HEADER) {
                editor.authHeaderName
            } else {
                ""
            },
            credential = credential,
            enabled = existingEnabled
        )

        _uiState.update { state ->
            val openEditor = state.editor as? McpServerEditorState.Open ?: return@update state
            state.copy(editor = openEditor.copy(isSaving = true, errorMessage = null))
        }

        viewModelScope.launch {
            repository.saveServer(draft)
                .onSuccess { saved ->
                    val status = if (editor.editingId != null) {
                        "Updated ${saved.name}"
                    } else {
                        "Saved ${saved.name}"
                    }
                    _uiState.update {
                        it.copy(
                            editor = McpServerEditorState.Closed,
                            statusMessage = status
                        )
                    }
                }
                .onFailure { throwable ->
                    _uiState.update { state ->
                        val openEditor = state.editor as? McpServerEditorState.Open
                            ?: return@update state
                        state.copy(
                            editor = openEditor.copy(
                                isSaving = false,
                                errorMessage = throwable.message ?: "Could not save MCP server."
                            )
                        )
                    }
                }
        }
    }

    private fun confirmDeleteTarget() {
        val target = _uiState.value.deleteConfirmationTarget ?: return
        _uiState.update { it.copy(deleteConfirmationTarget = null) }

        viewModelScope.launch {
            repository.deleteServer(target.id)
                .onSuccess {
                    _uiState.update {
                        it.copy(statusMessage = "Deleted ${target.name}")
                    }
                }
                .onFailure { throwable ->
                    _uiState.update {
                        it.copy(
                            statusMessage = throwable.message ?: "Could not delete MCP server."
                        )
                    }
                }
        }
    }

    private inline fun updateOpenEditor(
        transform: (McpServerEditorState.Open) -> McpServerEditorState.Open
    ) {
        _uiState.update { state ->
            val current = state.editor as? McpServerEditorState.Open ?: return@update state
            state.copy(editor = transform(current).copy(errorMessage = null))
        }
    }

    private fun McpServerConfig.toUiModel(): McpServerUiModel {
        val host = endpointUrl.substringAfter("://").substringBefore("/").ifBlank { endpointUrl }
        return McpServerUiModel(
            id = id,
            name = name,
            endpointUrl = endpointUrl,
            host = host,
            authType = authType,
            authHeaderName = authHeaderName,
            hasCredential = hasCredential,
            enabled = enabled
        )
    }

    private companion object {
        const val DEFAULT_API_KEY_HEADER = "X-API-Key"
    }
}
