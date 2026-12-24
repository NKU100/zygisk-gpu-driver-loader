#include "../driver_request_log.h"
#include <cassert>
#include <string>

int main() {
    const std::string selectedPath =
        "/data/user/0/example/files/zygisk_gpu_driver_loader/gpu-driver/hash/libvulkan_freedreno.so";

    const auto loaded = gpu::formatDriverRequestMessage(
        "driver", "vulkan.adreno.so", "Loaded", selectedPath);
    assert(loaded == "driver request=vulkan.adreno.so status=Loaded selectedPath=" + selectedPath);

    const auto fallback = gpu::formatDriverRequestMessage(
        "namespace driver", "vulkan.adreno.so", "SystemFallback", selectedPath,
        "failed to load custom driver: dlopen failed:\n"
        "library \"libmapperutils.so\" not found\t");
    assert(fallback ==
           "namespace driver request=vulkan.adreno.so status=SystemFallback selectedPath=" +
               selectedPath +
               " reason=failed to load custom driver: dlopen failed: "
               "library \"libmapperutils.so\" not found");

    assert(gpu::sanitizeDriverRequestReason("\x01\n\r\t ").empty());
    assert(gpu::sanitizeDriverRequestReason("  one\n\n two\tthree  ") == "one two three");

    const auto limited = gpu::sanitizeDriverRequestReason(std::string(700, 'x'), 32);
    assert(limited.size() == 32);

    const auto emptyReason = gpu::formatDriverRequestMessage(
        "driver", nullptr, "AdrenotoolsFailed", "", "\n\t");
    assert(emptyReason == "driver request=<null> status=AdrenotoolsFailed selectedPath=");
}
