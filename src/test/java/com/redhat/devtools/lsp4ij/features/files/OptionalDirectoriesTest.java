/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.files;

import org.junit.Test;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The **&#47; and &#47;** of a glob pattern also stand for no directory, which Java's glob doesn't have, in one regular
 * expression as long as the pattern, whatever their number, also in the alternatives of a group.
 */
public class OptionalDirectoriesTest {

    @Test
    public void noOptionalDirectory() {
        assertMatches("foo", "foo");
        assertNoMatch("foo", "a/foo");
    }

    @Test
    public void oneOptionalDirectory() {
        assertMatches("**/foo", "foo", "a/foo", "a/b/foo");
        assertNoMatch("**/foo", "afoo");
    }

    @Test
    public void twoOptionalDirectories() {
        assertMatches("**/foo/**", "foo", "foo/x", "a/foo/x/y");
        assertNoMatch("**/foo/**", "foox");
        assertMatches("a/**/b", "a/b", "a/x/y/b");
    }

    @Test
    public void aStarBeforeAnOptionalDirectory() {
        // A * and an optional directory, not a ** and a /
        assertMatches("***/foo", "foo", "xfoo", "a/foo");
        assertMatches("a***/b", "axb", "ax/y/b");
        assertMatches("{***/foo,bar}", "foo", "bar");
        // As a pattern whose base fromPattern() takes off, with the / of its /**. An absolute base with its drive on
        // Windows, whose /path/to would have none
        Path base = Path.of("").toAbsolutePath().resolve("path").resolve("to");
        var matcher = PathPatternMatcher.fromPattern(base.toString().replace('\\', '/') + "/***/*.txt", null);
        assertTrue(matcher.matchesUnderBasePath(base.resolve("file.txt").toUri()));
        assertTrue(matcher.matchesUnderBasePath(base.resolve("sub").resolve("file.txt").toUri()));
    }

    @Test
    public void aPatternWithoutOptionalDirectoryMatchesAsJavasGlob() {
        var fileSystem = FileSystems.getDefault();
        for (String pattern : List.of("*.java", "src/*.java", "**", "**.java", "a?c", "[a-c]x", "[!a]x", "{a,b}/c",
                "{*.c,*.h}", "[a-]x", "[-a]x", "x.{a,b}+", "a.(b)")) {
            var glob = fileSystem.getPathMatcher("glob:" + pattern);
            var matcher = new PathPatternMatcher(pattern, null);
            for (String path : List.of("a.java", "src/a.java", "src/x/a.java", "abc", "ax", "bx", "-x", "a/c", "b/c",
                    "main.c", "main.h", "a", "a/b", "x.a+", "a.(b)", "a.b")) {
                assertEquals("'" + pattern + "' on " + path, glob.matches(Path.of(path)),
                        matcher.matches(Path.of(path)));
            }
        }
    }

    @Test
    public void optionalDirectoriesInTheAlternativesOfAGroup() {
        String folders = "{**/node_modules/**,**/.git/**,**/bower_components/**,**/dist/**,**/out/**,**/build/**,"
                + "**/target/**}";
        String extensions = "{**/*.c,**/*.h,**/*.cpp,**/*.hpp,**/*.cc,**/*.cxx,**/*.hxx,**/*.hh,**/*.ino,**/*.m,"
                + "**/*.mm,**/*.inl,**/*.ipp,**/*.tpp}";

        assertMatches(folders, "node_modules", "a/node_modules/b", ".git/x", "target/x.class", "a/target/x.class");
        assertNoMatch(folders, "targets/x.class");
        assertMatches(extensions, "main.tpp", "src/main.tpp", "main.c");
        assertMatches("**/{a,b}/**", "a", "b/x", "x/a");
    }

    @Test
    public void manyOptionalDirectoriesAllStandForNoDirectory() {
        // Every combination with and without a directory would give a million patterns
        String pattern = "**/a" + "/**/a".repeat(19);

        assertMatches(pattern, "a" + "/a".repeat(19), "x/a" + "/x/a".repeat(19),
                "a" + "/a".repeat(9) + "/x/y/a" + "/a".repeat(9));
        assertNoMatch(pattern, "a" + "/a".repeat(18));
        assertTrue(PathPatternMatcher.toRegex(pattern, false).length() < 10 * pattern.length());
    }

    @Test
    public void optionalDirectoriesOutsideAndInsideAGroup() {
        // As CodeRabbit gave on #2546: an expansion bounded by its number of patterns made some of them mandatory
        assertMatches("**/a" + "/**/a".repeat(11) + "/{c,h}", "a" + "/a".repeat(11) + "/c");
        assertMatches("**/{**/b" + "/**/b".repeat(11) + ",c}", "c", "x/c", "b" + "/b".repeat(11));
        String pattern = "**/a" + "/**/a".repeat(11) + "/{**/b" + "/**/b".repeat(11) + ",c}";
        assertMatches(pattern, "a" + "/a".repeat(11) + "/c", "a" + "/a".repeat(11) + "/b" + "/b".repeat(11));
        assertTrue(PathPatternMatcher.toRegex(pattern, false).length() < 10 * pattern.length());
    }

    @Test
    public void aCommaOrABraceInABracketExpressionIsNoPartOfAGroup() {
        assertMatches("{**/[,}]x,y}", ",x", "}x", "a/,x", "y");
        assertNoMatch("{**/[,}]x,y}", "x");
    }

    @Test
    public void anInvalidPatternMatchesNothing() {
        assertNoMatch("{a", "a");
        assertNoMatch("{a,{b}}", "b");
        assertNoMatch("[a", "a");
    }

    @Test
    public void theRegularExpressionOfAGlobIsTheOneOfJavasGlob() {
        assertEquals("^[^/]*\\.java$", PathPatternMatcher.toRegex("*.java", false));
        assertEquals("^(?:.*/)?src(?:/.*)?$", PathPatternMatcher.toRegex("**/src/**", false));
        // A - after the ! of a negation is no range
        assertEquals("^(?:(?:a)|(?:b))[[^/]&&[^-z]]\\+$", PathPatternMatcher.toRegex("{a,b}[!-z]+", false));
        assertEquals("^(?:.*\\\\)?a[^\\\\]$", PathPatternMatcher.toRegex("**/a?", true));
    }

    private static void assertMatches(String pattern, String... paths) {
        var matcher = new PathPatternMatcher(pattern, null);
        for (String path : paths) {
            assertTrue("'" + pattern + "' must match " + path, matcher.matches(Path.of(path)));
        }
    }

    private static void assertNoMatch(String pattern, String path) {
        assertFalse("'" + pattern + "' must not match " + path,
                new PathPatternMatcher(pattern, null).matches(Path.of(path)));
    }
}
