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
import java.util.List;
import java.util.Objects;
import java.util.regex.PatternSyntaxException;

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
     * Returns the regular expression of the given glob pattern, as Java's glob translates it, but with each **&#47; and
     * &#47;** which also stands for no directory: **&#47;foo matches foo, and a&#47;**&#47;b matches a/b. Java's glob
     * has no optional directory, and every combination of the **&#47; and &#47;** of a pattern with and without a
     * directory doubles the patterns with each one, which a language server gives. As one regular expression, a pattern
     * stays as long as it is, whatever its number of optional directories, also in the alternatives of its groups. A
     * separator in a bracket expression, as of a **&#47; there, makes the pattern invalid, as in Java's glob.
     * <p>
     * A path is matched with {@link GlobPathMatcher}, which reads the pattern as this method does, and matches the
     * paths which this expression matches, in a time which doesn't grow with the backtracking of the engine of regular
     * expressions (#2547): this expression is what the tests compare it with.
     *
     * @param glob the pattern, with / as separator.
     * @param dos  true for a file system with \ as separator, whose paths the expression then matches.
     * @return the regular expression.
     * @throws PatternSyntaxException if the pattern isn't a valid glob.
     */
    static String toRegex(String glob, boolean dos) {
        String separator = dos ? "\\\\" : "/";
        String notSeparator = dos ? "[^\\\\]" : "[^/]";
        StringBuilder regex = new StringBuilder("^");
        boolean inGroup = false;
        int i = 0;
        while (i < glob.length()) {
            if (glob.startsWith("/**", i)) {
                // A separator and any directories, or nothing
                regex.append("(?:").append(separator).append(".*)?");
                i += 3;
                continue;
            }
            if (glob.startsWith("**/", i)) {
                // Any directories and a separator, or nothing
                regex.append("(?:.*").append(separator).append(")?");
                i += 3;
                continue;
            }
            char c = glob.charAt(i++);
            switch (c) {
                case '\\' -> {
                    if (i == glob.length()) {
                        throw new PatternSyntaxException("No character to escape", glob, i - 1);
                    }
                    char escaped = glob.charAt(i++);
                    if (GLOB_META_CHARS.indexOf(escaped) >= 0 || REGEX_META_CHARS.indexOf(escaped) >= 0) {
                        regex.append('\\');
                    }
                    regex.append(escaped);
                }
                case '/' -> regex.append(separator);
                case '[' -> i = appendBracketExpression(glob, i, dos, regex);
                case '{' -> {
                    if (inGroup) {
                        throw new PatternSyntaxException("Cannot nest groups", glob, i - 1);
                    }
                    regex.append("(?:(?:");
                    inGroup = true;
                }
                case '}' -> {
                    regex.append(inGroup ? "))" : "}");
                    inGroup = false;
                }
                case ',' -> regex.append(inGroup ? ")|(?:" : ",");
                case '*' -> {
                    // Not the first * of a **/, as in ***/, which is a * and an optional directory
                    if (i < glob.length() && glob.charAt(i) == '*' && !glob.startsWith("**/", i)) {
                        // Across directories
                        regex.append(".*");
                        i++;
                    } else {
                        regex.append(notSeparator).append('*');
                    }
                }
                case '?' -> regex.append(notSeparator);
                default -> {
                    if (REGEX_META_CHARS.indexOf(c) >= 0) {
                        regex.append('\\');
                    }
                    regex.append(c);
                }
            }
        }
        if (inGroup) {
            throw new PatternSyntaxException("Missing '}'", glob, i - 1);
        }
        return regex.append('$').toString();
    }

    private static final String REGEX_META_CHARS = ".^$+{[]|()";
    private static final String GLOB_META_CHARS = "\\*?[{";

    /**
     * Appends the bracket expression of the glob whose [ is before the given index, as Java's glob translates it, which
     * matches no separator, and returns the index after its ].
     */
    static int appendBracketExpression(String glob, int i, boolean dos, StringBuilder regex) {
        regex.append(dos ? "[[^\\\\]&&[" : "[[^/]&&[");
        if (charAt(glob, i) == '^') {
            // A ^ of the glob is no negation
            regex.append("\\^");
            i++;
        } else {
            if (charAt(glob, i) == '!') {
                regex.append('^');
                i++;
            }
            if (charAt(glob, i) == '-') {
                regex.append('-');
                i++;
            }
        }
        boolean hasRangeStart = false;
        char last = 0;
        char c = 0;
        while (i < glob.length()) {
            c = glob.charAt(i++);
            if (c == ']') {
                break;
            }
            if (c == '/' || (dos && c == '\\')) {
                throw new PatternSyntaxException("Explicit 'name separator' in class", glob, i - 1);
            }
            if (c == '\\' || c == '[' || c == '&' && charAt(glob, i) == '&') {
                regex.append('\\');
            }
            regex.append(c);
            if (c == '-') {
                if (!hasRangeStart) {
                    throw new PatternSyntaxException("Invalid range", glob, i - 1);
                }
                if ((c = charAt(glob, i++)) == 0 || c == ']') {
                    break;
                }
                if (c < last) {
                    throw new PatternSyntaxException("Invalid range", glob, i - 3);
                }
                regex.append(c);
                hasRangeStart = false;
            } else {
                hasRangeStart = true;
                last = c;
            }
        }
        if (c != ']') {
            throw new PatternSyntaxException("Missing ']'", glob, i - 1);
        }
        regex.append("]]");
        return i;
    }

    private static char charAt(String glob, int i) {
        return i < glob.length() ? glob.charAt(i) : 0;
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

    /**
     * Whether the file system matches canonically equivalent paths alike, as macOS does, which compiles the regular
     * expression of a path matcher with CANON_EQ: é matches e followed by a combining acute accent. Asked of the file
     * system once, when a pattern is first matched.
     */
    private static final class CanonicalPaths {
        static final boolean EQUIVALENT = FileSystems.getDefault().getPathMatcher("regex:\u00e9").matches(Path.of("e\u0301"));
    }

    private synchronized void createPathMatchers() {
        if (pathMatchers != null) {
            return;
        }
        String glob = pattern.replace("\\", "/");
        List<PathMatcher> pathMatchers = new ArrayList<>();
        try {
            // An automaton, whose **/ and /** also stand for no directory, which Java's glob doesn't have, and which
            // matches the paths that the regular expression of toRegex matches, as the file system compiles it, as
            // case-insensitive on Windows and canonically equivalent on macOS, without the backtracking of its engine
            // (#2547)
            boolean dos = "\\".equals(FileSystems.getDefault().getSeparator());
            pathMatchers.add(GlobPathMatcher.compile(glob, dos, CanonicalPaths.EQUIVALENT));
        } catch (Exception e) {
            // An invalid pattern matches nothing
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
}
