package com.neo.chevere.data

import android.content.Context
import android.net.Uri
import com.neo.chevere.shared.chat.GenerateChatTurn
import com.neo.chevere.data.inference.shared.AndroidTextGenerationRuntime
import com.neo.chevere.core.DispatcherProvider
import com.neo.chevere.data.agent.AgentOrchestrator
import com.neo.chevere.data.agent.AgentState
import com.neo.chevere.data.chat.ChatRequestRouter
import com.neo.chevere.data.chat.RoutingCategory
import com.neo.chevere.data.context.ConversationContextManager
import com.neo.chevere.data.datasource.ModelCatalogDataSource
import com.neo.chevere.data.download.WorkManagerModelDownloadManager
import com.neo.chevere.data.inference.ImageGenerationManager
import com.neo.chevere.data.inference.InferenceManager
import com.neo.chevere.domain.InferenceResult
import com.neo.chevere.domain.InstallStatus
import com.neo.chevere.domain.InstalledModel
import com.neo.chevere.domain.InstalledModelRegistry
import com.neo.chevere.domain.ModelEntry
import com.neo.chevere.domain.ModelFormat
import com.neo.chevere.domain.ModelRuntime
import com.neo.chevere.domain.ModelSource
import com.neo.chevere.domain.ModelTaskType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ChatRepositoryImplTest {

    private val testDispatcher = StandardTestDispatcher()
    private val agentPartialResponseFlow = MutableStateFlow("")
    private lateinit var context: Context
    private lateinit var inferenceManager: InferenceManager
    private lateinit var modelCatalog: ModelCatalogDataSource
    private lateinit var downloadManager: WorkManagerModelDownloadManager
    private lateinit var agentOrchestrator: AgentOrchestrator
    private lateinit var imageGenerationManager: ImageGenerationManager
    private lateinit var installedModelRegistry: InstalledModelRegistry
    private lateinit var conversationContextManager: ConversationContextManager
    private lateinit var chatRequestRouter: ChatRequestRouter
    private val ambientLightRepository = mock<com.neo.chevere.domain.AmbientLightRepository>()
    private val ambientSoundRepository = mock<com.neo.chevere.domain.AmbientSoundRepository>()
    private val mcpServerRepository = mock<com.neo.chevere.domain.McpServerRepository>()
    private lateinit var repository: ChatRepositoryImpl

    @Before
    fun setup() {
        context = org.mockito.kotlin.spy(org.robolectric.RuntimeEnvironment.getApplication())
        org.mockito.kotlin.doReturn(File("build/test-files")).whenever(context).filesDir
        inferenceManager = mock {
            on { initStatus } doReturn MutableStateFlow(com.neo.chevere.domain.InitializationStatus.Uninitialized)
        }
        modelCatalog = mock()
        downloadManager = mock()
        imageGenerationManager = mock()
        installedModelRegistry = mock()
        conversationContextManager = ConversationContextManager()
        chatRequestRouter = ChatRequestRouter()
        agentOrchestrator = mock {
            on { agentState } doReturn MutableStateFlow(AgentState.Idle)
            on { activePartialResponse } doReturn agentPartialResponseFlow
        }
        kotlinx.coroutines.runBlocking {
            whenever(mcpServerRepository.getEnabledServers()).doReturn(emptyList())
        }

        repository = ChatRepositoryImpl(
            context = context,
            inferenceManager = inferenceManager,
            generateChatTurn = GenerateChatTurn(AndroidTextGenerationRuntime(inferenceManager, installedModelRegistry)),
            ambientLightRepository = ambientLightRepository,
            modelCatalog = modelCatalog,
            downloadManager = downloadManager,
            agentOrchestrator = agentOrchestrator,
            imageGenerationManager = imageGenerationManager,
            installedModelRegistry = installedModelRegistry,
            conversationContextManager = conversationContextManager,
            chatRequestRouter = chatRequestRouter,
            dispatcherProvider = object : DispatcherProvider {
                override val io = testDispatcher
                override val main = testDispatcher
                override val default = testDispatcher
            },
            mcpServerRepository = mcpServerRepository,
            ambientSoundRepository = ambientSoundRepository
        )
    }

    @Test
    fun roomLightQuestionReadsHardwareWithoutAskingModelForImage() = runTest(testDispatcher) {
        whenever(ambientLightRepository.readLight()).thenReturn(com.neo.chevere.domain.AmbientLightReading.Available(125.5f))
        val answer = repository.sendMessage("How’s the light in my room?", null).getOrThrow().text
        assertTrue(answer.contains("125.5 lux"))
        assertTrue(answer.contains("at your phone"))
        verify(inferenceManager, never()).generateStream(any())
        verify(agentOrchestrator, never()).processUserRequest(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun missingLightSensorDoesNotRequestImageOrInventReading() = runTest(testDispatcher) {
        whenever(ambientLightRepository.readLight()).thenReturn(com.neo.chevere.domain.AmbientLightReading.Unsupported)
        val answer = repository.sendMessage("How is the light in my room?", null).getOrThrow().text
        assertTrue(answer.contains("does not have an ambient light sensor"))
        assertTrue(!answer.contains("lux") && !answer.contains("image"))
    }

    @Test
    fun ambientSoundQuestionWithoutMicPermissionReturnsMicPermissionException() = runTest(testDispatcher) {
        whenever(ambientSoundRepository.readAmbientSound()).thenReturn(com.neo.chevere.domain.AmbientSoundReading.PermissionRequired)
        val result = repository.sendMessage("Listen to the background sound using the mic", null)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is com.neo.chevere.domain.MicPermissionException)
        verify(agentOrchestrator, never()).processUserRequest(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun ambientSoundQuestionWithMicPermissionReadsMicrophoneDirectly() = runTest(testDispatcher) {
        whenever(ambientSoundRepository.readAmbientSound()).thenReturn(
            com.neo.chevere.domain.AmbientSoundReading.Available(dbSpl = 42.0, peakAmplitude = 130)
        )
        val answer = repository.sendMessage("How noisy is my room?", null).getOrThrow().text
        assertTrue(answer.contains("42 dB SPL"))
        assertTrue(answer.contains("quiet, library level"))
        verify(inferenceManager, never()).generateStream(any())
        verify(agentOrchestrator, never()).processUserRequest(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun attachedRoomImageStillUsesVisionInsteadOfAmbientSensor() = runTest(testDispatcher) {
        whenever(inferenceManager.isVisionSupported()).thenReturn(true)
        whenever(inferenceManager.generateStream(any())).thenReturn(flowOf(InferenceResult.Success("Image lighting")))
        assertEquals("Image lighting", repository.sendMessage("How is the light in my room?", Uri.parse("content://room/photo")).getOrThrow().text)
        verify(ambientLightRepository, never()).readLight()
    }

    @Test
    fun sendMessage_whenVisionNotSupported_returnsFailure() = runTest(testDispatcher) {
        whenever(inferenceManager.isVisionSupported()).doReturn(false)
        val mockUri = Uri.parse("content://test/attached-image")

        val result = repository.sendMessage("test", mockUri)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun checklistResult_isDecodedAtRepositoryBoundaryAndMemoryKeepsReadableText() = runTest(testDispatcher) {
        val prompt = "list my tasks"
        val payload = com.neo.chevere.data.agent.ui.AgentUiEnvelope.checklist("Current tasks: Buy milk", listOf(7))
        whenever(
            agentOrchestrator.processUserRequest(
                prompt,
                null,
                null,
                RoutingCategory.TASK_REGISTRY,
                setOf(RoutingCategory.TASK_REGISTRY),
                emptyList()
            )
        ).doReturn(Result.success(payload))
        val response = repository.sendMessage(prompt).getOrThrow()
        assertEquals("Current tasks: Buy milk", response.text)
        assertEquals(listOf(7), (response.agentUiContent as com.neo.chevere.domain.AgentUiContent.TaskChecklist).taskIds)
        assertFalse(conversationContextManager.buildContextPrefix().contains(
            com.neo.chevere.data.agent.ui.AgentUiEnvelope.PREFIX))
    }

    @Test
    fun confirmedChecklist_isDecodedAtRepositoryBoundary() = runTest(testDispatcher) {
        val payload = com.neo.chevere.data.agent.ui.AgentUiEnvelope.checklist("Tasks", listOf(7))
        whenever(agentOrchestrator.confirmAction()).doReturn(Result.success(payload))
        val response = repository.confirmAction().getOrThrow()
        assertEquals("Tasks", response.text)
        assertTrue(response.agentUiContent is com.neo.chevere.domain.AgentUiContent.TaskChecklist)
    }

    @Test
    fun sendMessage_plainTextUsesDirectInference() = runTest(testDispatcher) {
        val prompt = "hello"
        whenever(inferenceManager.generateStream(any())).doReturn(flowOf(InferenceResult.Success("hi")))

        val result = repository.sendMessage(prompt, null)

        verify(inferenceManager).clearConversation()
        verify(inferenceManager).generateStream(argThat {
            imageUri == null &&
                    this.prompt.contains("You are Chevere AI") &&
                    this.prompt.endsWith(prompt)
        })
        assertEquals("hi", result.getOrNull()?.text)
    }

    @Test
    fun sendMessage_capabilityOverviewAnswersWithoutInferenceOrAgent() = runTest(testDispatcher) {
        val result = repository.sendMessage("What can you do?", null)

        verify(inferenceManager, never()).generate(any())
        verify(inferenceManager, never()).generateStream(any())
        verify(agentOrchestrator, never()).processUserRequest(any(), any(), any(), any(), any(), any())
        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().text.contains("Image generation is not available in this build."))
        assertTrue(result.getOrNull()?.text?.contains("weather") == true)
        assertTrue(result.getOrNull()?.text?.contains("live device sensor readings") == true)
    }

    @Test
    fun sendMessage_imageCapabilityQuestionDoesNotGenerateImage() = runTest(testDispatcher) {
        val result = repository.sendMessage("Can you generate images?", null)

        verify(inferenceManager, never()).generate(any())
        verify(inferenceManager, never()).generateStream(any())
        verify(agentOrchestrator, never()).processUserRequest(any(), any(), any(), any(), any(), any())
        assertTrue(result.isSuccess)
        val response = result.getOrThrow().text
        assertTrue(response.contains("Image generation is not available in this build."))
        assertTrue(response.contains("compatible vision model"))
        assertTrue(response.contains("describe attached images"))
    }

    @Test
    fun sendMessage_toolLikeTextDelegatesToOrchestrator() = runTest(testDispatcher) {
        val prompt = "what is the weather in Austin right now?"
        whenever(
            agentOrchestrator.processUserRequest(
                prompt,
                null,
                null,
                RoutingCategory.LIVE_INFORMATION,
                setOf(RoutingCategory.LIVE_INFORMATION),
                emptyList()
            )
        ).doReturn(Result.success("sunny"))

        val result = repository.sendMessage(prompt, null)

        verify(agentOrchestrator).processUserRequest(
            prompt,
            null,
            null,
            RoutingCategory.LIVE_INFORMATION,
            setOf(RoutingCategory.LIVE_INFORMATION),
            emptyList()
        )
        assertEquals("sunny", result.getOrNull()?.text)
    }

    @Test
    fun sendMessage_crossCategoryWithSavedMcpServerPassesCategoriesAndServers() = runTest(testDispatcher) {
        val server = com.neo.chevere.domain.McpServerConfig(
            id = "srv-gh",
            name = "GitHub",
            endpointUrl = "https://api.githubcopilot.com/mcp/",
            authType = com.neo.chevere.domain.McpAuthType.BEARER_TOKEN,
            authHeaderName = "Authorization",
            hasCredential = true,
            enabled = true,
            createdAt = 1L,
            updatedAt = 1L
        )
        whenever(mcpServerRepository.getEnabledServers()).doReturn(listOf(server))

        val prompt = "Check GitHub and add a task to review PRs"
        val expectedCategories = setOf(RoutingCategory.MCP, RoutingCategory.TASK_REGISTRY)
        whenever(
            agentOrchestrator.processUserRequest(
                prompt,
                null,
                null,
                RoutingCategory.MCP,
                expectedCategories,
                listOf(server)
            )
        ).doReturn(Result.success("done"))

        val result = repository.sendMessage(prompt, null)

        verify(agentOrchestrator).processUserRequest(
            prompt,
            null,
            null,
            RoutingCategory.MCP,
            expectedCategories,
            listOf(server)
        )
        assertEquals("done", result.getOrNull()?.text)
    }

    @Test
    fun sendMessage_doesNotRunAnExtraBackgroundInferenceForMemory() = runTest(testDispatcher) {
        val mockModel = InstalledModel(
            id = "gemma",
            displayName = "Gemma",
            filePath = "gemma.bin",
            fileName = "gemma.bin",
            source = ModelSource.LOCAL,
            format = ModelFormat.LITERTLM,
            runtime = ModelRuntime.LITERT,
            taskType = ModelTaskType.CHAT,
            capabilities = emptySet(),
            installStatus = InstallStatus.INSTALLED
        )
        whenever(inferenceManager.currentModel).doReturn(mockModel)
        whenever(inferenceManager.generate(any())).doReturn(InferenceResult.Success("This is the summarized text."))
        whenever(inferenceManager.generateStream(any())).doReturn(flowOf(InferenceResult.Success("response text")))

        // Populate the conversation history past RECENT_TURN_COUNT (4 turns / 2 exchanges)
        conversationContextManager.recordExchange("q0", null, "a0")
        conversationContextManager.recordExchange("q1", null, "a1")
        conversationContextManager.recordExchange("q2", null, "a2")

        val result = repository.sendMessage("new prompt", null)

        // Initially delay has not passed
        assertTrue(conversationContextManager.persistentMemory == null)

        // Advance time to execute background job
        testScheduler.advanceTimeBy(3500)
        testScheduler.runCurrent()

        verify(inferenceManager, never()).generate(any())
        assertTrue(result.isSuccess)
    }

    @Test
    fun sendMessage_concreteImageRequestDelegatesToOrchestrator() = runTest(testDispatcher) {
        val prompt = "generate an image of a neon robot"
        whenever(
            agentOrchestrator.processUserRequest(
                prompt,
                null,
                null,
                RoutingCategory.IMAGE_GENERATION,
                setOf(RoutingCategory.IMAGE_GENERATION),
                emptyList()
            )
        ).doReturn(Result.success("created"))

        val result = repository.sendMessage(prompt, null)

        verify(agentOrchestrator).processUserRequest(
            prompt,
            null,
            null,
            RoutingCategory.IMAGE_GENERATION,
            setOf(RoutingCategory.IMAGE_GENERATION),
            emptyList()
        )
        assertEquals("created", result.getOrNull()?.text)
    }

    @Test
    fun sendMessage_withAttachmentAlwaysUsesVisionDirectInference() = runTest(testDispatcher) {
        val prompt = "generate an image based on this image"
        val mockUri = Uri.parse("content://test/attached-image")
        whenever(inferenceManager.isVisionSupported()).doReturn(true)
        whenever(inferenceManager.generateStream(any())).doReturn(flowOf(InferenceResult.Success("I can describe the attached image.")))

        val result = repository.sendMessage(prompt, mockUri)

        verify(agentOrchestrator, never()).processUserRequest(any(), any(), any(), any(), any(), any())
        verify(inferenceManager).generateStream(argThat {
            imageUri == mockUri &&
                    this.prompt.contains("attached image") &&
                    this.prompt.contains("Do not generate")
        })
        assertEquals("I can describe the attached image.", result.getOrNull()?.text)
    }

    @Test
    fun sharedChatFailureDoesNotRecordPartialOutput() = runTest(testDispatcher) {
        whenever(inferenceManager.generateStream(any())).doReturn(flowOf(
            InferenceResult.Success("unfinished answer"), InferenceResult.Failure("runtime failed")
        ))
        val result = repository.sendMessage("hello", null)
        assertTrue(result.isFailure)
        assertEquals("runtime failed", result.exceptionOrNull()?.message)
        assertTrue(!conversationContextManager.buildContextPrefix().contains("unfinished answer"))
        assertEquals("", repository.activePartialResponse.first())
    }

    @Test
    fun sharedChatReceivesBoundedContextAndRecordsCompletedTurn() = runTest(testDispatcher) {
        conversationContextManager.recordExchange("My name is Alex", null, "Hello Alex")
        whenever(inferenceManager.generateStream(any())).doReturn(flowOf(
            InferenceResult.Success("Hello"), InferenceResult.Success("Hello again")
        ))
        assertEquals("Hello again", repository.sendMessage("hello", null).getOrNull()?.text)
        verify(inferenceManager).generateStream(argThat { prompt.contains("My name is Alex") })
        assertTrue(conversationContextManager.buildContextPrefix().contains("Hello again"))
    }

    @Test
    fun cancellingSharedChatClearsPartialTextWithoutRecordingTurn() = runTest(testDispatcher) {
        whenever(inferenceManager.generateStream(any())).doReturn(kotlinx.coroutines.flow.flow {
            emit(InferenceResult.Success("unfinished"))
            kotlinx.coroutines.awaitCancellation()
        })
        val job = launch { repository.sendMessage("hello", null) }
        testScheduler.runCurrent()
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertEquals("", repository.activePartialResponse.first())
        assertTrue(!conversationContextManager.buildContextPrefix().contains("unfinished"))
    }

    @Test
    fun fetchAvailableModels_delegatesToCatalog() = runTest(testDispatcher) {
        val models = listOf(ModelEntry("gemma", "url"))
        whenever(modelCatalog.fetchAvailableModels()).doReturn(Result.success(models))

        val result = repository.fetchAvailableModels()

        assertEquals(models, result.getOrNull())
    }

    @Test
    fun clearConversation_resetsAgentAndRuntime() = runTest(testDispatcher) {
        repository.clearConversation()

        verify(agentOrchestrator).reset()
        verify(inferenceManager).clearConversation()
    }

    @Test
    fun downloadModel_preregistersCatalogMetadataBeforeStartingWork() = runTest(testDispatcher) {
        val model = ModelEntry(
            name = "Landscape",
            url = "https://example.com/landscape.zip",
            provider = "Hugging Face",
            runtimeType = "ONNX Diffusion",
            fileName = "landscape.zip",
            license = "Community",
            sha256 = "abc123"
        )
        whenever(
            downloadManager.downloadModel(
                url = model.url,
                modelName = model.effectiveFileName,
                modelId = model.effectiveInstalledId,
                sha256 = model.sha256
            )
        ).doReturn(flowOf())

        repository.downloadModel(model).collect {}

        verify(installedModelRegistry).upsertInstalledModel(
            org.mockito.kotlin.argThat {
                id == "landscape" &&
                        source == ModelSource.HUGGING_FACE &&
                        format == ModelFormat.ONNX_DIFFUSION_BUNDLE &&
                        runtime == ModelRuntime.ONNX_DIFFUSION &&
                        taskType == ModelTaskType.IMAGE_GENERATION &&
                        checksum == "abc123" &&
                        license == "Community"
            }
        )
        verify(downloadManager).downloadModel(model.url, "landscape.zip", "landscape", "abc123")
    }

    @Test
    fun downloadModel_whenImageModelHasNoZipExtension_stillClassifiesAsImageGenerationBundle() = runTest(testDispatcher) {
        val model = ModelEntry(
            name = "DreamShaper",
            url = "https://example.com/dreamshaper",
            provider = "Hugging Face",
            runtimeType = "ONNX Diffusion",
            fileName = null,
            license = "CreativeML",
            sha256 = "xyz789"
        )
        whenever(
            downloadManager.downloadModel(
                url = model.url,
                modelName = model.effectiveFileName,
                modelId = model.effectiveInstalledId,
                sha256 = model.sha256
            )
        ).doReturn(flowOf())

        repository.downloadModel(model).collect {}

        verify(installedModelRegistry).upsertInstalledModel(
            org.mockito.kotlin.argThat {
                id == "dreamshaper" &&
                        source == ModelSource.HUGGING_FACE &&
                        format == ModelFormat.ONNX_DIFFUSION_BUNDLE &&
                        runtime == ModelRuntime.ONNX_DIFFUSION &&
                        taskType == ModelTaskType.IMAGE_GENERATION &&
                        checksum == "xyz789" &&
                        license == "CreativeML"
            }
        )
        verify(downloadManager).downloadModel(model.url, "dreamshaper.zip", "dreamshaper", "xyz789")
    }

    @Test
    fun activePartialResponse_combinesDirectAndAgentFlows() = runTest(testDispatcher) {
        val directFlow = MutableStateFlow<InferenceResult>(InferenceResult.Success(""))
        whenever(inferenceManager.generateStream(any())).doReturn(directFlow)

        val emissions = mutableListOf<String>()
        val job = this.launch {
            repository.activePartialResponse.collect {
                emissions.add(it)
            }
        }

        // Initially both empty
        testScheduler.advanceUntilIdle()

        // Agent streams text
        agentPartialResponseFlow.value = "hello agent"
        testScheduler.advanceUntilIdle()

        // Direct streams text by starting direct chat turn
        val sendJob = this.launch {
            repository.sendMessage("hello", null)
        }
        testScheduler.advanceUntilIdle()

        directFlow.value = InferenceResult.Success("hello direct")
        testScheduler.advanceUntilIdle()

        assertTrue(emissions.contains("hello agent"))
        assertTrue(emissions.contains("hello direct"))

        // Reset flow values
        agentPartialResponseFlow.value = ""
        job.cancel()
        sendJob.cancel()
    }
}
