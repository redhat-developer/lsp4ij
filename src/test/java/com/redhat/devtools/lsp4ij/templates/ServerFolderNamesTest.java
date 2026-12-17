/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.templates;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The names of the folders of servers are valid on every OS, and unique also where the file system ignores the case.
 */
public class ServerFolderNamesTest {

    @Test
    public void aNameWhichWindowsReservesGetsAPrefix() {
        Set<String> used = new HashSet<>();
        assertEquals("_CON", ServerFolderNames.allocateUniqueFolderName("CON", used));
        assertEquals("_lpt1.server", ServerFolderNames.allocateUniqueFolderName("lpt1.server", used));
        assertEquals("a_b_c", ServerFolderNames.allocateUniqueFolderName("a/b:c", used));
        assertEquals("language-server", ServerFolderNames.allocateUniqueFolderName(" .. ", used));
    }

    @Test
    public void namesWhichDifferOnlyInTheirCaseGetASuffix() {
        Set<String> used = new HashSet<>();
        assertEquals("Foo", ServerFolderNames.allocateUniqueFolderName("Foo", used));
        assertEquals("foo (2)", ServerFolderNames.allocateUniqueFolderName("foo", used));
        assertEquals("FOO (3)", ServerFolderNames.allocateUniqueFolderName("FOO", used));
        // The composed and the decomposed é, which APFS takes for one name
        assertEquals("\u00e9t\u00e9", ServerFolderNames.allocateUniqueFolderName("\u00e9t\u00e9", used));
        assertEquals("\u00e9t\u00e9 (2)", ServerFolderNames.allocateUniqueFolderName("e\u0301te\u0301", used));
    }

    @Test
    public void aLongNameIsCutAtACharacterWithinTheBytesOfAFolderName() {
        Set<String> used = new HashSet<>();
        String name = "\u00e9".repeat(150) + "\uD83D\uDE00".repeat(50);

        String first = ServerFolderNames.allocateUniqueFolderName(name, used);
        String second = ServerFolderNames.allocateUniqueFolderName(name, used);

        assertEquals(ServerFolderNames.MAX_FOLDER_NAME_BYTES, first.getBytes(StandardCharsets.UTF_8).length);
        assertEquals("\u00e9".repeat(100), first);
        assertTrue(second, second.endsWith(" (2)"));
        assertTrue(second.getBytes(StandardCharsets.UTF_8).length <= ServerFolderNames.MAX_FOLDER_NAME_BYTES);
        String emoji = ServerFolderNames.allocateUniqueFolderName("a" + "\uD83D\uDE00".repeat(60), used);
        assertEquals("a surrogate pair isn't split", "a" + "\uD83D\uDE00".repeat(49), emoji);
    }
}
