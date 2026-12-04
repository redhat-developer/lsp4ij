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
package com.redhat.devtools.lsp4ij.server.capabilities;

import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.client.features.LSPSelectionRangeFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.DocumentFilter;
import org.eclipse.lsp4j.Registration;
import org.eclipse.lsp4j.RegistrationParams;
import org.eclipse.lsp4j.SelectionRangeRegistrationOptions;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * Base class of the tests of the document selectors of dynamic registrations: the mock language server, which the
 * {@code *.foo} files map to, has no static selection range provider, and a test registers selection ranges for the
 * documents of a selector.
 */
public abstract class DocumentSelectorFixtureTestCase extends LSPCodeInsightFixtureTestCase {

    /**
     * @param languageId the language id that the mapping of the {@code *.foo} files gives, and null for none.
     */
    protected DocumentSelectorFixtureTestCase(@Nullable String languageId) {
        super("*.foo");
        setLanguageId(languageId);
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // No static selection range provider, so that only the dynamic registration of the test enables selection ranges
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setSelectionRangeProvider((Either<Boolean, SelectionRangeRegistrationOptions>) null);
            return capabilities;
        });
    }

    protected static LSPSelectionRangeFeature selectionRangeFeature(PsiFile file) {
        var feature = awaitLanguageServers(file).get(0).getClientFeatures().getSelectionRangeFeature();
        assertFalse("a server without a selection range provider must not support selection ranges",
                feature.isSelectionRangeSupported(file));
        return feature;
    }

    /**
     * Registers selection ranges for the documents of each given filter, a registration each, which the client
     * installs in this order: once the feature is enabled for a file which only the last one matches, the others are
     * installed too.
     */
    protected static void register(DocumentFilter... filters) throws Exception {
        var registrations = Stream.of(filters)
                .map(filter -> {
                    var options = new SelectionRangeRegistrationOptions();
                    options.setDocumentSelector(List.of(filter));
                    return new Registration("selection-range-" + UUID.randomUUID(), "textDocument/selectionRange", options);
                })
                .toList();
        var client = MockLanguageServer.INSTANCE.getRemoteProxies().get(0);
        await(client.registerCapability(new RegistrationParams(registrations)));
    }

    protected static void awaitSupported(LSPSelectionRangeFeature feature, PsiFile file) {
        PlatformTestUtil.waitWithEventsDispatching("the registration must enable selection ranges for " + file.getName(),
                () -> feature.isSelectionRangeSupported(file), IN_MEMORY_TIMEOUT_SECONDS);
    }

    private static void await(CompletableFuture<?> future) throws Exception {
        PlatformTestUtil.waitWithEventsDispatching("the client must answer", future::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        future.get();
    }
}
