package com.neo.chevere.data.agent

import com.neo.chevere.core.Constants
import com.neo.chevere.data.inference.InferenceManager
import com.neo.chevere.domain.InferenceRequest
import com.neo.chevere.domain.InferenceResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class AgentOrchestratorTest {
    @Test fun documentRouteRetrievesOnceAndUsesAnAnswerOnlyModelPass() = runTest {
        val evidence = com.neo.chevere.domain.DocumentEvidence.Matches(listOf(com.neo.chevere.domain.DocumentExcerpt("policy.txt", 0, "Warranty: 41 days")))
        val tool = mock<AgentTool> { on { name } doReturn "document_rag" }
        whenever(tool.execute(any())).doReturn(ToolResult.Success("Source: policy.txt. Warranty: 41 days", evidence))
        whenever(mockToolRegistry.getTool("document_rag")).doReturn(tool)
        whenever(mockInferenceManager.generateStream(any())).doAnswer { invocation ->
            val prompt = (invocation.arguments[0] as InferenceRequest).prompt
            assertTrue(prompt.contains("Do not request or call any tools"))
            assertTrue(prompt.contains("Warranty: 41 days"))
            flowOf(InferenceResult.Success("41 days"))
        }
        assertEquals("41 days", orchestrator.processUserRequest("/docs warranty", routingCategory = com.neo.chevere.data.chat.RoutingCategory.DOCUMENTS).getOrNull())
        org.mockito.kotlin.verify(tool, org.mockito.kotlin.times(1)).execute(any())
        org.mockito.kotlin.verify(mockInferenceManager, org.mockito.kotlin.times(1)).generateStream(any())
        assertTrue(orchestrator.agentState.value is AgentState.Completed)
    }
    @Test fun noMatchingDocumentsProducesAnExplicitOutcomeWithoutInventingAnAnswer() = runTest {
        val evidence = com.neo.chevere.domain.DocumentEvidence.NoMatches
        val documentTool = mock<AgentTool> { on { name } doReturn "document_rag" }
        whenever(documentTool.execute(any())).doReturn(ToolResult.Success("No matches", evidence))
        whenever(mockToolRegistry.getTool("document_rag")).doReturn(documentTool)
        whenever(mockInferenceManager.generateStream(any())).doReturn(flowOf(InferenceResult.Success("[TOOL_CALL: document_rag, action=search, query=quasar]")))
        val result = orchestrator.processUserRequest("Search my documents for quasar")
        assertTrue(result.isSuccess)
        assertEquals(evidence, orchestrator.documentEvidence)
        org.mockito.kotlin.verify(mockInferenceManager, org.mockito.kotlin.times(1)).generateStream(any())
    }

    private lateinit var mockInferenceManager: InferenceManager
    private lateinit var mockToolRegistry: ToolRegistry
    private val parser = ToolCallParser()
    private lateinit var orchestrator: AgentOrchestrator

    private lateinit var mockWeatherTool: AgentTool
    private lateinit var mockConfirmationTool: AgentTool

    @Before
    fun setup() {
        mockInferenceManager = mock()
        mockToolRegistry = mock()
        orchestrator = AgentOrchestrator(mockInferenceManager, mockToolRegistry, parser, org.robolectric.RuntimeEnvironment.getApplication())

        mockWeatherTool = mock {
            on { name } doReturn "get_weather"
            on { description } doReturn "Gets weather for a location"
            on { inputSchema } doReturn "location: string"
        }

        mockConfirmationTool = mock {
            on { name } doReturn "delete_file"
            on { description } doReturn "Deletes a file"
            on { inputSchema } doReturn "path: string"
        }

        whenever(mockToolRegistry.getToolsSystemPrompt(null)).doReturn("Mock System Prompt")
        whenever(mockToolRegistry.getTool("get_weather")).doReturn(mockWeatherTool)
        whenever(mockToolRegistry.getTool("delete_file")).doReturn(mockConfirmationTool)
    }

    @Test fun multiStepRetainsGoalPolicyAndBoundedObservations() = runTest {
        val goal = "Check Austin weather then check Boston weather and compare"
        var pass = 0
        whenever(mockWeatherTool.execute(any())).doReturn(ToolResult.Success("Sunny " + "x".repeat(20000)))
        whenever(mockInferenceManager.generateStream(any())).doAnswer { invocation ->
            val prompt = (invocation.arguments[0] as InferenceRequest).prompt
            assertTrue(com.neo.chevere.data.context.PromptBudget.estimateTokens(prompt) <= com.neo.chevere.data.context.PromptBudget.inputLimit("", false))
            assertTrue(prompt.contains(goal))
            assertTrue(prompt.contains("Mock System Prompt"))
            pass++
            if (pass > 1) assertTrue(prompt.contains("OBSERVATION from get_weather"))
            flowOf(InferenceResult.Success(when (pass) {
                1 -> "[TOOL_CALL: get_weather, location=Austin]"
                2 -> "[TOOL_CALL: get_weather, location=Boston]"
                else -> "Both cities have sunny weather."
            }))
        }
        assertEquals("Both cities have sunny weather.", orchestrator.processUserRequest(goal).getOrNull())
        org.mockito.kotlin.verify(mockWeatherTool, org.mockito.kotlin.times(2)).execute(any())
    }

    @Test fun registeredButUnadvertisedToolIsRejected() = runTest {
        val category = com.neo.chevere.data.chat.RoutingCategory.LIVE_INFORMATION
        whenever(mockToolRegistry.allowedToolNames(category)).thenReturn(setOf("get_weather"))
        whenever(mockToolRegistry.getToolsSystemPrompt(category)).thenReturn("Weather tools only")
        var pass = 0
        whenever(mockInferenceManager.generateStream(any())).doAnswer {
            flowOf(InferenceResult.Success(if (++pass == 1) "[TOOL_CALL: delete_file, path=file.txt]" else "That action is unavailable for this request."))
        }
        orchestrator.processUserRequest("Weather in Austin", routingCategory = category)
        org.mockito.kotlin.verify(mockConfirmationTool, org.mockito.kotlin.never()).execute(any())
        assertTrue(orchestrator.agentState.value.steps.single().result is ToolResult.Error)
    }

    @Test fun confirmedCallbackPropagatesCancellation() = runTest {
        whenever(mockConfirmationTool.execute(any())).thenReturn(ToolResult.NeedsConfirmation("Proceed?") {
            throw kotlinx.coroutines.CancellationException("stopped")
        })
        whenever(mockInferenceManager.generateStream(any())).thenReturn(flowOf(InferenceResult.Success("[TOOL_CALL: delete_file, path=file.txt]")))
        orchestrator.processUserRequest("Delete file")
        var canceled = false
        try { orchestrator.confirmAction() } catch (_: kotlinx.coroutines.CancellationException) { canceled = true }
        assertTrue(canceled)
    }

    @Test
    fun taskChecklist_returnsToolPayloadWithoutAnotherModelPass() = runTest {
        val payload = com.neo.chevere.data.agent.ui.AgentUiEnvelope.checklist("Tasks", listOf(7))
        val taskTool = mock<AgentTool> { on { name } doReturn "task_registry" }
        whenever(mockToolRegistry.getTool("task_registry")).doReturn(taskTool)
        whenever(taskTool.execute(any())).doReturn(ToolResult.Success(payload))
        whenever(mockInferenceManager.generateStream(any())).doReturn(
            flowOf(InferenceResult.Success("[TOOL_CALL: task_registry, action=\"list\"]")))
        assertEquals(payload, orchestrator.processUserRequest("List my tasks").getOrNull())
        org.mockito.kotlin.verify(mockInferenceManager, org.mockito.kotlin.times(1)).generateStream(any())
        assertTrue(orchestrator.agentState.value is AgentState.Completed)
        val observation = orchestrator.agentState.value.steps.single().result as ToolResult.Success
        assertEquals("Tasks", observation.data)
    }

    @Test
    fun locationPermissionResultPropagatesForChatPermissionDialog() = runTest {
        whenever(mockWeatherTool.execute(any())).doReturn(ToolResult.Error("LOCATION_PERMISSION_REQUIRED"))
        whenever(mockInferenceManager.generateStream(any())).doReturn(
            flowOf(InferenceResult.Success("[TOOL_CALL: get_weather, location=current]"))
        )
        val result = orchestrator.processUserRequest("How is the weather here?")
        assertTrue(result.exceptionOrNull() is com.neo.chevere.domain.LocationPermissionException)
    }

    @Test
    fun processUserRequest_successFlow() = runTest {
        // Mock Tool Execution
        whenever(mockWeatherTool.execute(any())).doAnswer { invocation ->
            val args = invocation.arguments[0] as Map<*, *>
            assertEquals("Austin", args["location"])
            ToolResult.Success("75 degrees, Sunny")
        }

        // Mock Inference Manager responses depending on the input prompt
        whenever(mockInferenceManager.generateStream(any())).doAnswer { invocation ->
            val request = invocation.arguments[0] as InferenceRequest
            val prompt = request.prompt
            if (prompt.contains("OBSERVATION from get_weather")) {
                // Second turn: Model returns final answer
                flowOf(InferenceResult.Success("The weather in Austin is sunny and 75 degrees."))
            } else {
                // First turn: Model returns tool call
                flowOf(InferenceResult.Success("[TOOL_CALL: get_weather, location=\"Austin\"]"))
            }
        }

        val result = orchestrator.processUserRequest("How is the weather in Austin?")

        assertTrue(result.isSuccess)
        assertEquals("The weather in Austin is sunny and 75 degrees.", result.getOrNull())
    }

    @Test
    fun processUserRequest_errorPropagation() = runTest {
        // Mock Tool Execution failing
        whenever(mockWeatherTool.execute(any())).doReturn(ToolResult.Error("API Limit Reached"))

        // Mock Inference Manager responses
        whenever(mockInferenceManager.generateStream(any())).doAnswer { invocation ->
            val request = invocation.arguments[0] as InferenceRequest
            val prompt = request.prompt
            if (prompt.contains("TOOL_ERROR from get_weather")) {
                flowOf(InferenceResult.Success("I could not fetch the weather because the API limit was reached."))
            } else {
                flowOf(InferenceResult.Success("[TOOL_CALL: get_weather, location=\"Austin\"]"))
            }
        }

        val result = orchestrator.processUserRequest("How is the weather in Austin?")

        assertTrue(result.isSuccess)
        assertEquals(
            "I could not fetch the weather because the API limit was reached.",
            result.getOrNull()
        )
    }

    @Test
    fun processUserRequest_maxToolCallLimitPreventsInfiniteLoop() = runTest {
        // Mock Inference Manager always returning a tool call to simulate an infinite loop
        whenever(mockInferenceManager.generateStream(any())).doReturn(
            flowOf(InferenceResult.Success("[TOOL_CALL: get_weather, location=\"Austin\"]"))
        )
        whenever(mockWeatherTool.execute(any())).doReturn(
            ToolResult.Success("75 degrees")
        )

        val result = orchestrator.processUserRequest("How is the weather?")

        assertTrue(result.isSuccess)
        // Fallback summary is used when loop ends
        assertTrue(result.getOrThrow().contains("full request may be incomplete"))
        assertTrue(orchestrator.agentState.value is AgentState.Incomplete)
    }

    @Test
    fun processUserRequest_trimsLongContextBeforeInference() = runTest {
        val longContext = "older context ".repeat(2_000)
        whenever(mockInferenceManager.generateStream(any())).doAnswer { invocation ->
            val request = invocation.arguments[0] as InferenceRequest
            assertTrue(com.neo.chevere.data.context.PromptBudget.estimateTokens(request.prompt) <= com.neo.chevere.data.context.PromptBudget.inputLimit("", false))
            assertTrue(request.prompt.contains("Mock System Prompt"))
            assertTrue(request.prompt.contains("How is the weather today?"))
            flowOf(InferenceResult.Success("It looks sunny."))
        }

        val result = orchestrator.processUserRequest(
            prompt = "How is the weather today?",
            conversationContext = longContext
        )

        assertTrue(result.isSuccess)
        assertEquals("It looks sunny.", result.getOrNull())
    }

    @Test
    fun processUserRequest_confirmationFlow_cancel() = runTest {
        // Mock Tool Execution requiring confirmation
        var confirmCalled = false
        val needsConfirmationResult = ToolResult.NeedsConfirmation(
            message = "Are you sure you want to delete file.txt?"
        ) {
            confirmCalled = true
            ToolResult.Success("File deleted")
        }
        whenever(mockConfirmationTool.execute(any())).doReturn(needsConfirmationResult)

        // Mock Inference Manager returns tool call
        whenever(mockInferenceManager.generateStream(any())).doAnswer {
            flowOf(InferenceResult.Success("[TOOL_CALL: delete_file, path=\"file.txt\"]"))
        }

        val initialResult = orchestrator.processUserRequest("Delete my file")
        assertTrue(initialResult.isSuccess)
        assertEquals(
            "I need your confirmation to proceed with delete_file: Are you sure you want to delete file.txt?",
            initialResult.getOrNull()
        )
        assertTrue(orchestrator.agentState.value is AgentState.WaitingForConfirmation)

        // User cancels confirmation
        whenever(mockInferenceManager.generateStream(any())).doAnswer { invocation ->
            val request = invocation.arguments[0] as InferenceRequest
            if (request.prompt.contains("User canceled the action")) {
                flowOf(InferenceResult.Success("Deletion canceled by user request."))
            } else {
                flowOf(InferenceResult.Failure("Should not reach here"))
            }
        }

        val cancelResult = orchestrator.cancelAction()
        assertTrue(cancelResult.isSuccess)
        assertEquals("Action canceled. No pending action was executed.", cancelResult.getOrNull())
        org.mockito.kotlin.verify(mockInferenceManager, org.mockito.kotlin.times(1)).generateStream(any())
        assertTrue(!confirmCalled)
    }

    @Test
    fun processUserRequest_confirmationFlow_confirm() = runTest {
        // Mock Tool Execution requiring confirmation
        var confirmCalled = false
        val needsConfirmationResult = ToolResult.NeedsConfirmation(
            message = "Are you sure you want to delete file.txt?"
        ) {
            confirmCalled = true
            ToolResult.Success("File deleted")
        }
        whenever(mockConfirmationTool.execute(any())).doReturn(needsConfirmationResult)

        // Mock Inference Manager returns tool call
        whenever(mockInferenceManager.generateStream(any())).doAnswer {
            flowOf(InferenceResult.Success("[TOOL_CALL: delete_file, path=\"file.txt\"]"))
        }

        val initialResult = orchestrator.processUserRequest("Delete my file")
        assertTrue(initialResult.isSuccess)
        assertEquals(
            "I need your confirmation to proceed with delete_file: Are you sure you want to delete file.txt?",
            initialResult.getOrNull()
        )
        assertTrue(orchestrator.agentState.value is AgentState.WaitingForConfirmation)

        // User confirms the action
        whenever(mockInferenceManager.generateStream(any())).doAnswer { invocation ->
            val request = invocation.arguments[0] as InferenceRequest
            if (request.prompt.contains("Action successful: File deleted")) {
                flowOf(InferenceResult.Success("I have successfully deleted file.txt."))
            } else {
                flowOf(InferenceResult.Failure("Should not reach here"))
            }
        }

        val confirmResult = orchestrator.confirmAction()
        assertTrue(confirmResult.isSuccess)
        assertEquals("I have successfully deleted file.txt.", confirmResult.getOrNull())
        assertTrue(confirmCalled)
    }

    @Test
    fun crossCategoryRequest_chainsToolsAcrossCategoriesAndRejectsOtherTools() = runTest {
        val categories = setOf(
            com.neo.chevere.data.chat.RoutingCategory.LIVE_INFORMATION,
            com.neo.chevere.data.chat.RoutingCategory.TASK_REGISTRY
        )
        val mockTaskTool = mock<AgentTool> {
            on { name } doReturn "task_registry"
            on { description } doReturn "Manages tasks"
            on { inputSchema } doReturn "action: string"
        }
        whenever(mockToolRegistry.getTool("task_registry")).doReturn(mockTaskTool)
        whenever(mockToolRegistry.allowedToolNames(categories)).doReturn(
            setOf("get_weather", "task_registry", "extract_tasks")
        )
        whenever(mockToolRegistry.getToolsSystemPrompt(categories, emptyList()))
            .doReturn("Weather and Tasks prompt")

        whenever(mockWeatherTool.execute(any())).doReturn(ToolResult.Success("Seattle: 52F Rainy"))
        whenever(mockTaskTool.execute(any())).doReturn(ToolResult.Success("Task added: buy umbrella"))

        var pass = 0
        whenever(mockInferenceManager.generateStream(any())).doAnswer { invocation ->
            val prompt = (invocation.arguments[0] as InferenceRequest).prompt
            assertTrue(prompt.contains("Weather and Tasks prompt"))
            pass++
            flowOf(
                InferenceResult.Success(
                    when (pass) {
                        1 -> "[TOOL_CALL: get_weather, location=Seattle]"
                        2 -> "[TOOL_CALL: delete_file, path=secret.txt]"
                        3 -> {
                            assertTrue(prompt.contains("OBSERVATION from get_weather: Seattle: 52F Rainy"))
                            assertTrue(prompt.contains("Tool 'delete_file' is not allowed for this request."))
                            "[TOOL_CALL: task_registry, action=create, title=\"buy umbrella\"]"
                        }
                        else -> {
                            assertTrue(prompt.contains("OBSERVATION from task_registry: Task added: buy umbrella"))
                            "It is rainy (52F) in Seattle, and I added 'buy umbrella' to your tasks."
                        }
                    }
                )
            )
        }

        val result = orchestrator.processUserRequest(
            prompt = "Check the weather in Seattle and add buy umbrella to my tasks",
            routingCategory = com.neo.chevere.data.chat.RoutingCategory.LIVE_INFORMATION,
            routingCategories = categories
        )

        assertTrue(result.isSuccess)
        assertEquals(
            "It is rainy (52F) in Seattle, and I added 'buy umbrella' to your tasks.",
            result.getOrNull()
        )
        org.mockito.kotlin.verify(mockWeatherTool, org.mockito.kotlin.times(1)).execute(any())
        org.mockito.kotlin.verify(mockTaskTool, org.mockito.kotlin.times(1)).execute(any())
        org.mockito.kotlin.verify(mockConfirmationTool, org.mockito.kotlin.never()).execute(any())
    }
}
