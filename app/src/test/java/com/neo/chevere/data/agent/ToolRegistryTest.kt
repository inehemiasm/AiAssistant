package com.neo.chevere.data.agent

import android.content.Context
import com.neo.chevere.core.Constants
import com.neo.chevere.data.PreferenceManager
import com.neo.chevere.data.agent.actions.AndroidAppActionExecutor
import com.neo.chevere.data.agent.tools.AlarmTimerTool
import com.neo.chevere.data.agent.tools.AnalyzeImageTool
import com.neo.chevere.data.agent.tools.CopyToClipboardTool
import com.neo.chevere.data.agent.tools.CreateCalendarEventTool
import com.neo.chevere.data.agent.tools.DeviceControlTool
import com.neo.chevere.data.agent.tools.DraftEmailTool
import com.neo.chevere.data.agent.tools.GetActiveModelTool
import com.neo.chevere.data.agent.tools.GetAppCapabilitiesTool
import com.neo.chevere.data.agent.tools.GetModelDetailsTool
import com.neo.chevere.data.agent.tools.ImageGenerationTool
import com.neo.chevere.data.agent.tools.LaunchAppTool
import com.neo.chevere.data.agent.tools.ListAppsTool
import com.neo.chevere.data.agent.tools.ListModelsTool
import com.neo.chevere.data.agent.tools.LocalDocumentRagTool
import com.neo.chevere.data.agent.tools.McpTool
import com.neo.chevere.data.agent.tools.OpenAppTool
import com.neo.chevere.data.agent.tools.OpenDeepLinkTool
import com.neo.chevere.data.agent.tools.OpenMapsTool
import com.neo.chevere.data.agent.tools.OpenUrlTool
import com.neo.chevere.data.agent.tools.QueryCalendarTool
import com.neo.chevere.data.agent.tools.ReadLocalFileTool
import com.neo.chevere.data.agent.tools.RecommendModelTool
import com.neo.chevere.data.agent.tools.RuntimeStatusTool
import com.neo.chevere.data.agent.tools.SearchAppsTool
import com.neo.chevere.data.agent.tools.SearchContactsTool
import com.neo.chevere.data.agent.tools.SensorsTool
import com.neo.chevere.data.agent.tools.SelectModelTool
import com.neo.chevere.data.agent.tools.ShareTextTool
import com.neo.chevere.data.agent.tools.SummarizeTextTool
import com.neo.chevere.data.agent.tools.TaskRegistryTool
import com.neo.chevere.data.agent.tools.WeatherTool
import com.neo.chevere.data.chat.RoutingCategory
import com.neo.chevere.data.datasource.local.DocumentChunkDao
import com.neo.chevere.data.datasource.local.SearchCacheDao
import com.neo.chevere.domain.TaskRepository
import com.neo.chevere.data.inference.ImageGenerationManager
import com.neo.chevere.data.inference.InferenceManager
import com.neo.chevere.domain.InstalledModelRegistry
import io.ktor.client.HttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock

class ToolRegistryTest {

    @Test fun noChatCategoryAllowsTheDisabledInvoiceTool() {
        val registry = ToolRegistry(emptySet())
        RoutingCategory.entries.forEach { category ->
            assertTrue("Invoice writes must stay disabled for $category", "invoice_registry" !in registry.allowedToolNames(category))
        }
    }

    private lateinit var mockContext: Context
    private lateinit var mockHttpClient: HttpClient
    private lateinit var mockPreferenceManager: PreferenceManager
    private lateinit var mockInstalledModelRegistry: InstalledModelRegistry
    private lateinit var mockImageGenerationManager: ImageGenerationManager
    private lateinit var mockAppActionExecutor: AndroidAppActionExecutor
    private lateinit var mockSearchCacheDao: SearchCacheDao
    private lateinit var mockTaskRepository: TaskRepository
    private lateinit var mockDocumentChunkDao: DocumentChunkDao
    private lateinit var mockInferenceManager: InferenceManager

    private lateinit var productionTools: Set<AgentTool>

