/*******************************************************************************
 * Copyright (c) 2027 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.server;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The debug options of one start of a language server, which the command of its plugin takes (#3077).
 */
public class JavaDebugRunTest extends BasePlatformTestCase {

    private static final String SERVER = "java-debug-run-server";
    private static final JavaDebugRun.Options OPTIONS = new JavaDebugRun.Options(5005, true);

    private final AtomicInteger uses = new AtomicInteger();

    public void testOnlyTheCommandOfTheLanguageServerWhichStartsHasThem() {
        try (var run = JavaDebugRun.begin(SERVER, OPTIONS, uses::incrementAndGet)) {
            assertEquals(1, command("another-server").size());
            assertFalse(run.isUsed());

            assertEquals("-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=5005", command(SERVER).get(1));
            assertTrue(run.isUsed());
            command(SERVER);
            assertEquals("it says so once", 1, uses.get());
        }
        assertEquals(1, command(SERVER).size());
    }

    public void testAStartWithoutThemUsesTheSettings() {
        try (var run = JavaDebugRun.begin(SERVER, null, uses::incrementAndGet)) {
            assertEquals(1, command(SERVER).size());
            assertTrue(run.isUsed());
        }
    }

    public void testAStartWhichMakesAnotherOneGoesOnWithItsOwn() {
        try (var outer = JavaDebugRun.begin(SERVER, OPTIONS, uses::incrementAndGet)) {
            try (var inner = JavaDebugRun.begin("another-server", null, () -> {
            })) {
                assertEquals(1, command("another-server").size());
                assertTrue(inner.isUsed());
            }
            assertFalse(outer.isUsed());
            assertEquals(2, command(SERVER).size());
        }
    }

    private List<String> command(String languageServerId) {
        return new JavaProcessCommandBuilder(getProject(), languageServerId).create();
    }
}
