/*******************************************************************************
 * Copyright (c) 2019 Red Hat Inc. and others.
 * All rights reserved. This program and the accompanying materials
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.features.files;

import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.RelativePattern;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Path pattern matcher.
 */
public class PathPatternMatcher {

    private final @NotNull String pattern;
    private final @Nullable Path basePath;
    private List<PathMatcher> pathMatchers;
    public PathPatternMatcher(@NotNull String pattern,
                              @Nullable Path basePath) {
        this.pattern = pattern;
        this.basePath = basePath;
    }

    /**
     * Creates a PathPatternMatcher by automatically extracting the base path from the pattern.
     * <p>
     * The base path is the portion of the pattern before any glob characters (*, ?, [, {).
     * The pattern is then adjusted to be relative to this base path.
     *
     * @param fullPattern the glob pattern with optional absolute base path
     * @return a new PathPatternMatcher with extracted base path and relative pattern
     */
    public static @NotNull PathPatternMatcher fromPattern(@NotNull final String fullPattern,
                                                          @Nullable Path defaultBasePath) {
        // Find the first occurrence of glob characters: * ? [ {
        int firstGlobChar = findFirstGlobCharacter(fullPattern);

        if (firstGlobChar == -1) {
            // For literal patterns (no glob characters) that are relative (e.g., "node_modules"),
            // we assume they are relative to the workspace root. By setting defaultBasePath,
            // the FileSystemWatcherManager can relativize absolute file paths against it
            // and match the relative pattern correctly.
            Path patternPath = Paths.get(fullPattern.replace('\\', '/'));
            if (!patternPath.isAbsolute()) {
                return new PathPatternMatcher(fullPattern, defaultBasePath);
            }
            // No glob characters, treat entire string as pattern
            return new PathPatternMatcher(fullPattern, null);
        }

        if (firstGlobChar == 0) {
            // Pattern starts with a glob character (e.g., "**/*.rs")
            return new PathPatternMatcher(fullPattern, defaultBasePath);
        }

        // Find the last path separator before the first glob character
        String beforeGlob = fullPattern.substring(0, firstGlobChar);

        // Support both forward slash and backslash
        int lastSeparator = Math.max(
                beforeGlob.lastIndexOf('/'),
                beforeGlob.lastIndexOf('\\')
        );

        if (lastSeparator == -1) {
            // No separator found before glob, no valid base path
            return new PathPatternMatcher(fullPattern, defaultBasePath);
        }

        // Extract base path (everything before the last separator before glob)
        String basePathStr = fullPattern.substring(0, lastSeparator);

        // Extract relative pattern (everything after the base path)
        // Skip the separator itself (lastSeparator + 1)
        String relativePattern = fullPattern.substring(lastSeparator + 1);

        try {
            // Normalize separators for Path
            Path extractedPath = Paths.get(basePathStr.replace('\\', '/'));
            // If the extracted base path is relative (e.g., "some" from "some/**/*.js"),
            // we resolve it against defaultBasePath so it can be compared against absolute paths.
            // Otherwise, absolute paths being tested won't match the relative base path prefix.
            Path basePath;
            if (extractedPath.isAbsolute()) {
                basePath = extractedPath;
            } else if (defaultBasePath != null) {
                basePath = defaultBasePath.resolve(extractedPath);
            } else {
                basePath = extractedPath;
            }
            // As the watched root, so that the paths under it match (e.g. "/a/b/../c/*.txt" matches "/a/c/x.txt")
            return new PathPatternMatcher(relativePattern, basePath.normalize());
        } catch (Exception e) {
            // If path creation fails, return with original pattern and no base
            return new PathPatternMatcher(fullPattern, defaultBasePath);
        }
    }

    /**
     * Creates a PathPatternMatcher for the given LSP relative pattern, whose pattern matches the paths relative to its
     * base: a workspace folder or a URI.
     *
     * @param relativePattern the relative pattern.
     * @return the matcher, with the base of the relative pattern as base path, and null if the pattern is blank or the
     * base isn't the URI of a path.
     */
    public static @Nullable PathPatternMatcher fromRelativePattern(@NotNull RelativePattern relativePattern) {
        String pattern = relativePattern.getPattern();
        if (StringUtils.isBlank(pattern)) {
            return null;
        }
        Path basePath = toBasePath(relativePattern.getBaseUri());
        return basePath != null ? new PathPatternMatcher(pattern, basePath) : null;
    }

