package org.babblelang.maven;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Deterministic {@code .ba} source discovery with Ant-style {@code includes}/{@code excludes} glob
 * patterns ({@code BIP055} §4.2–§4.3).
 */
final class SourceDiscovery {
    static final List<String> DEFAULT_INCLUDES = List.of("**/*.ba");

    private SourceDiscovery() {}

    /**
     * Walks {@code root} and returns lexicographically sorted POSIX-slash relative paths matching
     * at least one include pattern and none of the exclude patterns.
     */
    static List<String> discover(Path root, List<String> includes, List<String> excludes)
            throws IOException {
        if (root == null || !Files.isDirectory(root)) {
            return List.of();
        }
        List<Pattern> includePatterns =
                compilePatterns(
                        includes == null || includes.isEmpty() ? DEFAULT_INCLUDES : includes);
        List<Pattern> excludePatterns = compilePatterns(excludes == null ? List.of() : excludes);
        List<String> matched = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile)
                    .forEach(path -> {
                        String rel = toPosix(root.relativize(path));
                        if (matchesAny(rel, includePatterns) && !matchesAny(rel, excludePatterns)) {
                            matched.add(rel);
                        }
                    });
        }
        Collections.sort(matched);
        return matched;
    }

    static String toPosix(Path relativePath) {
        return relativePath.toString().replace(relativePath.getFileSystem().getSeparator(), "/");
    }

    static boolean matchesAntPattern(String relativePath, String pattern) {
        return compileAntPattern(pattern).matcher(relativePath).matches();
    }

    private static List<Pattern> compilePatterns(List<String> patterns) {
        List<Pattern> compiled = new ArrayList<>(patterns.size());
        for (String p : patterns) {
            if (p != null && !p.isBlank()) {
                compiled.add(compileAntPattern(p.trim()));
            }
        }
        return compiled;
    }

    private static boolean matchesAny(String path, List<Pattern> patterns) {
        for (Pattern pattern : patterns) {
            if (pattern.matcher(path).matches()) {
                return true;
            }
        }
        return false;
    }

    private static Pattern compileAntPattern(String rawPattern) {
        String pattern = rawPattern.replace('\\', '/');
        while (pattern.startsWith("/")) {
            pattern = pattern.substring(1);
        }
        StringBuilder regex = new StringBuilder("^");
        int i = 0;
        int len = pattern.length();
        while (i < len) {
            if (pattern.startsWith("**/", i)) {
                regex.append("(?:.*/)?");
                i += 3;
            } else if (pattern.startsWith("**", i)) {
                regex.append(".*");
                i += 2;
            } else {
                char ch = pattern.charAt(i++);
                if (ch == '*') {
                    regex.append("[^/]*");
                } else if (ch == '?') {
                    regex.append("[^/]");
                } else {
                    if ("\\.[]{}()+-^$|".indexOf(ch) >= 0) {
                        regex.append('\\');
                    }
                    regex.append(ch);
                }
            }
        }
        regex.append('$');
        return Pattern.compile(regex.toString());
    }
}
