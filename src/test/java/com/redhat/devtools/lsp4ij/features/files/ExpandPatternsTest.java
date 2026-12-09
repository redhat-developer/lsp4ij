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
    public void sixExpansion() {
        assertExpandPatterns("{**/node_modules/**,**/.git/**,**/bower_components/**}",
                "{node_modules,.git,bower_components}",
                "{node_modules,.git,bower_components/**}",
                "{node_modules,.git,**/bower_components}",
                "{node_modules,.git,**/bower_components/**}",
                "{node_modules,.git/**,bower_components}",
                "{node_modules,.git/**,bower_components/**}",
                "{node_modules,.git/**,**/bower_components}",
                "{node_modules,.git/**,**/bower_components/**}",
                "{node_modules,**/.git,bower_components}",
                "{node_modules,**/.git,bower_components/**}",
                "{node_modules,**/.git,**/bower_components}",
                "{node_modules,**/.git,**/bower_components/**}",
                "{node_modules,**/.git/**,bower_components}",
                "{node_modules,**/.git/**,bower_components/**}",
                "{node_modules,**/.git/**,**/bower_components}",
                "{node_modules,**/.git/**,**/bower_components/**}",
                "{node_modules/**,.git,bower_components}",
                "{node_modules/**,.git,bower_components/**}",
                "{node_modules/**,.git,**/bower_components}",
                "{node_modules/**,.git,**/bower_components/**}",
                "{node_modules/**,.git/**,bower_components}",
                "{node_modules/**,.git/**,bower_components/**}",
                "{node_modules/**,.git/**,**/bower_components}",
                "{node_modules/**,.git/**,**/bower_components/**}",
                "{node_modules/**,**/.git,bower_components}",
                "{node_modules/**,**/.git,bower_components/**}",
                "{node_modules/**,**/.git,**/bower_components}",
                "{node_modules/**,**/.git,**/bower_components/**}",
                "{node_modules/**,**/.git/**,bower_components}",
                "{node_modules/**,**/.git/**,bower_components/**}",
                "{node_modules/**,**/.git/**,**/bower_components}",
                "{node_modules/**,**/.git/**,**/bower_components/**}",
                "{**/node_modules,.git,bower_components}",
                "{**/node_modules,.git,bower_components/**}",
                "{**/node_modules,.git,**/bower_components}",
                "{**/node_modules,.git,**/bower_components/**}",
                "{**/node_modules,.git/**,bower_components}",
                "{**/node_modules,.git/**,bower_components/**}",
                "{**/node_modules,.git/**,**/bower_components}",
                "{**/node_modules,.git/**,**/bower_components/**}",
                "{**/node_modules,**/.git,bower_components}",
                "{**/node_modules,**/.git,bower_components/**}",
                "{**/node_modules,**/.git,**/bower_components}",
                "{**/node_modules,**/.git,**/bower_components/**}",
                "{**/node_modules,**/.git/**,bower_components}",
                "{**/node_modules,**/.git/**,bower_components/**}",
                "{**/node_modules,**/.git/**,**/bower_components}",
                "{**/node_modules,**/.git/**,**/bower_components/**}",
                "{**/node_modules/**,.git,bower_components}",
                "{**/node_modules/**,.git,bower_components/**}",
                "{**/node_modules/**,.git,**/bower_components}",
                "{**/node_modules/**,.git,**/bower_components/**}",
                "{**/node_modules/**,.git/**,bower_components}",
                "{**/node_modules/**,.git/**,bower_components/**}",
                "{**/node_modules/**,.git/**,**/bower_components}",
                "{**/node_modules/**,.git/**,**/bower_components/**}",
                "{**/node_modules/**,**/.git,bower_components}",
                "{**/node_modules/**,**/.git,bower_components/**}",
                "{**/node_modules/**,**/.git,**/bower_components}",
                "{**/node_modules/**,**/.git,**/bower_components/**}",
                "{**/node_modules/**,**/.git/**,bower_components}",
                "{**/node_modules/**,**/.git/**,bower_components/**}",
                "{**/node_modules/**,**/.git/**,**/bower_components}",
                "{**/node_modules/**,**/.git/**,**/bower_components/**}");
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
