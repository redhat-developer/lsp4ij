/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client.features;

import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;

/**
 * Tests of {@link LSPDiagnosticFeature#getMessage(Diagnostic)} and {@link LSPDiagnosticFeature#getTooltip(Diagnostic)}
 * with a diagnostic message which is a {@link MarkupContent}.
 */
public class LSPDiagnosticMarkdownMessageTest extends LSPCodeInsightFixtureTestCase {

    public LSPDiagnosticMarkdownMessageTest() {
        super("*.ts");
    }

    public void testMarkdownMessageIsPlainText() {
        assertEquals("Hello world", getFeature().getMessage(markdown("Hello **world**")));
    }

    public void testEntitiesOfMarkdownMessageAreUnescapedInPlainText() {
        assertEquals("Type List<String> is not a & b",
                getFeature().getMessage(markdown("Type `List<String>` is not a & b")));
    }

    public void testPlainTextMessageIsKept() {
        assertEquals("Hello **world**", getFeature().getMessage(plainText("Hello **world**")));
    }

    public void testPlainTextMessageIsKeptInTooltip() {
        assertEquals("<html>Hello **world**<span style=\"font: italic;\"> demo</span></html>",
                getFeature().getTooltip(plainText("Hello **world**")));
    }

    public void testMarkdownMessageIsRenderedInTooltip() {
        assertEquals("<html>Hello <strong>world</strong><span style=\"font: italic;\"> demo</span></html>",
                getFeature().getTooltip(markdown("Hello **world**")));
    }

    public void testParagraphsOfMarkdownMessageAreKeptInTooltip() {
        assertEquals("<html><p>first</p>\n<p>second</p><span style=\"font: italic;\"> demo</span></html>",
                getFeature().getTooltip(markdown("first\n\nsecond")));
    }

    private LSPDiagnosticFeature getFeature() {
        var file = myFixture.configureByText("test.ts", "hello world");
        return awaitLanguageServers(file).get(0).getClientFeatures().getDiagnosticFeature();
    }

    private static Diagnostic markdown(String message) {
        return diagnostic(MarkupKind.MARKDOWN, message);
    }

    private static Diagnostic plainText(String message) {
        return diagnostic(MarkupKind.PLAINTEXT, message);
    }

    private static Diagnostic diagnostic(String kind, String message) {
        var diagnostic = new Diagnostic();
        diagnostic.setMessage(new MarkupContent(kind, message));
        diagnostic.setSource("demo");
        return diagnostic;
    }
}
