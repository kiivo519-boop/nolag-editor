#pragma once

#include <memory>
#include <string>
#include "include/core/SkRefCnt.h"
class GrDirectContext;
struct DesktopGpu {
    virtual ~DesktopGpu() = default;
    virtual GrDirectContext* context() = 0;
    /** Hands what the driver built of the programs to the store that outlives this context. */
    virtual void keepPrograms() {}
    std::string name;
    size_t budget = 0;
};
std::unique_ptr<DesktopGpu> CreateDesktopGpu();
std::unique_ptr<DesktopGpu> CreateVulkanGpu();
