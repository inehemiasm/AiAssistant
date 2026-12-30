package com.neo.chevere.data.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRequestRouterTest {
    @Test fun webSearchRequestsDoNotRouteToOnlineTools() {
        val router = ChatRequestRouter()
        listOf("search the web for Kotlin releases", "latest news", "look up current stock prices").forEach {
            assertEquals(RoutingCategory.DIRECT_CHAT, router.classifyRequest(it))
        }
    }

    private val router = ChatRequestRouter()

    @Test fun invoiceQuestionsUseOrdinaryChatWithoutSavingTools() {
        for (prompt in listOf("What is an invoice?", "Import this receipt", "Create an invoice based on this image")) {
            assertEquals(RoutingCategory.DIRECT_CHAT, router.classifyRequest(prompt))
        }
        assertFalse(router.buildVisionChatPrompt("Describe this receipt").contains("invoice_registry"))
        assertFalse(router.capabilityResponseFor("What can you do?")!!.contains("import invoices"))
    }

    @Test fun documentAndMcpRequestsReachAgent() {
        for (prompt in listOf("/docs What is the refund policy?", "Search my documents for warranty", "Busca en mis documentos")) {
            assertEquals(RoutingCategory.DOCUMENTS, router.classifyRequest(prompt))
            assertTrue(router.shouldUseAgent(prompt))
        }
        assertEquals(RoutingCategory.MCP, router.classifyRequest("/mcp list tools at https://example.com/mcp"))
        assertEquals(RoutingCategory.DIRECT_CHAT, router.classifyRequest("Hello"))
    }


    @Test
    fun roomLightReadingsIncludeContractionsButExcludeAdviceAndPhotos() {
        for (prompt in listOf("How’s the light in my room?", "How's the light?", "how is the light in the environment", "what is the lighting in here", "Check the light in my room", "how bright is the room")) {
            assertTrue(prompt, router.isAmbientLightReadingRequest(prompt))
            assertEquals(RoutingCategory.SENSORS, router.classifyRequest(prompt))
        }
        for (prompt in listOf("How bright is the Sun?", "How is the light in this photo?", "Improve the lighting in my room", "Open the light meter", "Can you detect ambient light?", "Explain ambient light")) {
            assertFalse(prompt, router.isAmbientLightReadingRequest(prompt))
        }
    }

    @Test
    fun ambientSoundReadingsIncludeBackgroundNoiseAndMicListening() {
        for (prompt in listOf(
            "How noisy is my room?",
            "How loud is it in here?",
            "Listen to the background sound using the mic",
            "What's the noise level?",
            "Check the ambient sound",
            "Measure decibels in here",
            "¿Cuánto ruido hay?"
        )) {
            assertTrue(prompt, router.isAmbientSoundReadingRequest(prompt))
            assertEquals(RoutingCategory.SENSORS, router.classifyRequest(prompt))
        }
        for (prompt in listOf(
            "Open the decibel meter",
            "Turn up the volume",
            "Mute the sound",
            "Can you detect sound level?",
            "What is ambient noise?"
        )) {
            assertFalse(prompt, router.isAmbientSoundReadingRequest(prompt))
        }
    }

    @Test
    fun capabilityOverview_returnsStaticResponseAndDoesNotUseAgent() {
        val prompt = "What can you do?"

        val response = router.capabilityResponseFor(prompt)

        assertNotNull(response)
        assertTrue(response?.contains("live device sensor readings") == true)
        assertTrue(response?.contains("stud finder") == true)
        assertFalse(router.shouldUseAgent(prompt))
    }

    @Test
    fun imageCapabilityQuestion_doesNotUseAgent() {
        val prompt = "Can you generate images?"

        assertTrue(router.capabilityResponseFor(prompt)!!.contains("Image generation is not available"))
        assertFalse(router.shouldUseAgent(prompt))
    }

    @Test fun capabilityPromptsAreGeneralPurposeAndMatchEnabledFeatures() {
        val overview = router.capabilityResponseFor("What can you do?")!!
        val direct = router.buildDirectChatPrompt("Help debug my Python program")
        val vision = router.buildVisionChatPrompt("Can you create a new image?")
        for (text in listOf(overview, direct)) {
            assertTrue(text.contains("across languages and platforms"))
            assertTrue(text.contains("/docs"))
            assertTrue(text.contains("/mcp"))
            assertTrue(text.contains("Image generation is not available"))
            assertFalse(text.contains("help with Android/Kotlin"))
            assertFalse(text.contains("tools for image generation"))
        }
        assertFalse(vision.contains("text-only image-generation prompt"))
        assertTrue(vision.contains("image generation is not available"))
    }

    @Test
    fun sensorCapabilityQuestion_doesNotUseAgent() {
        val prompt = "Can you detect metal?"

        val response = router.capabilityResponseFor(prompt)

        assertNotNull(response)
        assertTrue(response?.contains("/stud") == true)
        assertTrue(response?.contains("ambient light") == true)
        assertFalse(router.shouldUseAgent(prompt))
    }

    @Test
    fun concreteImageRequest_usesAgent() {
        val prompt = "Generate an image of a neon robot"

        assertNull(router.capabilityResponseFor(prompt))
        assertTrue(router.shouldUseAgent(prompt))
    }

    @Test
    fun visualImageRequestWithoutImageNoun_usesAgent() {
        val prompt = "create a wolf walking next to a man under the moon in cyberpunk city environment"

        assertNull(router.capabilityResponseFor(prompt))
        assertTrue(router.shouldUseAgent(prompt))
    }

    @Test
    fun politeImageRequestWithCanYouPrefix_usesAgent() {
        val prompt = "Can you generate a white wolf walking alongside a man in the city"

        assertNull(router.capabilityResponseFor(prompt))
        assertTrue(router.shouldUseAgent(prompt))
    }

    @Test
    fun directChatPrompt_includesCapabilityContext() {
        val prompt = router.buildDirectChatPrompt("CURRENT USER REQUEST:\nhello")

        assertTrue(prompt.contains("You are Chevere AI"))
        assertTrue(prompt.endsWith("CURRENT USER REQUEST:\nhello"))
    }

    @Test
    fun visionChatPrompt_instructsModelToAnalyzeAttachment() {
        val prompt =
            router.buildVisionChatPrompt("CURRENT USER REQUEST:\nWhat can you tell me about this image")

        assertTrue(prompt.contains("attached image"))
        assertTrue(prompt.contains("Do not generate"))
        assertTrue(prompt.endsWith("What can you tell me about this image"))
    }

    @Test
    fun taskRegistryRequests_useAgent() {
        val prompts = listOf(
            "add a task to book a hotel",
            "create task walk the dog",
            "show my todo list",
            "list my tasks",
            "complete task 3",
            "remind me to buy groceries",
            "remember to call mom"
        )
        for (prompt in prompts) {
            assertTrue("Should route '$prompt' to agent", router.shouldUseAgent(prompt))
        }
    }

    @Test
    fun nonTaskRequests_doNotUseAgentForTasks() {
        val prompts = listOf(
            "what is task management?",
            "how do I code a task scheduler in Kotlin",
            "hello there"
        )
        for (prompt in prompts) {
            assertFalse("Should not route '$prompt' to agent", router.shouldUseAgent(prompt))
        }
    }

    @Test
    fun sensorRequests_useAgent() {
        val prompts = listOf(
            "how hot is my room",
            "Can you tell me how hot is my room?",
            "is it hot in my room?",
            "what is the ambient temperature?",
            "read my device sensors",
            "battery status",
            "tell me the CPU thermal status",
            "how bright is the room",
            "check the barometer pressure",
            "hows the light in my room",
            "how is the light in my room",
            "light level in here"
        )
        for (prompt in prompts) {
            assertTrue("Should route '$prompt' to agent", router.shouldUseAgent(prompt))
        }
    }

    @Test
    fun sensorRequests_multilingual_useAgent() {
        val multilingualPrompts = mapOf(
            "¿qué temperatura hace en mi cuarto?" to RoutingCategory.SENSORS, // Spanish
            "temperatura de la habitación" to RoutingCategory.SENSORS, // Spanish
            "temperatura do quarto" to RoutingCategory.SENSORS, // Portuguese
            "como está a bateria?" to RoutingCategory.SENSORS, // Portuguese
            "fait-il chaud dans ma chambre?" to RoutingCategory.SENSORS, // French
            "température ambiante" to RoutingCategory.SENSORS, // French
            "wie warm ist mein zimmer" to RoutingCategory.SENSORS, // German
            "raumtemperatur" to RoutingCategory.SENSORS, // German
            "cómo está la luz" to RoutingCategory.SENSORS, // Spanish
            "comment est la lumiere" to RoutingCategory.SENSORS, // French
            "wie ist das licht" to RoutingCategory.SENSORS, // German
            "北はどっちですか" to RoutingCategory.SENSORS // Japanese
        )
        for ((prompt, expectedCategory) in multilingualPrompts) {
            val category = router.classifyRequest(prompt)
            assertEquals(
                "Prompt '$prompt' should be classified as $expectedCategory but was $category",
                expectedCategory,
                category
            )
            assertTrue("Should route '$prompt' to agent", router.shouldUseAgent(prompt))
        }
    }

    @Test
    fun classifyRequest_returnsCorrectCategory() {
        assertEquals(RoutingCategory.IMAGE_GENERATION, router.classifyRequest("Draw a cute kitten"))
        assertEquals(RoutingCategory.LIVE_INFORMATION, router.classifyRequest("what is the weather today?"))
        assertEquals(RoutingCategory.TASK_REGISTRY, router.classifyRequest("add a task to walk the dog"))
        assertEquals(RoutingCategory.DIRECT_CHAT, router.classifyRequest("hello how are you?"))
    }

    @Test
    fun classifyCategories_returnsAllMatchingCategoriesForCrossCategoryPrompts() {
        assertEquals(
            setOf(RoutingCategory.LIVE_INFORMATION, RoutingCategory.TASK_REGISTRY),
            router.classifyCategories("Check the weather in Seattle and add buy umbrella to my tasks")
        )
        assertEquals(
            setOf(RoutingCategory.DOCUMENTS, RoutingCategory.TASK_REGISTRY),
            router.classifyCategories("Search my documents for trip notes and add packing to my tasks")
        )
    }

    @Test
    fun classifyCategories_matchesSavedMcpServerNamesAndCombinesWithOtherCategories() {
        val savedNames = setOf("GitHub", "Linear")

        assertEquals(
            setOf(RoutingCategory.MCP),
            router.classifyCategories("List tools on GitHub", savedNames)
        )
        assertEquals(
            setOf(RoutingCategory.MCP, RoutingCategory.LIVE_INFORMATION),
            router.classifyCategories("Check the weather in Seattle and check Linear", savedNames)
        )
        assertTrue(router.classifyCategories("What can you do?", savedNames).isEmpty())
    }
}
