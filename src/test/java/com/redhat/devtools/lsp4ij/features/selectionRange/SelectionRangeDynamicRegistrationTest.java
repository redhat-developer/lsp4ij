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
package com.redhat.devtools.lsp4ij.features.selectionRange;

import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.Registration;
import org.eclipse.lsp4j.RegistrationParams;
import org.eclipse.lsp4j.SelectionRangeRegistrationOptions;
import org.eclipse.lsp4j.Unregistration;
import org.eclipse.lsp4j.UnregistrationParams;
import org.eclipse.lsp4j.jsonrpc.messages.Either;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * A language server that registers {@code textDocument/selectionRange} dynamically, as jdtls does once LSP4IJ announces
 * the dynamic registration of selection ranges (#2242), instead of in its static capabilities: jdtls sends the
 * registration without register options.
 */
public class SelectionRangeDynamicRegistrationTest extends LSPCodeInsightFixtureTestCase {

    public SelectionRangeDynamicRegistrationTest() {
        super("*.foo");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The capabilities of the mock language server, without the static selection range provider of its defaults, as
        // jdtls's are once it registers selection ranges dynamically
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setSelectionRangeProvider((Either<Boolean, SelectionRangeRegistrationOptions>) null);
            return capabilities;
        });
    }

    public void testASelectionRangeRegistrationWithoutRegisterOptionsEnablesSelectionRangesUntilItIsUnregistered() throws Exception {
        var file = myFixture.configureByText("main.foo", "main");
        // The bound only ends a hang
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(file, null, null)
                .get(1, TimeUnit.HOURS).get(0).getServerWrapper();
        var feature = wrapper.getClientFeatures().getSelectionRangeFeature();
        assertFalse("a server without a selection range provider must not support selection ranges",
                feature.isSelectionRangeSupported(file));

        var client = MockLanguageServer.INSTANCE.getRemoteProxies().get(0);
        await(client.registerCapability(new RegistrationParams(List.of(
                new Registration("selection-range", "textDocument/selectionRange")))));
        PlatformTestUtil.waitWithEventsDispatching("the dynamic registration must enable selection ranges",
                () -> feature.isSelectionRangeSupported(file), 10);

        await(client.unregisterCapability(new UnregistrationParams(List.of(
                new Unregistration("selection-range", "textDocument/selectionRange")))));
        PlatformTestUtil.waitWithEventsDispatching("the unregistration must disable selection ranges",
                () -> !feature.isSelectionRangeSupported(file), 10);
    }

    private static void await(CompletableFuture<?> future) throws Exception {
        PlatformTestUtil.waitWithEventsDispatching("the client must answer", future::isDone, 10);
        future.get();
    }
}
