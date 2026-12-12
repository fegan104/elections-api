package com.frankegan.scottish_stv

import io.ktor.server.config.yaml.YamlConfigLoader
import kotlin.test.*

/**
 * The server reads application.yaml at startup. If it doesn't parse, every new Cloud Run revision
 * fails to start and the old one keeps serving, so a broken file looks like a deploy that never
 * happened. Route tests don't load the file, so check it here.
 */
class ApplicationConfigTest {
    private val config = assertNotNull(YamlConfigLoader().load("application.yaml"), "application.yaml didn't load")

    @Test
    fun `application yaml parses and names the module`() {
        assertEquals(
            listOf("com.frankegan.scottish_stv.ApplicationKt.module"),
            config.property("ktor.application.modules").getList(),
        )
    }

    @Test
    fun `every setting the server reads at startup is there`() {
        for (key in listOf("ktor.deployment.port", "postgres.url", "postgres.user", "postgres.password", "push.subject")) {
            assertNotNull(config.propertyOrNull(key), key)
        }
        assertEquals("https://elections.frankegan.com", config.property("push.subject").getString())
    }
}
