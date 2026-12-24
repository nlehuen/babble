package org.babblelang.testrunner;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Recursive {@link WatchService} directory monitor with dynamic subdirectory registration, ignore
 * filtering, debounce coalescing, and {@code OVERFLOW} rescan fallback ({@code BIP088-D8}).
 */
public final class DirectoryWatcher implements Closeable {

    public interface Listener {
        void onChanges(Set<Path> changedFiles, boolean overflow);
    }

    private static final Set<String> IGNORED_DIRS =
            Set.of(
                    "target",
                    ".git",
                    ".m2",
                    "node_modules",
                    "build",
                    "dist",
                    ".idea",
                    ".vscode",
                    ".gradle");

    private final Path rootDir;
    private final long debounceMs;
    private final Listener listener;
    private final WatchService watchService;
    private final Map<WatchKey, Path> keyToDir = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Thread thread;

    public DirectoryWatcher(Path rootDir, long debounceMs, Listener listener) throws IOException {
        this.rootDir = rootDir.toAbsolutePath().normalize();
        this.debounceMs = Math.max(20L, debounceMs);
        this.listener = listener;
        this.watchService = FileSystems.getDefault().newWatchService();
        registerTree(this.rootDir);
        this.thread = new Thread(this::watchLoop, "babble-test-watcher");
        this.thread.setDaemon(true);
    }

    public void start() {
        thread.start();
    }

    public int watchedDirectoryCount() {
        return keyToDir.size();
    }

    public Path rootDir() {
        return rootDir;
    }

    private void registerTree(Path start) throws IOException {
        if (!Files.isDirectory(start)) {
            return;
        }
        Files.walkFileTree(
                start,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (!dir.equals(rootDir) && isIgnoredDir(dir)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        registerDir(dir);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) {
                        return FileVisitResult.CONTINUE;
                    }
                });
    }

    private void registerDir(Path dir) {
        try {
            WatchKey key =
                    dir.register(
                            watchService,
                            StandardWatchEventKinds.ENTRY_CREATE,
                            StandardWatchEventKinds.ENTRY_MODIFY,
                            StandardWatchEventKinds.ENTRY_DELETE);
            keyToDir.put(key, dir);
        } catch (IOException ignored) {
            // Directory may have vanished concurrently.
        }
    }

    private void watchLoop() {
        Set<Path> pending = new LinkedHashSet<>();
        boolean pendingOverflow = false;
        long lastEventNs = 0L;

        while (!closed.get()) {
            try {
                WatchKey key;
                if (pending.isEmpty() && !pendingOverflow) {
                    key = watchService.poll(250L, TimeUnit.MILLISECONDS);
                } else {
                    long elapsedMs = (System.nanoTime() - lastEventNs) / 1_000_000L;
                    long remainingMs = Math.max(1L, debounceMs - elapsedMs);
                    key = watchService.poll(remainingMs, TimeUnit.MILLISECONDS);
                }

                if (key != null) {
                    Path dir = keyToDir.get(key);
                    for (WatchEvent<?> event : key.pollEvents()) {
                        WatchEvent.Kind<?> kind = event.kind();
                        if (kind == StandardWatchEventKinds.OVERFLOW) {
                            pendingOverflow = true;
                            lastEventNs = System.nanoTime();
                            try {
                                registerTree(rootDir);
                            } catch (IOException ignored) {
                                // Best-effort rescan.
                            }
                            continue;
                        }
                        if (dir == null) {
                            continue;
                        }
                        @SuppressWarnings("unchecked")
                        WatchEvent<Path> pathEvent = (WatchEvent<Path>) event;
                        Path child = dir.resolve(pathEvent.context()).toAbsolutePath().normalize();
                        if (isIgnoredPath(child)) {
                            continue;
                        }
                        if (kind == StandardWatchEventKinds.ENTRY_CREATE
                                && Files.isDirectory(child)) {
                            try {
                                registerTree(child);
                            } catch (IOException ignored) {
                                // Best-effort subdir registration.
                            }
                        }
                        if (isRelevantFile(child)) {
                            pending.add(child);
                            lastEventNs = System.nanoTime();
                        }
                    }
                    boolean valid = key.reset();
                    if (!valid) {
                        keyToDir.remove(key);
                    }
                } else if (!pending.isEmpty() || pendingOverflow) {
                    long elapsedMs = (System.nanoTime() - lastEventNs) / 1_000_000L;
                    if (elapsedMs >= debounceMs) {
                        Set<Path> batch = Set.copyOf(pending);
                        boolean overflow = pendingOverflow;
                        pending.clear();
                        pendingOverflow = false;
                        try {
                            listener.onChanges(batch, overflow);
                        } catch (Throwable ignored) {
                            // Keep watcher alive even if a listener callback throws.
                        }
                    }
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            } catch (java.nio.file.ClosedWatchServiceException cwse) {
                break;
            }
        }
    }

    private boolean isIgnoredDir(Path dir) {
        Path name = dir.getFileName();
        if (name == null) {
            return false;
        }
        String s = name.toString();
        return IGNORED_DIRS.contains(s) || (s.startsWith(".") && !s.equals("."));
    }

    private boolean isIgnoredPath(Path path) {
        Path rel = TestDiscovery.safeRelativize(rootDir, path);
        for (Path part : rel) {
            String s = part.toString();
            if (IGNORED_DIRS.contains(s)) {
                return true;
            }
        }
        Path fileName = path.getFileName();
        if (fileName == null) {
            return false;
        }
        String n = fileName.toString();
        return n.endsWith(".swp")
                || n.endsWith(".swo")
                || n.endsWith(".tmp")
                || n.endsWith("~")
                || n.startsWith(".#")
                || n.equals(".DS_Store");
    }

    private static boolean isRelevantFile(Path path) {
        Path fileName = path.getFileName();
        if (fileName == null) {
            return false;
        }
        String n = fileName.toString();
        return n.endsWith(".ba")
                || n.equals("babble-test.json")
                || n.endsWith(".snap")
                || n.endsWith(".bin")
                || Files.isDirectory(path);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            watchService.close();
        } catch (IOException ignored) {
            // Already closed.
        }
        thread.interrupt();
    }
}
