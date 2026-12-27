package org.babblelang.tests;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Enforces {@code docs/design/} BIP lifecycle folder organization, 1-to-1 sync with {@code
 * docs/design/README.md} index tables, valid Markdown BIP links across the repository, archived
 * banners, and path-free {@code BIP###} IDs in Java/ANTLR source comments.
 */
public class BipDocsConsistencyTestCase {

    private static final List<String> LIFECYCLE_FOLDERS =
            List.of(
                    "01-drafts",
                    "02-decided",
                    "03-in-progress",
                    "04-implemented",
                    "05-reference",
                    "06-archived");

    private static final Pattern BIP_FILE = Pattern.compile("^(bip(\\d{3,})_[a-z0-9_-]+\\.md)$");
    private static final Pattern MD_LINK = Pattern.compile("\\]\\(([^)#\\s]+)(?:#[^)\\s]*)?\\)");
    private static final Pattern ANY_BIP_FILENAME = Pattern.compile("bip\\d{3,}_[a-z0-9_-]+\\.md");
    private static final Pattern JAVA_BIP_PATH =
            Pattern.compile("docs/design/(?:0[1-6]-[a-z-]+/)?bip\\d{3,}_[a-z0-9_-]+\\.md");
    private static final Pattern INDEX_SECTION =
            Pattern.compile("^###\\s+.+?\\(`(0[1-6]-[a-z-]+)/`\\)\\s*$");
    private static final Pattern INDEX_ROW =
            Pattern.compile(
                    "^\\|\\s+\\*\\*(BIP\\d{3,})\\*\\*\\s+\\|\\s+\\[[^\\]]+\\]\\(([^)]+)\\)");

    private static final Set<String> IGNORED_DIRS =
            Set.of(".git", "target", "__pycache__", ".idea", ".vscode", "node_modules");
    private static final Set<String> JAVA_PATH_ALLOWLIST =
            Set.of("OptimizationZooTestCase.java", "BipDocsConsistencyTestCase.java");

    private record BipLocation(String folder, Path path) {
        String relInDesign() {
            return folder + "/" + path.getFileName();
        }
    }

    private static Path repoRoot() {
        return RepoPaths.resolve("docs/design").getParent().getParent();
    }

    private static Map<String, BipLocation> discoverBips(List<String> errors) throws IOException {
        Path designDir = RepoPaths.resolve("docs/design");
        Map<String, BipLocation> bips = new TreeMap<>();

        try (var entries = Files.list(designDir)) {
            for (Path entry : entries.sorted().toList()) {
                String name = entry.getFileName().toString();
                if (name.equals("README.md")) {
                    continue;
                }
                if (Files.isRegularFile(entry)) {
                    errors.add("Stray file at docs/design root: " + name);
                } else if (Files.isDirectory(entry) && !LIFECYCLE_FOLDERS.contains(name)) {
                    errors.add("Unexpected subdirectory under docs/design: " + name);
                }
            }
        }

        for (String folder : LIFECYCLE_FOLDERS) {
            Path sub = designDir.resolve(folder);
            if (!Files.isDirectory(sub)) {
                errors.add("Missing lifecycle folder: docs/design/" + folder);
                continue;
            }
            try (var entries = Files.list(sub)) {
                for (Path entry : entries.sorted().toList()) {
                    String name = entry.getFileName().toString();
                    if (name.equals(".gitkeep")) {
                        continue;
                    }
                    if (!Files.isRegularFile(entry)) {
                        errors.add(
                                "Unexpected non-file entry in docs/design/" + folder + ": " + name);
                        continue;
                    }
                    Matcher m = BIP_FILE.matcher(name);
                    if (!m.matches()) {
                        errors.add("Unexpected filename in docs/design/" + folder + ": " + name);
                        continue;
                    }
                    String bipId = "BIP" + m.group(2);
                    BipLocation prev = bips.putIfAbsent(bipId, new BipLocation(folder, entry));
                    if (prev != null) {
                        errors.add(
                                "Duplicate "
                                        + bipId
                                        + ": "
                                        + prev.relInDesign()
                                        + " and "
                                        + folder
                                        + "/"
                                        + name);
                    }
                }
            }
        }
        return bips;
    }

    @Test
    void allBipsLiveInValidLifecycleSubfoldersWithArchivedBanners() throws IOException {
        List<String> errors = new ArrayList<>();
        Map<String, BipLocation> bips = discoverBips(errors);
        Assertions.assertFalse(bips.isEmpty(), "Expected BIP files under docs/design/");

        for (Map.Entry<String, BipLocation> entry : bips.entrySet()) {
            if ("06-archived".equals(entry.getValue().folder())) {
                List<String> lines = Files.readAllLines(entry.getValue().path());
                List<String> head = lines.subList(0, Math.min(8, lines.size()));
                boolean hasNote = head.stream().anyMatch(l -> l.contains("> [!NOTE]"));
                boolean hasArchived = head.stream().anyMatch(l -> l.contains("Archived"));
                if (!hasNote || !hasArchived) {
                    errors.add(
                            entry.getKey()
                                    + " ("
                                    + entry.getValue().relInDesign()
                                    + ") is missing an Archived `> [!NOTE]` banner at the top");
                }
            }
        }

        Assertions.assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
    }

    @Test
    void readmeIndexMatchesLifecycleFolders() throws IOException {
        List<String> errors = new ArrayList<>();
        Map<String, BipLocation> bips = discoverBips(errors);
        Path readme = RepoPaths.resolve("docs/design/README.md");
        List<String> lines = Files.readAllLines(readme);

        Map<String, String> indexFolderByBip = new TreeMap<>();

        boolean inIndex = false;
        String currentFolder = null;

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int lineNo = i + 1;
            if (line.startsWith("## BIP index")) {
                inIndex = true;
                currentFolder = null;
                continue;
            }
            if (line.startsWith("## ")) {
                inIndex = false;
                currentFolder = null;
                continue;
            }

            if (inIndex) {
                Matcher sm = INDEX_SECTION.matcher(line);
                if (sm.matches()) {
                    currentFolder = sm.group(1);
                    continue;
                }
                Matcher rm = INDEX_ROW.matcher(line);
                if (rm.find() && currentFolder != null) {
                    String bipId = rm.group(1);
                    String link = rm.group(2);
                    if (indexFolderByBip.put(bipId, currentFolder) != null) {
                        errors.add(
                                "docs/design/README.md:"
                                        + lineNo
                                        + ": duplicate index row for "
                                        + bipId);
                    }
                    BipLocation loc = bips.get(bipId);
                    if (loc != null && !loc.relInDesign().equals(link)) {
                        errors.add(
                                "docs/design/README.md:"
                                        + lineNo
                                        + ": "
                                        + bipId
                                        + " links to '"
                                        + link
                                        + "', expected '"
                                        + loc.relInDesign()
                                        + "'");
                    }
                }
            }
        }

        for (Map.Entry<String, BipLocation> entry : bips.entrySet()) {
            String bipId = entry.getKey();
            BipLocation loc = entry.getValue();
            if (!loc.folder().equals(indexFolderByBip.get(bipId))) {
                errors.add(
                        "docs/design/README.md: "
                                + bipId
                                + " is in folder '"
                                + loc.folder()
                                + "' but index section is '"
                                + indexFolderByBip.get(bipId)
                                + "'");
            }
        }

        Set<String> extraIndex = new TreeSet<>(indexFolderByBip.keySet());
        extraIndex.removeAll(bips.keySet());
        for (String extra : extraIndex) {
            errors.add("docs/design/README.md: index lists missing " + extra);
        }

        Assertions.assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
    }

    @Test
    void allMarkdownBipLinksResolveAndJavaCommentsUsePathFreeBipIds() throws IOException {
        Path root = repoRoot();
        List<String> errors = new ArrayList<>();

        Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (!dir.equals(root)
                                && IGNORED_DIRS.contains(dir.getFileName().toString())) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                            throws IOException {
                        String name = file.getFileName().toString();
                        String rel = root.relativize(file).toString().replace('\\', '/');
                        if (name.endsWith(".md")) {
                            List<String> lines = Files.readAllLines(file);
                            for (int i = 0; i < lines.size(); i++) {
                                Matcher m = MD_LINK.matcher(lines.get(i));
                                while (m.find()) {
                                    String target = m.group(1);
                                    if (target.startsWith("http://")
                                            || target.startsWith("https://")
                                            || target.startsWith("mailto:")) {
                                        continue;
                                    }
                                    if (!ANY_BIP_FILENAME.matcher(target).find()) {
                                        continue;
                                    }
                                    Path resolved = file.getParent().resolve(target).normalize();
                                    if (!Files.isRegularFile(resolved)) {
                                        errors.add(
                                                rel
                                                        + ":"
                                                        + (i + 1)
                                                        + ": broken BIP link '"
                                                        + target
                                                        + "'");
                                    }
                                }
                            }
                        } else if ((name.endsWith(".java") || name.endsWith(".g4"))
                                && !JAVA_PATH_ALLOWLIST.contains(name)) {
                            List<String> lines = Files.readAllLines(file);
                            for (int i = 0; i < lines.size(); i++) {
                                Matcher m = JAVA_BIP_PATH.matcher(lines.get(i));
                                if (m.find()) {
                                    errors.add(
                                            rel
                                                    + ":"
                                                    + (i + 1)
                                                    + ": use path-free BIP### ID instead of '"
                                                    + m.group(0)
                                                    + "'");
                                }
                            }
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });

        Assertions.assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
    }
}
