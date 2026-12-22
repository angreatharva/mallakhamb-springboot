package com.mallakhamb.modules.health.web;

import java.lang.management.ManagementFactory;
import org.springframework.stereotype.Component;

/** health-monitor.js {@code checkMemory()}'s status, apart so a test can pin what depends on the machine. */
@Component
public class MemoryCheck {

    /**
     * {@code checkMemory()}'s status: heap over 90% of its limit unhealthy, over 80% degraded; system memory over 95%
     * unhealthy; otherwise "warning" past 512 MB of heap used (which, as in Node, fails the summary).
     */
    public String status() {
        Runtime rt = Runtime.getRuntime();
        long used = rt.totalMemory() - rt.freeMemory();
        long heapPercent = Math.round(used * 100.0 / rt.maxMemory());
        String status = heapPercent > 90 ? "unhealthy" : heapPercent > 80 ? "degraded" : "healthy";
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os
                && os.getTotalMemorySize() > 0) {
            long system =
                    Math.round((os.getTotalMemorySize() - os.getFreeMemorySize()) * 100.0 / os.getTotalMemorySize());
            if (system > 95) {
                status = "unhealthy";
            }
        }
        return "healthy".equals(status) && Math.round(used / 1024.0 / 1024.0) > 512 ? "warning" : status;
    }
}
