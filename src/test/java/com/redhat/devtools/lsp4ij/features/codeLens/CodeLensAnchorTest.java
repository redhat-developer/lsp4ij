/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeLens;

import com.intellij.codeInsight.codeVision.CodeVisionAnchorKind;
import com.intellij.codeInsight.codeVision.CodeVisionProvider;
import com.intellij.codeInsight.codeVision.CodeVisionProviderFactory;
import com.intellij.codeInsight.codeVision.CodeVisionState;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import org.eclipse.lsp4j.CodeLens;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The code lenses of a language server show above their line by default, and at the end of their line when the
 * language server asks, as its client configuration does with {@code codeLens.position} (#781).
 */
public class CodeLensAnchorTest extends LSPCodeInsightFixtureTestCase {

    private MockLanguageServerDefinition definition;

    public CodeLensAnchorTest() {
        super("*.foo");
        setClientConfigurable(true);
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        definition = super.createServerDefinition(clientConfigurable);
        return definition;
    }

    public void testTheCodeLensesShowAboveTheirLineByDefault() {
        assertEquals(List.of("LSPCodeLensProvider", "LSPCodeLensProvider0"), providersOfTheCodeLenses());
        assertEquals(CodeVisionAnchorKind.Top, defaultAnchorOf("LSPCodeLensProvider0"));
    }

    public void testTheClientConfigurationShowsTheCodeLensesAtTheEndOfTheirLine() {
        Objects.requireNonNull(definition.getLanguageServerClientConfiguration()).codeLens.position = "right";

        assertEquals(List.of("LSPCodeLensProviderRight", "LSPCodeLensProviderRight0"), providersOfTheCodeLenses());
        assertEquals(CodeVisionAnchorKind.Right, defaultAnchorOf("LSPCodeLensProviderRight"));
        assertEquals(CodeVisionAnchorKind.Right, defaultAnchorOf("LSPCodeLensProviderRight0"));
    }

    /**
     * Returns the ids of the Code Vision providers of the code lenses of a file with two code lenses on its first line,
     * which place them.
     */
    private @NotNull List<String> providersOfTheCodeLenses() {
        var range = new Range(new Position(0, 0), new Position(0, 3));
        MockLanguageServer.INSTANCE.setCodeLens(List.of(
                new CodeLens(range, new Command("1 reference", "mock.references"), null),
                new CodeLens(range, new Command("Run", "mock.run"), null)));
        myFixture.configureByText("main.foo", "foo bar");
        var state = new AtomicReference<CodeVisionState>();
        PlatformTestUtil.waitWithEventsDispatching("the code lenses are computed", () -> {
            state.set(new LSPCodeLensProvider().computeCodeVision(myFixture.getEditor(), null));
            return state.get() instanceof CodeVisionState.Ready;
        }, SERVER_START_TIMEOUT_SECONDS);
        return ((CodeVisionState.Ready) state.get()).getResult().stream()
                .map(entry -> entry.getSecond().getProviderId())
                .toList();
    }

    private @NotNull CodeVisionAnchorKind defaultAnchorOf(@NotNull String providerId) {
        return CodeVisionProviderFactory.Companion.createAllProviders(myFixture.getProject()).stream()
                .filter(provider -> provider.getId().equals(providerId))
                .map(CodeVisionProvider::getDefaultAnchor)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no Code Vision provider " + providerId));
    }
}
