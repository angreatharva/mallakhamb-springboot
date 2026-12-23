package com.mallakhamb.modules.health.web;

import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/** health-monitor.js {@code checkMemory()}, apart so a test can pin what depends on the machine. */
@Component
public class MemoryCheck {

    private static final long MB = 1024 * 1024;

    /**
     * {@code checkMemory()}'s status: heap over 90% of its limit unhealthy, over 80% degraded; system memory over 95%
     * unhealthy; otherwise "warning" past 512 MB of heap used (which, as in Node, fails the summary).
     */
    public String status() {
        return String.valueOf(report().get("status"));
    }

    /**
     * The whole check, for a caller with the metrics token. The heap is the JVM's where Node reads V8's; {@code rss} is
     * the JVM's committed memory (the JDK reports no resident size) and {@code external} its buffer pools.
     */
    public Map<String, Object> report() {
        Runtime rt = Runtime.getRuntime();
        long used = rt.totalMemory() - rt.freeMemory();
        long usedMb = Math.round((double) used / MB);
        long totalMb = Math.round((double) rt.totalMemory() / MB);
        long heapPercent = Math.round(used * 100.0 / rt.maxMemory());
        var memory = ManagementFactory.getMemoryMXBean();
        long rssMb = Math.round((double) (memory.getHeapMemoryUsage().getCommitted()
                        + memory.getNonHeapMemoryUsage().getCommitted())
                / MB);
        long externalMb = Math.round((double) ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
                        .mapToLong(BufferPoolMXBean::getMemoryUsed)
                        .sum()
                / MB);
        String status = "healthy";
        String warning = null;
        if (heapPercent > 90) {
            status = "unhealthy";
            warning = "Critical: Heap usage above 90%";
        } else if (heapPercent > 80) {
            status = "degraded";
            warning = "Warning: Heap usage above 80%";
        }
        long total = 0;
        long free = 0;
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            total = os.getTotalMemorySize();
            free = os.getFreeMemorySize();
        }
        long systemPercent = total > 0 ? Math.round((total - free) * 100.0 / total) : 0;
        if (systemPercent > 95) {
            status = "unhealthy";
            warning = (warning == null ? "" : warning + "; ") + "Critical: System memory usage above 95%";
        }
        boolean high = usedMb > 512;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "healthy".equals(status) && high ? "warning" : status);
        out.put("warning", warning);
        out.put(
                "heap",
                map(
                        "used", usedMb,
                        "total", totalMb,
                        "limit", Math.round((double) rt.maxMemory() / MB),
                        "usagePercent", heapPercent));
        out.put("rss", rssMb);
        out.put("external", externalMb);
        out.put(
                "system",
                map(
                        "used", Math.round((double) (total - free) / MB),
                        "total", Math.round((double) total / MB),
                        "free", Math.round((double) free / MB),
                        "usagePercent", systemPercent));
        out.put("message", high ? "Memory usage high" : "Memory usage normal");
        out.put("percentage", Math.round(usedMb * 100.0 / 512));
        out.put("usage", map("heapUsed", usedMb + "MB", "heapTotal", totalMb + "MB", "rss", rssMb + "MB"));
        return out;
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return m;
    }
}
