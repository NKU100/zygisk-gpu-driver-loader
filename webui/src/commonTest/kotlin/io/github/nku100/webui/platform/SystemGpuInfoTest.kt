package io.github.nku100.webui.platform

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SystemGpuInfoTest {
    // The instance supports 1.4.0. The physical Adreno device supports 1.3.128.
    private val redmi = """
        {
          "apiVersion":4210688.0,
          "deviceGroups":[{"devices":[0.0]}],
          "devices":[{
            "VK_KHR_driver_properties":{"driverPropertiesKHR":{"driverID":8.0}},
            "core12":{"properties":{"driverID":8.0}},
            "driverProperties":{"driverID":8.0},
            "properties":{
              "deviceName":"Adreno (TM) 750", "vendorID":20803.0,
              "driverVersion":2150604849.0, "apiVersion":4206720.0
            }
          }]
        }
    """.trimIndent()

    @Test
    fun readsUnsignedQualcommVersionAndPhysicalDeviceApiInOneQuery() = runTest {
        val commands = mutableListOf<String>()
        val info = querySystemGpuInfo {
            commands += it
            redmi
        }
        assertEquals(SystemGpuInfo("Adreno 750", "512.762.49", "1.3.128"), info)
        assertEquals(1, commands.size)
    }

    @Test
    fun onlyDecodesKnownMatchingDrivers() = runTest {
        for (response in listOf(
            redmi.replace("20803.0", "6880"),
            redmi.replace(":8.0", ":29"),
            redmi.replaceFirst(":8.0", ":18"),
            redmi.replace("driverID", "unknown"),
            redmi.replace("2150604849.0", "-1"),
            redmi.replace("2150604849.0", "4294967296"),
            redmi.replace("2150604849.0", "12.5"),
        )) {
            assertEquals(SystemGpuInfo("Adreno 750", apiVersion = "1.3.128"), querySystemGpuInfo { response })
        }
    }

    @Test
    fun usesPhysicalPropertiesWithoutMixingInExtensionDevices() = runTest {
        val json = """
            {"apiVersion":4210688.0,"devices":[{
              "driverProperties":{"driverID":29},
              "extensions":[{"deviceName":"Apple M3 Pro","driverID":8}],
              "properties":{"deviceName":"Goldfish GFXStream (Apple M3 Pro)",
                            "apiVersion":4206592,"driverVersion":109060195,"vendorID":6880}
            }]}
        """
        assertEquals(SystemGpuInfo("Goldfish GFXStream (Apple M3 Pro)", apiVersion = "1.3.0"), querySystemGpuInfo { json })
    }

    @Test
    fun missingModelDoesNotDiscardIndependentDeviceVersions() = runTest {
        var calls = 0
        val info = querySystemGpuInfo {
            if (++calls == 1) redmi.replace("Adreno (TM) 750", "") else "Adreno750v2"
        }
        assertEquals(SystemGpuInfo("Adreno750v2", "512.762.49", "1.3.128"), info)
    }

    @Test
    fun absentDeviceApiDoesNotFallBackToInstanceApi() = runTest {
        val response = redmi.replace("\"apiVersion\":4206720.0", "\"apiVersion\":null")
        assertEquals(SystemGpuInfo("Adreno 750", driverVersion = "512.762.49"), querySystemGpuInfo { response })
    }

    @Test
    fun ambiguousOrMissingDevicesOnlyUseTheModelNodes() = runTest {
        for (response in listOf(
            null, "", "not JSON", """{"devices":[{}]}""", """{"devices":[]}""",
            """{"devices":[{"properties":{"deviceName":"A"}},{"properties":{"apiVersion":4206720}}]}""",
            redmi + " ".repeat(512 * 1024),
        )) {
            var calls = 0
            val result = querySystemGpuInfo { if (++calls == 1) response else "Adreno750v2\n" }
            assertEquals(SystemGpuInfo("Adreno750v2"), result)
            assertEquals(2, calls)
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun unavailableProbeDoesNotDelayForeverOrSwallowCancellation() = runTest {
        var calls = 0
        val result = querySystemGpuInfo {
            if (++calls == 1) delay(60_000)
            error("command unavailable")
        }
        assertEquals(SystemGpuInfo(), result)
        assertEquals(2, calls)
        assertTrue(testScheduler.currentTime < 6_000)
        assertFailsWith<CancellationException> { querySystemGpuInfo { throw CancellationException() } }
    }
}
