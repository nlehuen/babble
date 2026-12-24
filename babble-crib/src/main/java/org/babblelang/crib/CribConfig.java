package org.babblelang.crib;

import java.nio.file.Files;
import java.nio.file.Path;
import org.babblelang.common.TestOnly;

/**
 * Immutable configuration for the {@code -crib} HTTP server and its warm worker JVM pool ({@code
 * BIP041-D1}, {@code BIP041-D5}).
 */
public record CribConfig(
        String host,
        int port,
        int workers,
        long defaultTimeoutMs,
        long maxTimeoutMs,
        int maxRequestsPerWorker,
        int maxBodyBytes,
        String workerXmx,
        String workerMetaspace,
        boolean wasmEnabled,
        int maxPendingRequests,
        boolean probesEnabled,
        int maxProbes,
        int probeEventBudget,
        Path root,
        Path watchDir) {

    public static final String DEFAULT_HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 7331;
    public static final int DEFAULT_WORKERS = 1;
    public static final long DEFAULT_TIMEOUT_MS = 5_000L;
    public static final long DEFAULT_MAX_TIMEOUT_MS = 60_000L;
    public static final int DEFAULT_MAX_REQUESTS_PER_WORKER = 200;
    public static final int DEFAULT_MAX_BODY_BYTES = 1_048_576;
    public static final String DEFAULT_WORKER_XMX = "512m";
    public static final String DEFAULT_WORKER_METASPACE = "256m";
    public static final int DEFAULT_MAX_PROBES = 64;
    public static final int DEFAULT_PROBE_EVENT_BUDGET = 10_000;

    public static Path defaultRoot() {
        return Path.of("").toAbsolutePath().normalize();
    }

    public CribConfig {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("host must not be blank");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be in 0..65535: " + port);
        }
        if (workers < 1 || workers > 64) {
            throw new IllegalArgumentException("workers must be in 1..64: " + workers);
        }
        if (defaultTimeoutMs < 50) {
            throw new IllegalArgumentException("timeout must be >= 50 ms: " + defaultTimeoutMs);
        }
        if (maxTimeoutMs < defaultTimeoutMs) {
            throw new IllegalArgumentException(
                    "maxTimeoutMs ("
                            + maxTimeoutMs
                            + ") must be >= timeout ("
                            + defaultTimeoutMs
                            + ")");
        }
        if (maxRequestsPerWorker < 0) {
            throw new IllegalArgumentException(
                    "maxRequestsPerWorker must be >= 0: " + maxRequestsPerWorker);
        }
        if (maxBodyBytes < 1024) {
            throw new IllegalArgumentException("maxBodyBytes must be >= 1024: " + maxBodyBytes);
        }
        if (workerXmx == null || workerXmx.isBlank()) {
            throw new IllegalArgumentException("workerXmx must not be blank");
        }
        if (workerMetaspace == null || workerMetaspace.isBlank()) {
            throw new IllegalArgumentException("workerMetaspace must not be blank");
        }
        if (maxPendingRequests < 1) {
            throw new IllegalArgumentException(
                    "maxPendingRequests must be >= 1: " + maxPendingRequests);
        }
        if (maxProbes < 1) {
            throw new IllegalArgumentException("maxProbes must be >= 1: " + maxProbes);
        }
        if (probeEventBudget < 1) {
            throw new IllegalArgumentException(
                    "probeEventBudget must be >= 1: " + probeEventBudget);
        }
        root = (root == null ? defaultRoot() : root).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw new IllegalArgumentException("root must be an existing directory: " + root);
        }
        if (watchDir != null) {
            watchDir = watchDir.toAbsolutePath().normalize();
            if (!Files.isDirectory(watchDir)) {
                throw new IllegalArgumentException(
                        "watchDir must be an existing directory: " + watchDir);
            }
        }
    }

    /** A configuration without {@code --watch} enabled. */
    public CribConfig(
            String host,
            int port,
            int workers,
            long defaultTimeoutMs,
            long maxTimeoutMs,
            int maxRequestsPerWorker,
            int maxBodyBytes,
            String workerXmx,
            String workerMetaspace,
            boolean wasmEnabled,
            int maxPendingRequests,
            boolean probesEnabled,
            int maxProbes,
            int probeEventBudget,
            Path root) {
        this(
                host,
                port,
                workers,
                defaultTimeoutMs,
                maxTimeoutMs,
                maxRequestsPerWorker,
                maxBodyBytes,
                workerXmx,
                workerMetaspace,
                wasmEnabled,
                maxPendingRequests,
                probesEnabled,
                maxProbes,
                probeEventBudget,
                root,
                null);
    }

    /** A configuration with the default working directory as {@code --root}. */
    @TestOnly
    public CribConfig(
            String host,
            int port,
            int workers,
            long defaultTimeoutMs,
            long maxTimeoutMs,
            int maxRequestsPerWorker,
            int maxBodyBytes,
            String workerXmx,
            String workerMetaspace,
            boolean wasmEnabled,
            int maxPendingRequests,
            boolean probesEnabled,
            int maxProbes,
            int probeEventBudget) {
        this(
                host,
                port,
                workers,
                defaultTimeoutMs,
                maxTimeoutMs,
                maxRequestsPerWorker,
                maxBodyBytes,
                workerXmx,
                workerMetaspace,
                wasmEnabled,
                maxPendingRequests,
                probesEnabled,
                maxProbes,
                probeEventBudget,
                defaultRoot());
    }

    /** A configuration with probes enabled at their default limits ({@code BIP041-I5}). */
    @TestOnly
    public CribConfig(
            String host,
            int port,
            int workers,
            long defaultTimeoutMs,
            long maxTimeoutMs,
            int maxRequestsPerWorker,
            int maxBodyBytes,
            String workerXmx,
            String workerMetaspace,
            boolean wasmEnabled,
            int maxPendingRequests) {
        this(
                host,
                port,
                workers,
                defaultTimeoutMs,
                maxTimeoutMs,
                maxRequestsPerWorker,
                maxBodyBytes,
                workerXmx,
                workerMetaspace,
                wasmEnabled,
                maxPendingRequests,
                true,
                DEFAULT_MAX_PROBES,
                DEFAULT_PROBE_EVENT_BUDGET,
                defaultRoot());
    }

    public boolean isLoopbackHost() {
        String h = host.trim().toLowerCase(java.util.Locale.ROOT);
        return h.equals("127.0.0.1")
                || h.equals("localhost")
                || h.equals("::1")
                || h.equals("[::1]");
    }
}
