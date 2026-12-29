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
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.ide.actions.ShowSettingsUtilImpl;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * The settings open with the language server of an id selected, also among others of the same name, as Edit Server does
 * (#2924).
 */
public class LanguageServerListSelectionTest extends LightPlatformTestCase {

    public void testTheLanguageServerToShowIsSelectedByItsIdAmongThoseOfTheSameName() {
        // Both have the same name
        var first = new MockLanguageServerDefinition("list-selection-first", false);
        var second = new MockLanguageServerDefinition("list-selection-second", false);
        assertEquals(first.getDisplayName(), second.getDisplayName());
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(getProject(), first, List.of());
        registry.addServerDefinition(getProject(), second, List.of());
        // The settings which open, or those which show the page already, in a window which isn't modal
        var shown = new AtomicReference<LanguageServerListConfigurable>();
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), ShowSettingsUtil.class,
                new ShowSettingsUtilImpl() {
                    @Override
                    @SuppressWarnings("unchecked")
                    public <T extends Configurable> void showSettingsDialog(@Nullable Project project,
                                                                            @NotNull Class<T> page,
                                                                            @Nullable Consumer<? super T> prepare) {
                        assertNotNull(prepare);
                        prepare.accept((T) shown.get());
                    }
                }, getTestRootDisposable());
        try {
            for (var languageServer : List.of(second, first)) {
                var configurable = new LanguageServerListConfigurable(getProject());
                shown.set(configurable);
                try {
                    LanguageServerListConfigurable.showServer(getProject(), languageServer.getId());
                    configurable.createComponent();
                    configurable.reset();
                    assertSelected(languageServer, configurable);

                    var other = languageServer == first ? second : first;
                    LanguageServerListConfigurable.showServer(getProject(), other.getId());
                    assertSelected(other, configurable);
                } finally {
                    configurable.disposeUIResources();
                }
            }
        } finally {
            registry.removeServerDefinition(getProject(), first);
            registry.removeServerDefinition(getProject(), second);
        }
    }

    private static void assertSelected(@NotNull LanguageServerDefinition languageServer,
                                       @NotNull LanguageServerListConfigurable configurable) {
        PlatformTestUtil.waitWithEventsDispatching(() -> languageServer.getId() + " must be selected, not "
                + configurable.getSelectedObject(), () -> configurable.getSelectedObject() == languageServer, 10);
    }
}
