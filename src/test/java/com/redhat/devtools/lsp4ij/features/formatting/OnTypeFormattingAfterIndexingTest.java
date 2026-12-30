/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.features.formatting;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.fixtures.LSPClientSideOnTypeFormattingFixtureTestCase;

import java.util.concurrent.TimeUnit;

/**
 * An on-type formatting test types once the IDE no longer indexes, also when an indexing starts after the set up of the
 * test, as IntelliJ 2026.3 does on a slow machine: LSP4IJ formats nothing while the IDE indexes, and the refresh of the
 * editors at the end of the indexing cancels the folding ranges which the test builds.
 */
public class OnTypeFormattingAfterIndexingTest extends LSPClientSideOnTypeFormattingFixtureTestCase {

    private static final int INDEXING_MS = 500;

    public OnTypeFormattingAfterIndexingTest() {
        super("*.ts");
    }

    public void testTheTestTypesOnceAnIndexingWhichStartsAfterItsSetUpEnds() {
        assertOnTypeFormatting(
                "test.ts",
                """
                        class A {
                        a: number;
                        // type }
                        """,
                """
                        class A {
                            a: number;
                        }
                        """,
                "[]",
                """
                        [{"startLine": 0, "startCharacter": 9, "endLine": 2, "endCharacter": 0}]
                        """,
                """
                        [{
                          "range": {"start": {"line": 1, "character": 0}, "end": {"line": 1, "character": 0}},
                          "newText": "    "
                        }]
                        """,
                clientConfiguration -> {
                    clientConfiguration.format.onTypeFormatting.clientSide.formatOnCloseBrace = true;
                    startAnIndexingWhichTheNextEventsEnd();
                }
        );
    }

    private void startAnIndexingWhichTheNextEventsEnd() {
        var manager = ProjectIndexingManager.getInstance(myFixture.getProject());
        manager.setIndexing(true);
        // The end of the indexing refreshes the editors of the files which a feature asked about meanwhile
        assertEquals(ExecuteLSPFeatureStatus.AFTER_INDEXING,
                ProjectIndexingManager.canExecuteLSPFeature(myFixture.getFile()));
        AppExecutorUtil.getAppScheduledExecutorService().schedule(() -> ApplicationManager.getApplication().invokeLater(
                () -> manager.setIndexing(false)), INDEXING_MS, TimeUnit.MILLISECONDS);
    }
}
