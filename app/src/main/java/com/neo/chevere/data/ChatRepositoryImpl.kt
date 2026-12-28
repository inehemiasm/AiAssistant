package com.neo.chevere.data

import android.content.Context
import com.neo.chevere.R
import com.neo.chevere.data.chat.CapabilityAnswer
import android.net.Uri
import com.neo.chevere.shared.chat.GenerateChatTurn
import com.neo.chevere.shared.chat.ChatTurnUpdate
import com.neo.chevere.shared.domain.MediaReference
import com.neo.chevere.shared.inference.TextGenerationRequest
import com.neo.chevere.core.Constants
import com.neo.chevere.core.DispatcherProvider
import com.neo.chevere.data.agent.AgentOrchestrator
import com.neo.chevere.data.agent.AgentState
import com.neo.chevere.data.chat.ChatRequestRouter
import com.neo.chevere.data.context.ConversationContextManager
import com.neo.chevere.data.datasource.ModelCatalogDataSource
import com.neo.chevere.data.download.WorkManagerModelDownloadManager
import com.neo.chevere.data.inference.ImageGenerationManager
import com.neo.chevere.data.inference.InferenceManager
import com.neo.chevere.domain.AssistantResponse
import com.neo.chevere.domain.AmbientLightRepository
import com.neo.chevere.domain.AmbientSoundReading
import com.neo.chevere.domain.AmbientSoundRepository
import com.neo.chevere.domain.MicPermissionException
import com.neo.chevere.data.sensors.AndroidAmbientSoundRepository
import com.neo.chevere.data.sensors.toChatSummary
import com.neo.chevere.domain.ChatRepository
import com.neo.chevere.data.agent.ui.AgentUiEnvelope
import com.neo.chevere.domain.DownloadProgress
import com.neo.chevere.domain.ImageGenerationRequest
import com.neo.chevere.domain.ImageGenerationResult
import com.neo.chevere.domain.InferenceRequest
import com.neo.chevere.domain.InferenceResult
import com.neo.chevere.domain.InitializationStatus
import com.neo.chevere.domain.InstallStatus
import com.neo.chevere.domain.InstalledModel
import com.neo.chevere.domain.InstalledModelRegistry
import com.neo.chevere.domain.ModelCapability
import com.neo.chevere.domain.ModelEntry
import com.neo.chevere.domain.ModelFormat
import com.neo.chevere.domain.ModelRuntime
import com.neo.chevere.domain.ModelSource
import com.neo.chevere.domain.ModelTaskType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.system.measureTimeMillis

private const val TAG = "ChatRepositoryImpl"

/**
 * Implementation of [ChatRepository] that orchestrates between different data sources,
 * the inference runtime, and the Agent Orchestrator.
 */