    /**
     * Returns the path of the given base of an LSP relative pattern: a workspace folder or a URI.
     *
     * @param baseUri the base of the relative pattern.
     * @return the path of the base, and null if it isn't the URI of a path.
     */
    public static @Nullable Path toBasePath(@Nullable Either<WorkspaceFolder, String> baseUri) {
        if (baseUri == null) {
            return null;
        }
        String baseDir = null;
        if (baseUri.isRight()) {
            baseDir = baseUri.getRight();
        } else if (baseUri.isLeft()) {
            var workspaceFolder = baseUri.getLeft();
            baseDir = workspaceFolder != null ? workspaceFolder.getUri() : null;
        }
        if (StringUtils.isBlank(baseDir)) {
            return null;
        }
        try {
            return Paths.get(URI.create(baseDir));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Finds the index of the first glob metacharacter in the string.
     * Glob characters: * ? [ {
     *
     * @param pattern the pattern to search
     * @return the index of the first glob character, or -1 if none found
     */
    private static int findFirstGlobCharacter(@NotNull String pattern) {
        int minIndex = Integer.MAX_VALUE;

        int asterisk = pattern.indexOf('*');
        if (asterisk != -1 && asterisk < minIndex) {
            minIndex = asterisk;
        }

        int question = pattern.indexOf('?');
        if (question != -1 && question < minIndex) {
            minIndex = question;
        }

        int bracket = pattern.indexOf('[');
        if (bracket != -1 && bracket < minIndex) {
            minIndex = bracket;
        }

        int brace = pattern.indexOf('{');
        if (brace != -1 && brace < minIndex) {
            minIndex = brace;
        }

        return minIndex == Integer.MAX_VALUE ? -1 : minIndex;
    }

    /**
     * The number of **&#47; and &#47;** of a pattern, outside its groups, or of an alternative of a group, which also
     * stand for no directory. Each one doubles the patterns that a pattern is expanded to, and a language server gives
     * the patterns: those after the first twelve stand for at least one directory, so that a pattern gives at most
     * 4096 patterns instead of millions.
     */
    static final int MAX_OPTIONAL_DIRECTORIES = 12;

    /**
     * Expand the given pattern. ex: **&#47;foo -> foo, **&#47;foo. The alternatives of a group are expanded in the
     * group, ex: {**&#47;a,b} -> {a,**&#47;a,b}, so that the alternatives of a group don't multiply the patterns. Only
     * the first {@link #MAX_OPTIONAL_DIRECTORIES} **&#47; and &#47;** outside the groups, and of each alternative, are
     * expanded.
     *
     * @param pattern the pattern
     * @return the patterns that the given pattern is expanded to, or the given pattern alone if it has no optional
     * directory outside its groups.
     */
    static List<String> expandPatterns(String pattern) {
        return expandOptionalDirectories(expandGroups(pattern));
    }

    /**
     * Returns the given pattern with the optional directories of each alternative of its groups expanded in the group.
     * Java's glob doesn't nest groups, and a { or a , in a bracket expression is no part of a group.
     */
    private static String expandGroups(String pattern) {
        var result = new StringBuilder();
        boolean inBracket = false;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (inBracket || c == '[') {
                inBracket = c == '[' || c != ']';
                result.append(c);
                continue;
            }
            if (c != '{') {
                result.append(c);
                continue;
            }
            List<String> alternatives = new ArrayList<>();
            int start = i + 1;
            int end = -1;
            boolean inAlternativeBracket = false;
            for (int j = start; j < pattern.length() && end < 0; j++) {
                char d = pattern.charAt(j);
                if (inAlternativeBracket || d == '[') {
                    inAlternativeBracket = d == '[' || d != ']';
                } else if (d == ',' || d == '}') {
                    alternatives.add(pattern.substring(start, j));
                    start = j + 1;
                    end = d == '}' ? j : -1;
                }
            }
            if (end < 0) {
                // A group which isn't closed, which the glob then refuses: as it is written
                result.append(pattern, i, pattern.length());
                break;
            }
            Set<String> expanded = new LinkedHashSet<>();
            alternatives.forEach(alternative -> expanded.addAll(expandOptionalDirectories(alternative)));
            result.append('{').append(String.join(",", expanded)).append('}');
            i = end;
        }
        return result.toString();
    }

    private static List<String> expandOptionalDirectories(String pattern) {
        Parts parts = getParts(pattern);
        if (parts != null) {
            // tokenize pattern ex : **/foo/** --> [**/, foo, /**]
            List<String> expanded = new ArrayList<>();
            // generate combinations array with 0,1 according to the number of **/, /**, up to
            // MAX_OPTIONAL_DIRECTORIES of them
            // ex: **/foo/** (number=2) --> [[0, 0], [0, 1], [1, 0], [1, 1]
            List<int[]> combinations = generateCombinations(Math.min(parts.cols().size(), MAX_OPTIONAL_DIRECTORIES));
            for (int[] combination : combinations) {
                // Clone tokenized pattern (ex : [**/, foo, /**])
                List<String> expand = new ArrayList<>(parts.parts());
                for (int i = 0; i < combination.length; i++) {
                    // Loop for current combination (ex : [0, 1])
                    if (combination[i] == 0) {
                        // When 0,  replace **/, /** with ""
                        // ex : [**/, foo, /**] --> ["", foo, "/**"]
                        int col = parts.cols().get(i);
                        expand.set(col, "");
                    }
                }
                // ["", foo, "/**"] --> foo/**
                expanded.add(String.join("", expand));
            }
            return expanded;
        }
        return Collections.singletonList(pattern);
    }

    // The **/ and /** of the pattern outside its groups, whose alternatives expandGroups() expanded, and outside its
    // bracket expressions
    private static @Nullable Parts getParts(String pattern) {
        List<Integer> cols = new ArrayList<>();
        List<String> parts = new ArrayList<>();
        int from = 0;
        boolean inGroup = false;
        boolean inBracket = false;
        int i = 0;
        while (i < pattern.length()) {
            char c = pattern.charAt(i);
            if (inBracket || c == '[') {
                inBracket = c == '[' || c != ']';
            } else if (c == '{' || c == '}') {
                inGroup = c == '{';
            } else if (!inGroup && (pattern.startsWith("**/", i) || pattern.startsWith("/**", i))) {
                if (i > from) {
                    parts.add(pattern.substring(from, i));
                }
                cols.add(parts.size());
                parts.add(pattern.substring(i, i + 3));
                i += 3;
                from = i;
                continue;
            }
            i++;
        }
        if (cols.isEmpty()) {
            return null;
        }
        parts.add(pattern.substring(from));
        return new Parts(parts, cols);
    }

    public static List<int[]> generateCombinations(int N) {
        List<int[]> combinations = new ArrayList<>();
        generateCombinationsHelper(N, new int[N], 0, combinations);
        return combinations;
    }

    private static void generateCombinationsHelper(int N, int[] combination, int index, List<int[]> combinations) {
        if (index == N) {
            combinations.add(combination.clone());
        } else {
            combination[index] = 0;
            generateCombinationsHelper(N, combination, index + 1, combinations);
            combination[index] = 1;
            generateCombinationsHelper(N, combination, index + 1, combinations);
        }
    }

    public @NotNull String getPattern() {
        return pattern;
    }

    public @Nullable Path getBasePath() {
        return basePath;
    }

    public boolean matches(@NotNull URI uri) {
        return internalMatches(uri, null);
    }

    public boolean matches(@NotNull Path path) {
        return internalMatches(null, path);
    }

    /**
     * Returns true if the path of the given URI matches the pattern relative to the base path: the path must be under
     * the base path, and its path relative to it must match. Without a base path, the whole path must match.
     *
     * @param uri the URI.
     * @return true if the path of the given URI matches the pattern relative to the base path and false otherwise.
     */
    public boolean matchesUnderBasePath(@NotNull URI uri) {
        if (basePath == null) {
            return matches(uri);
        }
        try {
            Path path = Paths.get(uri);
            return path.startsWith(basePath) && matches(basePath.relativize(path));
        } catch (Exception e) {
            // A URI which isn't one of a path matches nothing
            return false;
        }
    }

    private boolean internalMatches(@Nullable URI uri,
                                    @Nullable Path path) {
        if (pattern.isEmpty()) {
            return false;
        }
        if (pathMatchers == null) {
            createPathMatchers();
        }
        try {
            path = path == null ? Paths.get(uri) : path;
            for (PathMatcher pathMatcher : pathMatchers) {
                try {
                    if (pathMatcher.matches(path)) {
                        return true;
                    }
                } catch (Exception e) {
                    // Do nothing
                }
            }
        } catch (Exception e) {
            // Do nothing
        }
        return false;
    }

    private synchronized void createPathMatchers() {
        if (pathMatchers != null) {
            return;
        }
        String glob = pattern.replace("\\", "/");
        // As Java NIO glob doesn't support **/, /** as optional
        // we need to expand the pattern, ex: **/foo -> foo, **/foo.
        List<String> expandedPatterns = expandPatterns(glob);
        List<PathMatcher> pathMatchers = new ArrayList<>();
        for (var expandedPattern : expandedPatterns) {
            try {
                PathMatcher pathMatcher = FileSystems.getDefault().getPathMatcher("glob:" + expandedPattern);
                pathMatchers.add(pathMatcher);
            } catch (Exception e) {
                // Do nothing
            }
        }
        this.pathMatchers = pathMatchers;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }

        if (obj instanceof PathPatternMatcher other) {
            if (!Objects.deepEquals(pathMatchers, other.pathMatchers)) {
                return false;
            }
            return Objects.equals(pattern, other.getPattern());
        }
        return false;
    }

    @Override
    public int hashCode() {
        // Matchers that are equal have equal patterns
        return pattern.hashCode();
    }

    record Parts(@NotNull List<String> parts, @NotNull List<Integer> cols) {
    }
}
