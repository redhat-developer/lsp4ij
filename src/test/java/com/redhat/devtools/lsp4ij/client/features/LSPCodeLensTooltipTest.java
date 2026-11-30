/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/

package com.redhat.devtools.lsp4ij.client.features;

import com.intellij.codeInsight.codeVision.CodeVisionEntry;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import org.eclipse.lsp4j.CodeLens;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;

public class LSPCodeLensTooltipTest extends LSPCodeInsightFixtureTestCase {

    public LSPCodeLensTooltipTest() {
        super("*.ts");
    }

    private CodeVisionEntry createEntry(String commandId, String tooltip) {
        var file = myFixture.configureByText("test.ts", "hello world");
        var languageServer = awaitLanguageServers(file).get(0);
        var command = new Command("Run demo", commandId);
        command.setTooltip(tooltip);
        var range = new Range(new Position(0, 0), new Position(0, 5));
        var codeLens = new CodeLens(range, command, null);
        var context = new LSPCodeLensFeature.LSPCodeLensContext(file, languageServer);
        var codeLensFeature = languageServer.getClientFeatures().getCodeLensFeature();
        return codeLensFeature.createCodeVisionEntry(codeLens, "1", context);
    }

    public void testClickableWithTooltip() {
        CodeVisionEntry entry = createEntry("demo.run", "Test Tooltip");
        assertEquals("Test Tooltip", entry.getTooltip());
    }

    public void testClickableWithoutTooltip(){
        CodeVisionEntry entry = createEntry("demo.run", null);
        assertEquals("Run demo", entry.getTooltip());
    }

    public void testTextOnlyWithTooltip() {
        CodeVisionEntry entry = createEntry("", "Test Tooltip");
        assertEquals("Test Tooltip", entry.getTooltip());
    }

    public void testTextOnlyWithoutTooltip(){
        CodeVisionEntry entry = createEntry("", null);
        assertEquals("Run demo", entry.getTooltip());
    }

    public void testCodeLensWithoutCommand() {
        var file = myFixture.configureByText("test.ts", "hello world");
        var languageServer = awaitLanguageServers(file).get(0);
        var context = new LSPCodeLensFeature.LSPCodeLensContext(file, languageServer);

        var feature = new LSPCodeLensFeature() {
            @Override
            public String getText(CodeLens codeLens) {
                return "Test Tooltip";
            }

            @Override
            public boolean isClickable(CodeLens codeLens) {
                return false;
            }
        };

        // A code lens with a range only, without a command
        var codeLens = new CodeLens(new Range(new Position(0, 0), new Position(0, 5)));

        var entry = feature.createCodeVisionEntry(codeLens, "1", context);

        assertEquals("Test Tooltip", entry.getTooltip());
    }

}
