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

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Test with pattern expansion.
**/
public class ExpandPatternsTest {

    @Test
    public void noExpansion() {
        assertExpandPatterns("foo", "foo");
    }

    @Test
    public void oneExpansion() {
        assertExpandPatterns("**/foo", "foo", "**/foo");
    }

    @Test
    public void twoExpansion() {
        assertExpandPatterns("**/foo/**", "foo", "**/foo", "foo/**", "**/foo/**");
    }

    @Test
    public void groupExpansion() {
        // The alternatives of a group are expanded in the group: they don't multiply each other
        assertExpandPatterns("{**/node_modules/**,**/.git/**,**/bower_components/**}",
                "{node_modules,node_modules/**,**/node_modules,**/node_modules/**,"
                        + ".git,.git/**,**/.git,**/.git/**,"
                        + "bower_components,bower_components/**,**/bower_components,**/bower_components/**}");
        assertExpandPatterns("**/{a,b}/**", "{a,b}", "{a,b}/**", "**/{a,b}", "**/{a,b}/**");
        // A comma or a brace in a bracket expression is no part of a group
        assertExpandPatterns("{**/[,}]x,y}", "{[,}]x,**/[,}]x,y}");
    }

    @Test
    public void manyAlternativesOfAGroupStillMatchAtTheRoot() {
        // As the folders which a language server leaves out: more than twelve optional directories in all
        String folders = "{**/node_modules/**,**/.git/**,**/bower_components/**,**/dist/**,**/out/**,**/build/**,"
                + "**/target/**}";
        String extensions = "{**/*.c,**/*.h,**/*.cpp,**/*.hpp,**/*.cc,**/*.cxx,**/*.hxx,**/*.hh,**/*.ino,**/*.m,"
                + "**/*.mm,**/*.inl,**/*.ipp,**/*.tpp}";

        assertEquals(1, PathPatternMatcher.expandPatterns(folders).size());
        assertTrue(new PathPatternMatcher(folders, null).matches(Path.of("target/x.class")));
        assertTrue(new PathPatternMatcher(folders, null).matches(Path.of("a/target/x.class")));
        assertTrue(new PathPatternMatcher(extensions, null).matches(Path.of("main.tpp")));
        assertTrue(new PathPatternMatcher(extensions, null).matches(Path.of("src/main.tpp")));
    }

    @Test
    public void manyRecursiveDirectoriesGiveABoundedNumberOfPatterns() {
        // As a language server may give: twenty optional directories would give a million patterns
        String pattern = "**/a" + "/**/a".repeat(19);
        int optional = PathPatternMatcher.MAX_OPTIONAL_DIRECTORIES;

        List<String> expanded = PathPatternMatcher.expandPatterns(pattern);

        assertEquals(1 << optional, expanded.size());
        assertTrue(expanded.contains(pattern));
        // The first ones also stand for no directory, the later ones for at least one
        String later = "/**/a".repeat(20 - optional);
        assertTrue(expanded.contains("a" + "/a".repeat(optional - 1) + later));
        assertTrue(new PathPatternMatcher(pattern, null).matches(
                Path.of("a" + "/a".repeat(optional - 1) + "/x/a".repeat(20 - optional))));
        assertFalse(new PathPatternMatcher(pattern, null).matches(Path.of("a" + "/a".repeat(19))));
    }

    @Test
    public void anAlternativeWithManyOptionalDirectoriesDoesNotMultiplyWithThoseOutsideItsGroup() {
        // A group of 4097 alternatives, copied into each of 4096 patterns, would be 704 million characters
        String pattern = "**/a" + "/**/a".repeat(11) + "/{**/b" + "/**/b".repeat(11) + ",c}";

        List<String> expanded = PathPatternMatcher.expandPatterns(pattern);

        long size = expanded.stream().mapToLong(String::length).sum();
        assertTrue(size + " characters", size <= (long) PathPatternMatcher.MAX_EXPANSION * pattern.length());
        assertTrue(new PathPatternMatcher(pattern, null).matches(Path.of("x/a" + "/x/a".repeat(11) + "/c")));
    }

    @Test
    public void upToTheMaximumAllOptionalDirectoriesStandForNoDirectory() {
        int optional = PathPatternMatcher.MAX_OPTIONAL_DIRECTORIES;
        String atTheMaximum = "**/a" + "/**/a".repeat(optional - 1);
        String aboveIt = "**/a" + "/**/a".repeat(optional);

        assertTrue(new PathPatternMatcher(atTheMaximum, null).matches(Path.of("a" + "/a".repeat(optional - 1))));
        assertFalse(new PathPatternMatcher(aboveIt, null).matches(Path.of("a" + "/a".repeat(optional))));
        assertTrue(new PathPatternMatcher(aboveIt, null).matches(Path.of("a" + "/a".repeat(optional - 1) + "/x/a")));
    }

    private static void assertExpandPatterns(String pattern, String... expectedPatterns) {
        List<String> actual = PathPatternMatcher.expandPatterns(pattern);
        Collections.sort(actual);
        List<String> expected = Arrays.asList(expectedPatterns);
        Collections.sort(expected);
        assertArrayEquals("'" + pattern + "' pattern expansion should match [\"" + String.join("\",\"", actual) + "\"]",
                actual.toArray(new String[0]), expected.toArray(new String[0]));
    }
}
