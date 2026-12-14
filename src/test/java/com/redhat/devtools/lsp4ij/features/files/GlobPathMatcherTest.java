/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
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

import org.junit.jupiter.api.Test;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The automaton of a glob matches the paths which the regular expression of {@link PathPatternMatcher#toRegex} matches,
 * as the file system compiles it, and in bounded time, also for a pattern with many {@code **}&#47;, whose regular
 * expression backtracks for minutes on a path which it doesn't match (#2547).
 */
class GlobPathMatcherTest {

    // The parts of the patterns which the comparison generates: the syntax of a glob, and characters with and without
    // case, outside the BMP, and a line terminator, which '.' of a regular expression doesn't match
    private static final String[] PATTERN_PARTS = {
            "a", "b", "A", "ä", "Ä", "İ", "i", ".", "𝒜", "*", "**", "?", "/", "**/", "/**", "[ab]", "[!a]", "[a-c]",
            "[A-Z]", "[-a]", "[^a]", "{a,b}", "{a/b,c}", "{,a}", "{a,**/b}", ",", "}", "\\*", "\\a", "\n", "[", "{",
            "\u00e9", "e\u0301", "[\u00e9]", "[\u00e9-\u00ea]", "[!\u00e9]"
    };
    // For each part of a pattern, texts which it matches or nearly does, which make the paths built from a pattern
    private static final Map<String, String[]> SAMPLES = Map.ofEntries(
            Map.entry("a", new String[]{"a", "A", "b"}), Map.entry("b", new String[]{"b"}), Map.entry("A", new String[]{"A", "a"}),
            Map.entry("ä", new String[]{"ä", "Ä"}), Map.entry("Ä", new String[]{"Ä", "ä"}), Map.entry("İ", new String[]{"İ", "i", "I"}),
            Map.entry("i", new String[]{"i", "I", "İ"}), Map.entry(".", new String[]{".", "x"}), Map.entry("𝒜", new String[]{"𝒜"}),
            Map.entry("*", new String[]{"", "a", "ab", ".x", "a/b"}), Map.entry("**", new String[]{"", "a", "a/b"}),
            Map.entry("?", new String[]{"a", "b", "/", ""}), Map.entry("/", new String[]{"/"}),
            Map.entry("**/", new String[]{"", "a/", "a/b/", "a"}), Map.entry("/**", new String[]{"", "/a", "/a/b", "a"}),
            Map.entry("[ab]", new String[]{"a", "b", "c"}), Map.entry("[!a]", new String[]{"b", "a", "/"}),
            Map.entry("[a-c]", new String[]{"b", "d", "B"}), Map.entry("[A-Z]", new String[]{"Q", "q"}),
            Map.entry("[-a]", new String[]{"-", "a", "b"}), Map.entry("[^a]", new String[]{"^", "a", "b"}),
            Map.entry("{a,b}", new String[]{"a", "b", "c"}), Map.entry("{a/b,c}", new String[]{"a/b", "c", "a"}),
            Map.entry("{,a}", new String[]{"", "a"}), Map.entry("{a,**/b}", new String[]{"a", "b", "x/y/b"}),
            Map.entry(",", new String[]{","}), Map.entry("}", new String[]{"}"}), Map.entry("\\*", new String[]{"*", "a"}),
            Map.entry("\\a", new String[]{"a"}), Map.entry("\n", new String[]{"\n", "a"}),
            Map.entry("[", new String[]{"["}), Map.entry("{", new String[]{"{"}),
            Map.entry("\u00e9", new String[]{"\u00e9", "e\u0301", "e"}), Map.entry("e\u0301", new String[]{"e\u0301", "\u00e9"}),
            Map.entry("[\u00e9]", new String[]{"\u00e9", "e\u0301", "e"}),
            Map.entry("[\u00e9-\u00ea]", new String[]{"\u00ea", "e\u0302", "e\u0301", "e"}),
            Map.entry("[!\u00e9]", new String[]{"\u00e9", "e\u0301", "e", "e\u0302"}));
    // The segments of the paths which the comparison generates
    private static final String[] PATH_SEGMENTS = {
            "a", "b", "A", "ab", "aa", "x.a", ".", "ä", "Ä", "İ", "i", "b,c", "{a}", "*", "𝒜", "a\nb", "a/b", "",
            "caf\u00e9", "cafe\u0301", "A\u0308"
    };

    @Test
    void theAutomatonMatchesWhatTheRegularExpressionMatches() {
        compare(false, false);
    }

    @Test
    void theAutomatonMatchesWhatTheRegularExpressionMatchesOnWindowsIgnoringCase() {
        compare(true, false);
    }

    @Test
    void theAutomatonMatchesWhatTheRegularExpressionMatchesOnMacOSWithCanonicalEquivalence() {
        compare(false, true);
    }

    @Test
    void onMacOSAComposedCharacterMatchesItsDecomposedForm() {
        var composed = GlobPathMatcher.compile("**/caf\u00e9.md", false, true);
        var decomposed = GlobPathMatcher.compile("**/cafe\u0301.md", false, true);
        var question = GlobPathMatcher.compile("caf?", false, true);
        var questions = GlobPathMatcher.compile("caf??", false, true);
        for (String path : List.of("d/caf\u00e9.md", "d/cafe\u0301.md")) {
            assertTrue(composed.matches(path), path);
            assertTrue(decomposed.matches(path), path);
        }
        // As one character in the composed form, and as e and its accent in the decomposed form
        assertTrue(question.matches("cafe\u0301"));
        assertTrue(questions.matches("cafe\u0301"));
        assertFalse(GlobPathMatcher.compile("caf???", false, true).matches("cafe\u0301"));
        // A literal e followed by a wildcard matches the e of a decomposed é, as CANON_EQ does, and both forms of a name
        // alike, which CANON_EQ doesn't
        var wildcard = GlobPathMatcher.compile("**/cafe*.md", false, true);
        for (String path : List.of("d/cafe\u0301.md", "d/caf\u00e9.md")) {
            assertTrue(wildcard.matches(path), path);
        }
        assertFalse(GlobPathMatcher.compile("**/cafe*.md", false, false).matches("d/caf\u00e9.md"));
        // A character with a combining mark which has no composed form, which a class of CANON_EQ doesn't match
        assertTrue(GlobPathMatcher.compile("*.txt", false, true).matches("x\u0301.txt"));
        // Not on another file system, whose matching is by code point
        assertFalse(GlobPathMatcher.compile("caf\u00e9", false, false).matches("cafe\u0301"));
    }

    @Test
    void onMacOSABracketExpressionAndAQuestionMarkReadAWholeCharacter() {
        // A member of a bracket expression is a whole character, as for CANON_EQ: [é] matches é, not e
        var member = GlobPathMatcher.compile("[\u00e9]", false, true);
        var range = GlobPathMatcher.compile("[\u00e9-\u00ea]", false, true);
        var notMember = GlobPathMatcher.compile("[!\u00e9]*", false, true);
        for (String path : List.of("\u00e9", "e\u0301")) {
            assertTrue(member.matches(path), path);
            assertTrue(range.matches(path), path);
            assertFalse(notMember.matches(path), path);
        }
        assertTrue(range.matches("\u00ea"));
        assertTrue(range.matches("e\u0302"));
        assertFalse(member.matches("e"));
        assertFalse(range.matches("e"));
        assertTrue(notMember.matches("e"));
        assertTrue(notMember.matches("e\u0302"));
        // ? reads a whole character in one segment as the e of an é is read in the other, in either form of each name
        var mixed = GlobPathMatcher.compile("caf?/cafe*", false, true);
        for (String first : List.of("caf\u00e9", "cafe\u0301")) {
            for (String second : List.of("caf\u00e9", "cafe\u0301")) {
                assertTrue(mixed.matches(first + "/" + second), first + "/" + second);
            }
        }
        // A Hangul syllable, whose decomposed form is its jamo, which aren't combining marks
        var syllable = GlobPathMatcher.compile("?", false, true);
        assertTrue(syllable.matches("\uac00"));
        assertTrue(syllable.matches("\u1100\u1161"));
        // á followed by a combining cedilla, whose decomposed form puts the cedilla before the acute accent: as CANON_EQ
        // matches it, in its composed form, and in its decomposed form too
        var cedilla = GlobPathMatcher.compile("?\u0327", false, true);
        for (String path : List.of("a\u0301\u0327", "\u00e1\u0327", "a\u0327\u0301")) {
            assertTrue(cedilla.matches(path), path);
        }
        // Not on another file system, whose matching is by code point
        assertFalse(GlobPathMatcher.compile("[\u00e9]", false, false).matches("e\u0301"));
        assertTrue(GlobPathMatcher.compile("[\u00e9-\u00ea]", false, false).matches("\u00ea"));
    }

    @Test
    void aPatternWithManyOptionalDirectoriesMatchesInBoundedTime() {
        String pattern = "**/a" + "/**/a".repeat(24);
        String mismatch = "a/".repeat(35) + "b";
        String match = "a/".repeat(35) + "a";
        var matcher = GlobPathMatcher.compile(pattern, false, false);

        // The regular expression of the pattern takes minutes for the path which doesn't match
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertFalse(matcher.matches(mismatch));
            assertTrue(matcher.matches(match));
        });
    }

    @Test
    void aPatternWithManyConsecutiveOptionalDirectoriesDoesNotOverflowTheStack() {
        String pattern = "**/".repeat(100_000) + "a";
        for (boolean canonical : new boolean[]{false, true}) {
            var matcher = GlobPathMatcher.compile(pattern, false, canonical);
            assertTrue(matcher.matches("a"));
            assertTrue(matcher.matches("x/y/a"));
            assertFalse(matcher.matches("b"));
        }
    }

    @Test
    void onMacOSAPatternWithManyBracketExpressionsCompilesInBoundedTime() {
        // Each bracket expression is read in its composed form alone, not with the rest of the pattern
        String pattern = "[a]".repeat(100_000);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            var matcher = GlobPathMatcher.compile(pattern, false, true);
            assertTrue(matcher.matches("a".repeat(100_000)));
            assertFalse(matcher.matches("b"));
        });
    }

    @Test
    void aPathPatternMatcherWithManyOptionalDirectoriesMatchesInBoundedTime() {
        var matcher = new PathPatternMatcher("**/a" + "/**/a".repeat(24), null);

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertFalse(matcher.matches(Path.of("a/".repeat(35) + "b")));
            assertTrue(matcher.matches(Path.of("a/".repeat(35) + "a")));
        });
    }

    @Test
    void aPathPatternMatcherMatchesCanonicallyEquivalentPathsAsTheFileSystemDoes() {
        // Alike on macOS, whose file system compiles the regular expression of a path matcher with CANON_EQ
        var path = Path.of("d", "cafe\u0301.md");
        boolean expected = FileSystems.getDefault().getPathMatcher("regex:.*caf\u00e9\\.md").matches(path);

        assertEquals(expected, new PathPatternMatcher("**/caf\u00e9.md", null).matches(path));
    }

    /**
     * Compares the automaton with the regular expression of many generated patterns on many generated paths, as the
     * given file system compiles it: an invalid pattern must be invalid for both. With canonical equivalence, the
     * automaton matches each path which the regular expression matches, and also the decomposed form of a name which
     * CANON_EQ matches in one form only (see {@link GlobPathMatcher#compile(String, boolean, boolean)}).
     */
    private static void compare(boolean dos, boolean canonical) {
        var random = new Random(2547);
        String separator = dos ? "\\" : "/";
        int flags = dos ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : canonical ? Pattern.CANON_EQ : 0;
        int compared = 0;
        int matched = 0;
        for (int p = 0; p < 4000; p++) {
            List<String> parts = new ArrayList<>();
            for (int i = 1 + random.nextInt(7); i > 0; i--) {
                parts.add(PATTERN_PARTS[random.nextInt(PATTERN_PARTS.length)]);
            }
            String glob = String.join("", parts);
            Pattern expected;
            try {
                expected = Pattern.compile(PathPatternMatcher.toRegex(glob, dos), flags);
            } catch (PatternSyntaxException e) {
                assertInvalid(glob, dos, canonical);
                continue;
            }
            var actual = GlobPathMatcher.compile(glob, dos, canonical);
            for (String path : paths(random, parts, separator)) {
                boolean matches = expected.matcher(path).matches();
                Supplier<String> message = () -> "the glob '" + glob + "' on '" + path + "' (dos: " + dos
                        + ", canonical: " + canonical + ")";
                if (canonical) {
                    if (matches) {
                        assertTrue(actual.matches(path), message);
                    }
                } else {
                    assertEquals(matches, actual.matches(path), message);
                }
                compared++;
                if (matches) {
                    matched++;
                }
            }
        }
        assertTrue(compared > 50_000, "compared " + compared);
        // Not only paths which match neither
        assertTrue(matched > 2_000, "matched " + matched + " of " + compared);
    }

    private static void assertInvalid(String glob, boolean dos, boolean canonical) {
        try {
            GlobPathMatcher.compile(glob, dos, canonical);
        } catch (PatternSyntaxException e) {
            return;
        }
        throw new AssertionError("the glob '" + glob + "' is invalid for the regular expression, but not for the automaton");
    }

    /**
     * Returns paths to compare a pattern on: ones built from its parts, which it matches or nearly does, and others.
     */
    private static List<String> paths(Random random, List<String> parts, String separator) {
        List<String> paths = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            var path = new StringBuilder();
            for (String part : parts) {
                String[] samples = SAMPLES.get(part);
                path.append(samples[random.nextInt(samples.length)]);
            }
            paths.add(path.toString().replace("/", separator));
        }
        for (int i = 0; i < 10; i++) {
            paths.add(generate(random, PATH_SEGMENTS, random.nextInt(6), separator).replace("/", separator));
        }
        return paths;
    }

    private static String generate(Random random, String[] parts, int count, String joiner) {
        var text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                text.append(joiner);
            }
            text.append(parts[random.nextInt(parts.length)]);
        }
        return text.toString();
    }
}
