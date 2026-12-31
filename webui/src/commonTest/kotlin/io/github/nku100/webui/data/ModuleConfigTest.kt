package io.github.nku100.webui.data

import kotlin.test.Test
import kotlin.test.assertEquals

class ModuleConfigTest {
    @Test
    fun configuredPackagesIgnoreDefaultEntriesAndLegacyNotes() {
        val config = ConfigRepository.decode(
            """{
                "packageSettings": {
                    "com.example.default": {},
                    "com.example.note": {"note":"old"},
                    "com.example.driver": {"driverId":"driver-one","note":"old"}
                }
            }""",
        )

        assertEquals(setOf("com.example.driver"), config.configuredPackages())
    }
}