    @Before
    fun setup() {
        mockContext = mock()
        mockHttpClient = mock()
        mockPreferenceManager = mock()
        mockInstalledModelRegistry = mock()
        mockImageGenerationManager = mock()
        mockAppActionExecutor = mock()
        mockSearchCacheDao = mock()
        mockTaskRepository = mock()
        mockDocumentChunkDao = mock()
        mockInferenceManager = mock()

        // Recreate all tools defined in AgentModule (and any other files in the codebase)
        productionTools = setOf(
            SummarizeTextTool(),
            WeatherTool(mockHttpClient, mockPreferenceManager, mock(), mockContext),
            ListModelsTool(mockInstalledModelRegistry, mockPreferenceManager),
            GetActiveModelTool(mockInstalledModelRegistry, mockPreferenceManager),
            GetModelDetailsTool(mockInstalledModelRegistry, mockPreferenceManager),
            SelectModelTool(mockPreferenceManager, mockInstalledModelRegistry),
            RecommendModelTool(mockInstalledModelRegistry),
            ImageGenerationTool(mockImageGenerationManager, mockPreferenceManager),
            RuntimeStatusTool(mockPreferenceManager),
            CopyToClipboardTool(mockAppActionExecutor),
            ShareTextTool(mockAppActionExecutor),
            OpenUrlTool(mockAppActionExecutor),
            OpenMapsTool(mockAppActionExecutor),
            DraftEmailTool(mockAppActionExecutor),
            SearchContactsTool(mockContext),
            SensorsTool(mockContext, mock()),
            ReadLocalFileTool(mockContext),
            DeviceControlTool(mockAppActionExecutor, mockContext),
            CreateCalendarEventTool(mockAppActionExecutor),
            SearchAppsTool(mockAppActionExecutor),
            ListAppsTool(mockAppActionExecutor),
            LaunchAppTool(mockAppActionExecutor),
            OpenAppTool(mockAppActionExecutor),
            OpenDeepLinkTool(mockAppActionExecutor),
            GetAppCapabilitiesTool(mockAppActionExecutor),
            TaskRegistryTool(mockTaskRepository, mockContext),
            LocalDocumentRagTool(mockContext, mockDocumentChunkDao),
            QueryCalendarTool(mockContext),
            AlarmTimerTool(mockAppActionExecutor, mockContext),
            AnalyzeImageTool(mockInferenceManager),
            McpTool(mockContext)
        )
    }

    @Test
    fun getTool_webSearchIsUnavailable() {
        val registry = ToolRegistry(productionTools)
        val tool = registry.getTool("web_search")
        assertNull(tool)
    }

    @Test
    fun getTool_returnsNullIfNotFound() {
        val registry = ToolRegistry(productionTools)
        val tool = registry.getTool("non_existent_tool_12345")
        assertNull(tool)
    }

    @Test
    fun validateProductionTools_noDuplicateNames() {
        val names = productionTools.map { it.name }
        val duplicates = names.groupBy { it }.filter { it.value.size > 1 }.keys
        assertTrue(
            "Found duplicate tool names: $duplicates",
            duplicates.isEmpty()
        )
    }

    @Test
    fun validateProductionTools_namingConventions() {
        val nameRegex = Regex("^[a-zA-Z0-9_]+$")
        productionTools.forEach { tool ->
            assertTrue(
                "Tool name '${tool.name}' must contain only letters, numbers, and underscores",
                nameRegex.matches(tool.name)
            )
        }
    }

    @Test
    fun validateProductionTools_metadataIsNonBlank() {
        productionTools.forEach { tool ->
            assertTrue(
                "Tool '${tool.name}' description must not be blank",
                tool.description.isNotBlank()
            )
            assertTrue(
                "Tool '${tool.name}' input schema must not be blank",
                tool.inputSchema.isNotBlank()
            )
        }
    }

