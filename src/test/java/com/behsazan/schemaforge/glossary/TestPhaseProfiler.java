package com.behsazan.schemaforge.glossary;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Callable;

/** Optional test-only phase timings. No effect unless schemaforge.test.phaseCsv is set. */
final class TestPhaseProfiler {
    private static final Object WRITE_LOCK = new Object();

    private TestPhaseProfiler() { }

    static java.util.function.BiConsumer<String, Long> observer() {
        return System.getProperty("schemaforge.test.phaseCsv", "").trim().isEmpty()
                ? null : TestPhaseProfiler::record;
    }

    static void record(String phase, long nanos) {
        String destination = System.getProperty("schemaforge.test.phaseCsv", "").trim();
        if (!destination.isEmpty()) append(destination, phase, nanos, "PASS");
    }

    static <T> T time(String phase, Callable<T> action) throws Exception {
        String destination = System.getProperty("schemaforge.test.phaseCsv", "").trim();
        if (destination.isEmpty()) {
            return action.call();
        }
        long start = System.nanoTime();
        String result = "PASS";
        try {
            return action.call();
        } catch (Exception | Error failure) {
            result = "FAIL";
            throw failure;
        } finally {
            long duration = System.nanoTime() - start;
            append(destination, phase, duration, result);
        }
    }

    private static void append(String destination, String phase, long nanos, String outcome) {
        Path file = Path.of(destination);
        synchronized (WRITE_LOCK) {
            try {
                Path parent = file.toAbsolutePath().getParent();
                if (parent != null) Files.createDirectories(parent);
                boolean header = !Files.exists(file) || Files.size(file) == 0;
                StringBuilder row = new StringBuilder();
                if (header) row.append("phase,elapsed_ms,outcome\n");
                row.append(csv(phase)).append(',').append(nanos / 1_000_000.0)
                        .append(',').append(outcome).append('\n');
                Files.writeString(file, row.toString(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                // Profiling may never cause a previously passing regression test to fail.
                System.err.println("SF_TEST_PROFILER_IO: " + e.getMessage());
            }
        }
    }

    private static String csv(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
}
