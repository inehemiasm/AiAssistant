package com.neo.chevere.ui.settings.mcp

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.neo.chevere.R
import com.neo.chevere.domain.McpAuthType
import com.neo.chevere.ui.common.ChevereHaptic
import com.neo.chevere.ui.common.performChevereHaptic
import com.neo.chevere.ui.designsystem.HighTechAiTheme
import com.neo.chevere.ui.designsystem.Typography

/**
 * Settings sub-screen for managing saved remote MCP server configurations.
 */
@Composable
fun McpServersScreen(
    viewModel: McpServersViewModel = hiltViewModel(),
    onBackClick: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    McpServersContent(
        state = state,
        onIntent = viewModel::onIntent,
        onBackClick = onBackClick
    )
}

/**
 * Stateless presentation of the MCP server management screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpServersContent(
    state: McpServersState,
    onIntent: (McpServersIntent) -> Unit,
    onBackClick: () -> Unit
) {
    val hapticView = LocalView.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.statusMessage) {
        val message = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onIntent(McpServersIntent.DismissStatusMessage)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.mcp_servers_title),
                        style = Typography.titleLarge,
                        letterSpacing = 2.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        hapticView.performChevereHaptic(ChevereHaptic.Selection)
                        onBackClick()
                    }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                modifier = Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f))
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    hapticView.performChevereHaptic(ChevereHaptic.Selection)
                    onIntent(McpServersIntent.OpenAddDialog)
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = CircleShape,
                modifier = Modifier.padding(bottom = 16.dp, end = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = stringResource(R.string.mcp_add_server),
                    modifier = Modifier.size(24.dp)
                )
            }
        },
        containerColor = Color.Transparent
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding)
        ) {
            McpSecurityBanner(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when (val content = state.content) {
                    McpServersContentState.Loading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    }

                    McpServersContentState.Empty -> {
                        McpServersEmptyState(
                            onAddClick = {
                                hapticView.performChevereHaptic(ChevereHaptic.Selection)
                                onIntent(McpServersIntent.OpenAddDialog)
                            }
                        )
                    }

                    is McpServersContentState.Populated -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 20.dp,
                                end = 20.dp,
                                top = 8.dp,
                                bottom = 96.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(content.servers, key = { it.id }) { server ->
                                McpServerCard(
                                    server = server,
                                    onToggleEnabled = { enabled ->
                                        hapticView.performChevereHaptic(ChevereHaptic.Selection)
                                        onIntent(
                                            McpServersIntent.ToggleServerEnabled(
                                                serverId = server.id,
                                                enabled = enabled
                                            )
                                        )
                                    },
                                    onEdit = {
                                        hapticView.performChevereHaptic(ChevereHaptic.Selection)
                                        onIntent(McpServersIntent.OpenEditDialog(server))
                                    },
                                    onDelete = {
                                        hapticView.performChevereHaptic(ChevereHaptic.Warning)
                                        onIntent(McpServersIntent.RequestDeleteServer(server))
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        when (val editor = state.editor) {
            McpServerEditorState.Closed -> Unit
            is McpServerEditorState.Open -> {
                McpServerEditorDialog(
                    editor = editor,
                    onIntent = onIntent
                )
            }
        }

        state.deleteConfirmationTarget?.let { target ->
            McpServerDeleteDialog(
                target = target,
                onDismiss = {
                    hapticView.performChevereHaptic(ChevereHaptic.Selection)
                    onIntent(McpServersIntent.CancelDeleteServer)
                },
                onConfirm = {
                    hapticView.performChevereHaptic(ChevereHaptic.Warning)
                    onIntent(McpServersIntent.ConfirmDeleteServer)
                }
            )
        }
    }
}

@Composable
private fun McpSecurityBanner(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.65f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Security,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(R.string.mcp_security_banner),
                style = Typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        }
    }
}

@Composable
private fun McpServersEmptyState(onAddClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            modifier = Modifier.size(84.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
            contentColor = MaterialTheme.colorScheme.primary,
            shape = CircleShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.24f))
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.Hub,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp)
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        Text(
            text = stringResource(R.string.mcp_empty_title),
            style = Typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.mcp_empty_guidance),
            style = Typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(20.dp))

        Button(
            onClick = onAddClick,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            shape = RoundedCornerShape(12.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.mcp_add_server),
                style = Typography.labelLarge.copy(fontWeight = FontWeight.Bold)
            )
        }
    }
}

@Composable
private fun McpServerCard(
    server: McpServerUiModel,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val borderColor = if (server.enabled) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.14f)
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.55f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = server.name,
                        style = Typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = server.host,
                        style = Typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = server.endpointUrl,
                        style = Typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(Modifier.width(12.dp))

                Switch(
                    checked = server.enabled,
                    onCheckedChange = onToggleEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.primary,
                        checkedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f),
                        uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                McpAuthBadge(authType = server.authType)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onEdit) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = stringResource(R.string.mcp_edit_server),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = stringResource(R.string.mcp_delete_server),
                        tint = MaterialTheme.colorScheme.error.copy(alpha = 0.85f),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun McpAuthBadge(authType: McpAuthType) {
    val label = when (authType) {
        McpAuthType.NONE -> stringResource(R.string.mcp_auth_none_badge)
        McpAuthType.BEARER_TOKEN -> stringResource(R.string.mcp_auth_bearer_badge)
        McpAuthType.API_KEY_HEADER -> stringResource(R.string.mcp_auth_api_key_badge)
    }
    val containerColor = if (authType == McpAuthType.NONE) {
        MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f)
    } else {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    }
    val contentColor = if (authType == McpAuthType.NONE) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.primary
    }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(
            1.dp,
            contentColor.copy(alpha = 0.3f)
        )
    ) {
        Text(
            text = label,
            style = Typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = contentColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun McpServerEditorDialog(
    editor: McpServerEditorState.Open,
    onIntent: (McpServersIntent) -> Unit
) {
    val hapticView = LocalView.current
    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = MaterialTheme.colorScheme.primary,
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
        focusedLabelColor = MaterialTheme.colorScheme.primary
    )

    AlertDialog(
        onDismissRequest = {
            if (!editor.isSaving) {
                onIntent(McpServersIntent.DismissDialog)
            }
        },
        title = {
            Text(
                text = stringResource(
                    if (editor.editingId == null) R.string.mcp_add_server else R.string.mcp_edit_server
                ),
                style = Typography.titleMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                color = MaterialTheme.colorScheme.primary
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = editor.name,
                    onValueChange = { onIntent(McpServersIntent.UpdateName(it)) },
                    label = { Text(stringResource(R.string.mcp_name_label)) },
                    placeholder = { Text(stringResource(R.string.mcp_name_placeholder)) },
                    singleLine = true,
                    enabled = !editor.isSaving,
                    colors = textFieldColors,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = editor.endpointUrl,
                    onValueChange = { onIntent(McpServersIntent.UpdateEndpointUrl(it)) },
                    label = { Text(stringResource(R.string.mcp_endpoint_label)) },
                    placeholder = { Text(stringResource(R.string.mcp_endpoint_placeholder)) },
                    singleLine = true,
                    enabled = !editor.isSaving,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    colors = textFieldColors,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = stringResource(R.string.mcp_auth_type_label),
                    style = Typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    McpAuthType.entries.forEach { authType ->
                        val label = when (authType) {
                            McpAuthType.NONE -> stringResource(R.string.mcp_auth_none)
                            McpAuthType.BEARER_TOKEN -> stringResource(R.string.mcp_auth_bearer)
                            McpAuthType.API_KEY_HEADER -> stringResource(R.string.mcp_auth_api_key)
                        }
                        FilterChip(
                            selected = editor.authType == authType,
                            onClick = {
                                if (!editor.isSaving) {
                                    hapticView.performChevereHaptic(ChevereHaptic.Selection)
                                    onIntent(McpServersIntent.UpdateAuthType(authType))
                                }
                            },
                            label = { Text(label) },
                            enabled = !editor.isSaving,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                                selectedLabelColor = MaterialTheme.colorScheme.primary
                            )
                        )
                    }
                }

                if (editor.authType == McpAuthType.API_KEY_HEADER) {
                    OutlinedTextField(
                        value = editor.authHeaderName,
                        onValueChange = { onIntent(McpServersIntent.UpdateAuthHeaderName(it)) },
                        label = { Text(stringResource(R.string.mcp_auth_header_name_label)) },
                        singleLine = true,
                        enabled = !editor.isSaving,
                        colors = textFieldColors,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (editor.authType != McpAuthType.NONE) {
                    val secretLabel = when (editor.authType) {
                        McpAuthType.BEARER_TOKEN -> stringResource(R.string.mcp_bearer_token_label)
                        McpAuthType.API_KEY_HEADER -> stringResource(R.string.mcp_api_key_label)
                        McpAuthType.NONE -> ""
                    }
                    OutlinedTextField(
                        value = editor.credentialInput,
                        onValueChange = { onIntent(McpServersIntent.UpdateCredentialInput(it)) },
                        label = { Text(secretLabel) },
                        placeholder = if (editor.hasExistingCredential) {
                            { Text(stringResource(R.string.mcp_secret_saved_placeholder)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        enabled = !editor.isSaving,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        colors = textFieldColors,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                editor.errorMessage?.let { error ->
                    Text(
                        text = error,
                        style = Typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    hapticView.performChevereHaptic(ChevereHaptic.Action)
                    onIntent(McpServersIntent.SaveServer)
                },
                enabled = !editor.isSaving,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (editor.isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = stringResource(R.string.mcp_save),
                    style = Typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    hapticView.performChevereHaptic(ChevereHaptic.Selection)
                    onIntent(McpServersIntent.DismissDialog)
                },
                enabled = !editor.isSaving
            ) {
                Text(
                    text = stringResource(R.string.mcp_cancel),
                    color = MaterialTheme.colorScheme.primary,
                    style = Typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        shape = RoundedCornerShape(20.dp)
    )
}

@Composable
private fun McpServerDeleteDialog(
    target: McpServerUiModel,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.mcp_delete_dialog_title),
                style = Typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Text(
                text = stringResource(R.string.mcp_delete_dialog_message, target.name),
                style = Typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.mcp_delete_confirm),
                    style = Typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.mcp_cancel),
                    style = Typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        shape = RoundedCornerShape(20.dp)
    )
}

@Preview(showBackground = true)
@Composable
private fun McpServersPopulatedPreview() {
    HighTechAiTheme(darkTheme = true) {
        McpServersContent(
            state = McpServersState(
                content = McpServersContentState.Populated(
                    servers = listOf(
                        McpServerUiModel(
                            id = "1",
                            name = "GitHub MCP",
                            endpointUrl = "https://api.githubcopilot.com/mcp/",
                            host = "api.githubcopilot.com",
                            authType = McpAuthType.BEARER_TOKEN,
                            authHeaderName = "Authorization",
                            hasCredential = true,
                            enabled = true
                        ),
                        McpServerUiModel(
                            id = "2",
                            name = "Context7 Docs",
                            endpointUrl = "https://mcp.context7.com/mcp",
                            host = "mcp.context7.com",
                            authType = McpAuthType.API_KEY_HEADER,
                            authHeaderName = "X-API-Key",
                            hasCredential = true,
                            enabled = false
                        )
                    )
                )
            ),
            onIntent = {},
            onBackClick = {}
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun McpServersEmptyPreview() {
    HighTechAiTheme(darkTheme = true) {
        McpServersContent(
            state = McpServersState(content = McpServersContentState.Empty),
            onIntent = {},
            onBackClick = {}
        )
    }
}