    @Test
    fun systemPrompt_containsAllToolsWithConciseDescriptions() {
        val registry = ToolRegistry(productionTools)
        val systemPrompt = registry.getToolsSystemPrompt()

        productionTools.forEach { tool ->
            assertTrue(
                "System prompt must contain tool name '${tool.name}'",
                systemPrompt.contains(tool.name)
            )
            val descriptionStart = tool.description.lineSequence()
                .map { it.trim() }
                .first { it.isNotEmpty() }
                .take(30)
            assertTrue(
                "System prompt must contain concise description of '${tool.name}'",
                systemPrompt.contains(descriptionStart)
            )
        }
        assertTrue(
            "System prompt should stay compact enough for small on-device context windows",
            systemPrompt.length < 14_000
        )
    }

    @Test
    fun categoryPrompt_forLiveInformation_excludesSensorContext() {
        val registry = ToolRegistry(productionTools)
        val systemPrompt = registry.getToolsSystemPrompt(RoutingCategory.LIVE_INFORMATION)

        assertTrue(systemPrompt.contains("get_weather"))
        assertTrue(!systemPrompt.contains("web_search"))
        assertTrue(!systemPrompt.contains("read_sensors"))
        assertTrue(!systemPrompt.contains("sensor-radar"))
    }

    @Test
    fun categoryPrompt_forSensors_includesOnlySensorTools() {
        val registry = ToolRegistry(productionTools)
        val systemPrompt = registry.getToolsSystemPrompt(RoutingCategory.SENSORS)

        assertTrue(systemPrompt.contains("read_sensors"))
        assertTrue(systemPrompt.contains("perform_app_action"))
        assertTrue(systemPrompt.contains("sensor-radar"))
        assertTrue(!systemPrompt.contains("get_weather"))
        assertTrue(!systemPrompt.contains("generate_image"))
    }
    @Test fun executionPolicyMatchesPromptCategories() {
        val registry = ToolRegistry(productionTools)
        assertEquals(setOf("get_weather"), registry.allowedToolNames(RoutingCategory.LIVE_INFORMATION))
        assertTrue(registry.allowedToolNames(RoutingCategory.DIRECT_CHAT).isEmpty())
        assertEquals(setOf("mcp"), registry.allowedToolNames(RoutingCategory.MCP))
    }

    @Test
    fun allowedToolNames_multiCategoryCombinesToolsAndExcludesInvoices() {
        val registry = ToolRegistry(productionTools)
        val allowed = registry.allowedToolNames(
            setOf(RoutingCategory.LIVE_INFORMATION, RoutingCategory.TASK_REGISTRY)
        )
        assertTrue("get_weather" in allowed)
        assertTrue("task_registry" in allowed)
        assertTrue("extract_tasks" in allowed)
        assertTrue("invoice_registry" !in allowed)
    }

    @Test
    fun systemPrompt_withSavedMcpServers_advertisesNamesWithoutSecrets() {
        val registry = ToolRegistry(productionTools)
        val savedServers = listOf(
            com.neo.chevere.domain.McpServerConfig(
                id = "srv-1",
                name = "GitHub",
                endpointUrl = "https://api.githubcopilot.com/mcp/",
                authType = com.neo.chevere.domain.McpAuthType.BEARER_TOKEN,
                authHeaderName = "Authorization",
                hasCredential = true,
                enabled = true,
                createdAt = 1L,
                updatedAt = 1L
            )
        )

        val singleCategoryPrompt = registry.getToolsSystemPrompt(setOf(RoutingCategory.MCP), savedServers)
        assertTrue(singleCategoryPrompt.contains("Saved MCP servers (pass server=<name>):"))
        assertTrue(singleCategoryPrompt.contains("GitHub (api.githubcopilot.com, auth=BEARER_TOKEN)"))
        assertTrue(!singleCategoryPrompt.contains("This request spans multiple tool categories"))

        val multiCategoryPrompt = registry.getToolsSystemPrompt(
            setOf(RoutingCategory.LIVE_INFORMATION, RoutingCategory.TASK_REGISTRY),
            savedServers
        )
        assertTrue(multiCategoryPrompt.contains("get_weather"))
        assertTrue(multiCategoryPrompt.contains("task_registry"))
        assertTrue(multiCategoryPrompt.contains("This request spans multiple tool categories"))
        assertTrue(!multiCategoryPrompt.contains("GitHub"))
    }

}
