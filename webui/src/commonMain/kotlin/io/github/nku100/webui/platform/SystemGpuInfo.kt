package io.github.nku100.webui.platform

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

data class SystemGpuInfo(
    val model: String? = null,
    val driverVersion: String? = null,
    val apiVersion: String? = null,
)

internal expect suspend fun readSystemGpuInfo(): SystemGpuInfo

internal const val MAX_GPU_BYTES = 512 * 1024
private const val QUALCOMM_VENDOR_ID = 0x5143u
private const val VK_DRIVER_ID_QUALCOMM_PROPRIETARY = 8u

// The GPU service cannot use the WebView host's file descriptors on some devices.
// Give cmd separate stdin/stderr and a shell-owned pipe. One extra byte detects truncation.
private const val VULKAN_QUERY =
    "/system/bin/timeout -s KILL 2 /system/bin/cmd gpu vkjson </dev/null 2>/dev/null | " +
        "/system/bin/head -c ${MAX_GPU_BYTES + 1}"
private val modelQuery = """
    for node in /sys/kernel/gpu/gpu_model /sys/class/kgsl/kgsl-3d0/gpu_model; do
        [ -r "${'$'}node" ] || continue
        model=
        IFS= read -r model < "${'$'}node" || :
        [ -n "${'$'}model" ] && { printf '%s' "${'$'}model"; break; }
    done
""".trimIndent()

internal suspend fun querySystemGpuInfo(run: suspend (String) -> String?): SystemGpuInfo {
    suspend fun query(command: String): String? = try {
        withTimeoutOrNull(3_000) { run(command) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    val info = query(VULKAN_QUERY)?.takeIf { it.length <= MAX_GPU_BYTES }?.let(::parseVulkanDevice)
        ?: SystemGpuInfo()
    return if (info.model != null) info else info.copy(model = query(modelQuery)?.cleanModel())
}

private fun parseVulkanDevice(text: String): SystemGpuInfo? {
    val root = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        return null
    }
    val devices = root?.get("devices") as? JsonArray ?: return null
    val device = devices.singleOrNull() as? JsonObject ?: return null
    val properties = device["properties"] as? JsonObject ?: return null
    val model = (properties["deviceName"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.cleanModel()
    val api = properties["apiVersion"]?.uint()?.takeIf { (it shr 22) in 1u..127u }

    // vkjson may expose the same driver in the extension, core and legacy properties.
    val driverIds = listOfNotNull(
        (device["driverProperties"] as? JsonObject)?.get("driverID"),
        ((device["core12"] as? JsonObject)?.get("properties") as? JsonObject)?.get("driverID"),
        ((device["VK_KHR_driver_properties"] as? JsonObject)?.get("driverPropertiesKHR") as? JsonObject)?.get("driverID"),
    )
    val qualcomm = properties["vendorID"]?.uint() == QUALCOMM_VENDOR_ID &&
        driverIds.isNotEmpty() && driverIds.all { it.uint() == VK_DRIVER_ID_QUALCOMM_PROPRIETARY }
    val driver = properties["driverVersion"]?.uint()?.takeIf { qualcomm && it != 0u }
    return SystemGpuInfo(model, driver?.versionText(), api?.versionText())
}

private fun String.cleanModel(): String? = trim()
    .takeIf { it.length in 1..256 && it.none(Char::isISOControl) }
    ?.replace("Adreno (TM) ", "Adreno ")

// AOSP serializes uint32_t values as JSON doubles, including values above Int.MAX_VALUE.
private fun JsonElement.uint(): UInt? {
    val value = (this as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return null
    return value.toUInt().takeIf { it.toDouble() == value }
}

// Qualcomm uses all ten major-version bits, including what would be Vulkan API variant bits.
private fun UInt.versionText(): String = "${this shr 22}.${this shr 12 and 0x3ffu}.${this and 0xfffu}"