@Singleton
class ChatRepositoryImpl @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val inferenceManager: InferenceManager,
    private val generateChatTurn: GenerateChatTurn,
    private val ambientLightRepository: AmbientLightRepository,
    private val modelCatalog: ModelCatalogDataSource,
    private val downloadManager: WorkManagerModelDownloadManager,
    private val agentOrchestrator: AgentOrchestrator,
    private val imageGenerationManager: ImageGenerationManager,
    private val installedModelRegistry: InstalledModelRegistry,
    private val conversationContextManager: ConversationContextManager,
    private val chatRequestRouter: ChatRequestRouter,
    private val dispatcherProvider: DispatcherProvider,
    private val mcpServerRepository: com.neo.chevere.domain.McpServerRepository,
    private val ambientSoundRepository: AmbientSoundRepository = AndroidAmbientSoundRepository(context)
) : ChatRepository {

    private val _modelActivationEvents = Channel<String>(Channel.BUFFERED)
    override val modelActivationEvents: Flow<String> = _modelActivationEvents.receiveAsFlow()

    private var responseUsage: com.neo.chevere.domain.InferenceUsage? = null
    private var responseEvidence: com.neo.chevere.domain.DocumentEvidence? = null

    override val agentState: StateFlow<AgentState> = agentOrchestrator.agentState

    override fun getInitStatus(): Flow<InitializationStatus> = inferenceManager.initStatus

    override fun isVisionSupported(): Boolean = inferenceManager.isVisionSupported()

    override val activeModel: InstalledModel? get() = inferenceManager.currentModel

    private val _directPartialResponse = MutableStateFlow("")

    override val activePartialResponse: Flow<String> = combine(
        _directPartialResponse,
        agentOrchestrator.activePartialResponse
    ) { direct, agent ->
        if (direct.isNotEmpty()) direct else agent
    }

    override suspend fun initializeModel(modelPath: String, notify: Boolean): Result<Unit> {
        if (modelPath.isBlank()) {
            return Result.failure(Exception("Model path is empty"))
        }

        val file = File(modelPath)
        if (!file.exists()) {
            return Result.failure(Exception("Model file not found at: $modelPath"))
        }

        val installedModel = classifyModel(file) ?: return Result.failure(
            Exception(
                "Unsupported or invalid model format. Please use a ${Constants.ModelFiles.LITERTLM_EXTENSION}, " +
                        "${Constants.ModelFiles.BIN_EXTENSION}, or extracted image model directory."
            )
        )

        // Sync with registry
        installedModelRegistry.upsertInstalledModel(installedModel)

        if (installedModel.taskType == ModelTaskType.IMAGE_GENERATION) {
            agentOrchestrator.reset()
            return Result.success(Unit)
        }

        agentOrchestrator.reset()
        conversationContextManager.clear()

        return when (val result = inferenceManager.loadModel(installedModel)) {
            com.neo.chevere.domain.LoadResult.Success -> {
                if (notify) {
                    _modelActivationEvents.trySend(installedModel.displayName)
                }
                Result.success(Unit)
            }

            is com.neo.chevere.domain.LoadResult.Failure -> Result.failure(
                result.throwable ?: Exception(result.message)
            )
        }
    }

    override suspend fun sendMessage(prompt: String, imageUri: Uri?): Result<AssistantResponse> =
        sendRawMessage(prompt, imageUri).map { it.toDomainResponse() }

    private suspend fun sendRawMessage(prompt: String, imageUri: Uri?): Result<String> {
        responseUsage = null
        responseEvidence = null
        _directPartialResponse.value = ""
        if (imageUri != null && !isVisionSupported()) {
            return Result.failure(
                IllegalArgumentException("Vision is not supported by the current model/backend.")
            )
        }

        // Skip capability responses when an image is attached — the user is asking
        // the model to analyze the attached image, not asking about capabilities.
        if (imageUri == null) {
            chatRequestRouter.capabilityAnswerFor(prompt)?.let { answer ->
                val response = context.getString(when (answer) {
                    CapabilityAnswer.OVERVIEW -> R.string.capability_overview
                    CapabilityAnswer.IMAGE -> R.string.capability_image
                    CapabilityAnswer.SENSORS -> R.string.capability_sensors
                })
                conversationContextManager.recordExchange(
                    prompt,
                    imageUri = null,
                    assistantResponse = response
                )
                return Result.success(response)
            }
        }

        if (imageUri == null && chatRequestRouter.isAmbientLightReadingRequest(prompt)) {
            val response = ambientLightRepository.readLight().toChatSummary(context)
            conversationContextManager.recordExchange(prompt, imageUri = null, assistantResponse = response)
            return Result.success(response)
        }

        if (imageUri == null && chatRequestRouter.isAmbientSoundReadingRequest(prompt)) {
            return when (val reading = ambientSoundRepository.readAmbientSound()) {
                AmbientSoundReading.PermissionRequired -> Result.failure(MicPermissionException())
                else -> {
                    val response = reading.toChatSummary(context)
                    conversationContextManager.recordExchange(prompt, imageUri = null, assistantResponse = response)
                    Result.success(response)
                }
            }
        }

        val savedMcpServers = try {
            mcpServerRepository.getEnabledServers()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val routingCategories = chatRequestRouter.classifyCategories(
            prompt,
            savedMcpServers.map { it.name }.toSet()
        )
        if (imageUri != null || routingCategories.isEmpty()) {
            return generateDirectChatResponse(prompt, imageUri)
        }

        val conversationContext =
            conversationContextManager.buildContextPrefix().takeIf { it.isNotBlank() }
        inferenceManager.clearConversation()
        val result = agentOrchestrator.processUserRequest(
            prompt = prompt,
            imageUri = imageUri,
            conversationContext = conversationContext,
            routingCategory = routingCategories.first(),
            routingCategories = routingCategories,
            savedMcpServers = if (com.neo.chevere.data.chat.RoutingCategory.MCP in routingCategories) {
                savedMcpServers
            } else {
                emptyList()
            }
        )
        responseUsage = agentOrchestrator.runUsage
        responseEvidence = agentOrchestrator.documentEvidence
        result.onSuccess { response ->
            val memoryResponse =
                if (response.startsWith(Constants.Agent.IMAGE_GENERATION_RESULT_PREFIX)) {
                    "Generated an image from the user's prompt."
                } else {
                    AgentUiEnvelope.displayText(response)
                }
            conversationContextManager.recordExchange(prompt, imageUri, memoryResponse)

        }
        return result
    }

    /** Serialization stays at the data boundary; UI receives only typed domain content. */
    private fun String.toDomainResponse(): AssistantResponse {
        val payload = AgentUiEnvelope.decode(this)
        return AssistantResponse(
            text = payload?.text ?: AgentUiEnvelope.displayText(this),
            agentUiContent = payload?.checklist,
            documentEvidence = responseEvidence,
            usage = responseUsage,
        )
    }

    private suspend fun generateDirectChatResponse(prompt: String, imageUri: Uri?): Result<String> {
        val budgeted = buildDirectChatPrompt(prompt, imageUri)
        if (budgeted is com.neo.chevere.data.context.PromptBudget.Result.TooLarge) {
            return Result.failure(IllegalArgumentException(context.getString(R.string.context_request_too_large)))
        }
        val contextualPrompt = (budgeted as com.neo.chevere.data.context.PromptBudget.Result.Fits).prompt
        var result: Result<String> = Result.failure(IllegalStateException("No output generated"))
        _directPartialResponse.value = ""
        val elapsedMs = measureTimeMillis {
            try {
                generateChatTurn(TextGenerationRequest(
                    prompt = contextualPrompt,
                    image = imageUri?.let { MediaReference.Uri(it.toString()) }
                )).collect { update ->
                    when (update) {
                        is ChatTurnUpdate.Partial -> _directPartialResponse.value = update.text
                        is ChatTurnUpdate.Completed -> result = Result.success(update.text)
                        is ChatTurnUpdate.Failed -> result = Result.failure(Exception(update.failure.message))
                    }
                }
            } finally {
                _directPartialResponse.value = ""
            }
        }
        logDebug(
            "Direct chat turn completed in ${elapsedMs}ms. promptChars=${prompt.length}, contextChars=${contextualPrompt.length}, hasImage=${imageUri != null}"
        )
        responseUsage = inferenceManager.lastUsage
        result.onSuccess { text ->
            conversationContextManager.recordExchange(prompt, imageUri, text)

        }
        return result
    }

    private fun buildDirectChatPrompt(prompt: String, imageUri: Uri?): com.neo.chevere.data.context.PromptBudget.Result {
        val policy = if (imageUri != null) chatRequestRouter.buildVisionChatPrompt("") else chatRequestRouter.buildDirectChatPrompt("")
        return com.neo.chevere.data.context.PromptBudget.compose(policy,
            conversationContextManager.buildCurrentRequest(prompt, imageUri),
            conversationContextManager.buildContextPrefix(), inferenceManager.currentModel?.filePath.orEmpty(), imageUri != null)
    }

    private fun logDebug(message: String) {
        Timber.tag(TAG).d(message)
    }

    override suspend fun generateImage(request: ImageGenerationRequest): Result<ImageGenerationResult.Success> {
        return when (val result = imageGenerationManager.generate(request)) {
            is ImageGenerationResult.Success -> Result.success(result)
            is ImageGenerationResult.Failure -> Result.failure(
                result.throwable ?: Exception(result.message)
            )
        }
    }

    override suspend fun confirmAction(): Result<AssistantResponse> {
        return agentOrchestrator.confirmAction().map {
            responseUsage = agentOrchestrator.runUsage
            responseEvidence = agentOrchestrator.documentEvidence
            it.toDomainResponse()
        }
    }

    override suspend fun cancelAction(): Result<AssistantResponse> {
        return agentOrchestrator.cancelAction().map {
            responseUsage = agentOrchestrator.runUsage
            responseEvidence = agentOrchestrator.documentEvidence
            it.toDomainResponse()
        }
    }

    override suspend fun clearConversation() {
        agentOrchestrator.reset()
        conversationContextManager.clear()
        inferenceManager.clearConversation()
    }

    override fun resetAgentState() {
        agentOrchestrator.reset()
    }

    override suspend fun fetchAvailableModels(): Result<List<ModelEntry>> {
        return modelCatalog.fetchAvailableModels()
    }

    override fun downloadModel(model: ModelEntry): Flow<DownloadProgress> {
        val downloadFileName = model.effectiveFileName
        val installedId = downloadFileName.installedModelId()
        val targetFile = File(context.filesDir, installedId)
        val placeholder = model.toPendingInstalledModel(
            id = installedId,
            filePath = targetFile.absolutePath
        )
        return flow {
            installedModelRegistry.upsertInstalledModel(placeholder)
            emitAll(
                downloadManager.downloadModel(
                    url = model.url,
                    modelName = downloadFileName,
                    modelId = installedId,
                    sha256 = model.sha256,
                    repositoryFiles = model.repositoryFiles
                )
            )
        }
    }

    override suspend fun cancelModelDownload(modelName: String) {
        val matchingModel = installedModelRegistry.getInstalledModels().firstOrNull {
            it.id == modelName || it.fileName == modelName
        }
        downloadManager.cancelDownload(matchingModel?.fileName ?: modelName)
    }

    override val allDownloadsProgress: Flow<Map<String, DownloadProgress>>
        get() = downloadManager.allDownloadsProgress

    override suspend fun getLocalModels(): List<InstalledModel> =
        withContext(dispatcherProvider.io) {
            val filesDir = context.filesDir

            // 1. Scan for potential model files/directories
            val potentialFiles = filesDir.listFiles { file ->
                (file.isFile && (
                        file.name.endsWith(Constants.ModelFiles.LITERTLM_EXTENSION) ||
                                file.name.endsWith(Constants.ModelFiles.BIN_EXTENSION) ||
                                file.name.endsWith(Constants.ModelFiles.ZIP_EXTENSION)
                        )) ||
                        file.isDirectory && !isExcludedDirectory(file)
            } ?: emptyArray()

            // 2. Process and validate found files locally
            val validatedModels = potentialFiles.mapNotNull { file ->
                if (file.name.endsWith(Constants.ModelFiles.TEMP_EXTENSION) ||
                    (file.isFile && file.length() < Constants.ModelFiles.MIN_VALID_FILE_SIZE_BYTES)
                ) {
                    return@mapNotNull null
                }

                val existing = installedModelRegistry.getInstalledModel(file.name)
                classifyModel(file, existing)
            }

            // 3. Update the Registry
            val currentRegistry = installedModelRegistry.getInstalledModels()

            currentRegistry.forEach { registryModel ->
                val modelFile = File(registryModel.filePath)
                val refreshedModel = classifyModel(modelFile, registryModel)
                if (!modelFile.exists()) {
                    if (registryModel.installStatus.shouldRemainWithoutFile()) {
                        return@forEach
                    }
                    Timber.tag(TAG).w("Removing orphaned registry entry: ${registryModel.id}")
                    installedModelRegistry.removeInstalledModel(registryModel.id)
                } else if (registryModel.runtime == ModelRuntime.IMAGE_GENERATOR) {
                    Timber.tag(TAG).w(
                        "Removing unsupported MediaPipe image-generator registry entry: ${registryModel.id}"
                    )
                    installedModelRegistry.removeInstalledModel(registryModel.id)
                } else if (registryModel.taskType == ModelTaskType.IMAGE_GENERATION && refreshedModel == null) {
                    Timber.tag(TAG).w(
                        "Removing invalid image-generation registry entry: ${registryModel.id}"
                    )
                    installedModelRegistry.removeInstalledModel(registryModel.id)
                } else if (refreshedModel != null && refreshedModel != registryModel) {
                    installedModelRegistry.upsertInstalledModel(refreshedModel)
                }
            }

            validatedModels.forEach { model ->
                installedModelRegistry.upsertInstalledModel(model)
            }

            installedModelRegistry.getInstalledModels()
        }

    override fun isModelValid(modelName: String): Boolean {
        if (modelName.isBlank()) return false
        val file = File(context.filesDir, modelName)
        return file.exists() && (file.isFile || file.isDirectory) && (if (file.isFile) file.length() > 1024 * 1024 else true)
    }

    private fun classifyModel(file: File, existing: InstalledModel? = null): InstalledModel? {
        if (!file.exists()) return null

        val format: ModelFormat
        val runtime: ModelRuntime
        val capabilities: Set<ModelCapability>
        val taskType: ModelTaskType
        val modelRoot: File

        val onnxRoot = findOnnxDiffusionRoot(file)
        if (file.name == com.neo.chevere.data.inference.minicpm.MiniCpmBundle.ID &&
            com.neo.chevere.data.inference.minicpm.MiniCpmBundle.isComplete(file, com.neo.chevere.data.inference.minicpm.MiniCpmBundle.manifest(context))) {
            modelRoot = file
            format = ModelFormat.GGUF_BUNDLE
            runtime = ModelRuntime.LLAMA_CPP
            taskType = ModelTaskType.VISION_CHAT
            capabilities = setOf(ModelCapability.TEXT, ModelCapability.VISION)
        } else if (onnxRoot != null) {
            modelRoot = onnxRoot
            format = ModelFormat.ONNX_DIFFUSION_BUNDLE
            runtime = ModelRuntime.ONNX_DIFFUSION
            taskType = ModelTaskType.IMAGE_GENERATION
            capabilities = setOf(ModelCapability.IMAGE_GEN)
        } else if (file.isFile && file.extension.lowercase() == "litertlm") {
            modelRoot = file
            format = ModelFormat.LITERTLM
            runtime = ModelRuntime.LITERT
            capabilities =
                if (file.name.contains("vision", ignoreCase = true) || file.name.contains(
                        "gemma-4",
                        ignoreCase = true
                    )
                ) {
                    setOf(ModelCapability.TEXT, ModelCapability.VISION)
                } else {
                    setOf(ModelCapability.TEXT)
                }
            taskType =
                if (capabilities.contains(ModelCapability.VISION)) ModelTaskType.VISION_CHAT else ModelTaskType.CHAT
        } else if (file.isFile && file.extension.lowercase() == "bin") {
            modelRoot = file
            format = ModelFormat.BIN
            runtime = ModelRuntime.LITERT
            capabilities = setOf(ModelCapability.TEXT)
            taskType = ModelTaskType.CHAT
        } else {
            return null
        }

        return InstalledModel(
            id = file.name, // Use the name of the file/dir in the root filesDir as ID
            displayName = existing?.displayName?.takeIf { it.isNotBlank() }
                ?: (if (file.isDirectory) file.name else file.nameWithoutExtension)
                    .removeSuffix("-web")
                    .replace("_", " ")
                    .replace("-", " ")
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() },
            filePath = modelRoot.absolutePath, // Use the actual model root for inference
            fileName = file.name,
            source = existing?.source ?: ModelSource.LOCAL,
            format = format,
            runtime = runtime,
            taskType = taskType,
            capabilities = capabilities,
            installStatus = InstallStatus.INSTALLED,
            sizeBytes = if (file.isDirectory) file.walkTopDown().filter { it.isFile }
                .sumOf { it.length() } else file.length(),
            checksum = existing?.checksum,
            installedAt = file.lastModified(),
            license = existing?.license
        )
    }

    private fun String.installedModelId(): String = removeSuffix(Constants.ModelFiles.ZIP_EXTENSION)

    private fun ModelEntry.toPendingInstalledModel(id: String, filePath: String): InstalledModel {
        val (format, runtime, taskType, capabilities) = when {
            effectiveFileName == com.neo.chevere.data.inference.minicpm.MiniCpmBundle.ID -> Tuple4(
                ModelFormat.GGUF_BUNDLE, ModelRuntime.LLAMA_CPP, ModelTaskType.VISION_CHAT,
                setOf(ModelCapability.TEXT, ModelCapability.VISION)
            )
            isImageGenerationModel ||
            effectiveFileName.endsWith(
                Constants.ModelFiles.ZIP_EXTENSION,
                ignoreCase = true
            ) || repositoryFiles.isNotEmpty() -> Tuple4(
                ModelFormat.ONNX_DIFFUSION_BUNDLE,
                ModelRuntime.ONNX_DIFFUSION,
                ModelTaskType.IMAGE_GENERATION,
                setOf(ModelCapability.IMAGE_GEN)
            )

            effectiveFileName.endsWith(
                Constants.ModelFiles.LITERTLM_EXTENSION,
                ignoreCase = true
            ) -> Tuple4(
                ModelFormat.LITERTLM,
                ModelRuntime.LITERT,
                if (supportsVision) ModelTaskType.VISION_CHAT else ModelTaskType.CHAT,
                if (supportsVision) setOf(ModelCapability.TEXT, ModelCapability.VISION) else setOf(
                    ModelCapability.TEXT
                )
            )

            else -> Tuple4(
                ModelFormat.BIN,
                ModelRuntime.LITERT,
                if (supportsVision) ModelTaskType.VISION_CHAT else ModelTaskType.CHAT,
                if (supportsVision) setOf(ModelCapability.TEXT, ModelCapability.VISION) else setOf(
                    ModelCapability.TEXT
                )
            )
        }
        return InstalledModel(
            id = id,
            displayName = name,
            filePath = filePath,
            fileName = id,
            source = provider.toModelSource(),
            format = format,
            runtime = runtime,
            taskType = taskType,
            capabilities = capabilities,
            installStatus = InstallStatus.DOWNLOADING,
            sizeBytes = sizeBytes.takeIf { it > 0 },
            checksum = sha256,
            installedAt = null,
            license = license
        )
    }

    private fun String.toModelSource(): ModelSource {
        return when {
            equals("Hugging Face", ignoreCase = true) || equals(
                "HF Hub",
                ignoreCase = true
            ) -> ModelSource.HUGGING_FACE

            equals("Firebase", ignoreCase = true) || equals(
                "Firestore",
                ignoreCase = true
            ) -> ModelSource.FIREBASE

            else -> ModelSource.UNKNOWN
        }
    }

    private fun InstallStatus.shouldRemainWithoutFile(): Boolean {
        return this == InstallStatus.DOWNLOADING ||
                this == InstallStatus.VERIFYING ||
                this == InstallStatus.FAILED ||
                this == InstallStatus.CORRUPTED
    }

    private data class Tuple4<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D
    )

    override suspend fun deleteModel(modelName: String): Boolean {
        if (modelName.isBlank()) return false
        val cleanName = modelName.removeSuffix(Constants.ModelFiles.ZIP_EXTENSION)
        val file = File(context.filesDir, cleanName)
        if (file.exists()) {
            val deleted = if (file.isDirectory) file.deleteRecursively() else file.delete()
            if (deleted) {
                installedModelRegistry.removeInstalledModel(cleanName)
                installedModelRegistry.removeInstalledModel(modelName)
            }
            return deleted
        } else {
            installedModelRegistry.removeInstalledModel(cleanName)
            installedModelRegistry.removeInstalledModel(modelName)
            return true
        }
    }

    private fun isExcludedDirectory(file: File): Boolean {
        return file.name == Constants.ImageGeneration.GENERATED_IMAGES_DIRECTORY ||
                file.name == Constants.Inference.NEURAL_CACHE_DIR
    }

    private fun findOnnxDiffusionRoot(directory: File): File? {
        if (!directory.isDirectory) return null
        if (hasOnnxRequiredFiles(directory)) return directory

        return directory.walkTopDown().maxDepth(3).filter { it.isDirectory }
            .find { hasOnnxRequiredFiles(it) }
    }

    private fun hasOnnxRequiredFiles(directory: File): Boolean {
        return Constants.ImageGeneration.ONNX_REQUIRED_FILES.all { relativePath ->
            File(directory, relativePath).isFile ||
                    File(directory, relativePath.replace(".ort", ".onnx")).isFile
        }
    }

}
