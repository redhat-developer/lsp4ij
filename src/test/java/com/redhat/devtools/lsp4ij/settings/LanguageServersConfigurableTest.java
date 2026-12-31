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
import com.intellij.ide.impl.HeadlessDataManager;
import com.intellij.openapi.actionSystem.UiDataProvider;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurableEP;
import com.intellij.openapi.options.ConfigurableGroup;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.options.ex.Settings;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.settings.DebugAdapterServerListConfigurable;
import com.redhat.devtools.lsp4ij.settings.runtimes.RuntimesConfigurable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;

import java.util.ArrayList;
import java.util.List;

/**
 * The settings page {@code Language Servers (LSP4IJ)} has only links, and the list of the language servers is the page
 * {@code Servers} below it (#3012).
 */
public class LanguageServersConfigurableTest extends LightPlatformTestCase {

    public void testEachLinkOpensItsPage() {
        var opened = new ArrayList<Class<?>>();
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), ShowSettingsUtil.class,
                new ShowSettingsUtilImpl() {
                    @Override
                    public <T extends Configurable> void showSettingsDialog(@Nullable Project project,
                                                                            @NotNull Class<T> page) {
                        assertEquals(getProject(), project);
                        opened.add(page);
                    }
                }, getTestRootDisposable());
        var links = UIUtil.findComponentsOfType(new LanguageServersConfigurable(getProject()).createComponent(),
                ActionLink.class);

        links.forEach(ActionLink::doClick);

        assertEquals(List.of("Servers", "Runtimes", "Debug Adapter Protocol"),
                links.stream().map(ActionLink::getText).toList());
        assertEquals(List.of(LanguageServerListConfigurable.class, RuntimesConfigurable.class,
                DebugAdapterServerListConfigurable.class), opened);
    }

    public void testALinkInOpenSettingsSelectsItsPageThere() {
        HeadlessDataManager.fallbackToProductionDataManager(getTestRootDisposable());
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), ShowSettingsUtil.class,
                new ShowSettingsUtilImpl() {
                    @Override
                    public <T extends Configurable> void showSettingsDialog(@Nullable Project project,
                                                                            @NotNull Class<T> page) {
                        fail("Opens other settings for " + page);
                    }
                }, getTestRootDisposable());
        List<Configurable> pages = List.of(new LanguageServerListConfigurable(getProject()),
                new RuntimesConfigurable(getProject()), new DebugAdapterServerListConfigurable(getProject()));
        var selected = new ArrayList<Configurable>();
        var settings = new Settings(List.of(new ConfigurableGroup() {
            @Override
            public String getDisplayName() {
                return "Settings";
            }

            @Override
            public Configurable @NotNull [] getConfigurables() {
                return pages.toArray(Configurable[]::new);
            }
        })) {
            @Override
            protected void setSearchText(@Nullable String search) {
                // No search
            }

            @Override
            protected void checkModifiedImpl(@NotNull Configurable configurable) {
                // Nothing is modified
            }

            @Override
            protected @Nullable Configurable getConfigurableWithInitializedUiComponentImpl(
                    @NotNull Configurable configurable, boolean initializeUiComponentIfNotYet) {
                return configurable;
            }

            @Override
            protected @NotNull Promise<? super Object> selectImpl(Configurable configurable) {
                selected.add(configurable);
                return Promises.resolvedPromise();
            }
        };
        var dialog = UiDataProvider.wrapComponent(new LanguageServersConfigurable(getProject()).createComponent(),
                sink -> sink.set(Settings.KEY, settings));

        UIUtil.findComponentsOfType(dialog, ActionLink.class).forEach(ActionLink::doClick);

        assertEquals(pages, selected);
    }

    public void testTheListOfTheLanguageServersIsThePageServersBelowTheLinks() {
        // Other plugins may add pages below the one of LSP4IJ, with this id
        assertEquals("LanguageServers", assertRegistered(LanguageServersConfigurable.class).id);
        var servers = assertRegistered(LanguageServerListConfigurable.class);
        assertEquals("LanguageServers", servers.parentId);
        var runtimes = assertRegistered(RuntimesConfigurable.class);
        assertEquals("LanguageServers", runtimes.parentId);
        assertTrue("Servers comes first", servers.groupWeight > runtimes.groupWeight);
        // A link in the settings finds the page by this id
        assertRegistered(DebugAdapterServerListConfigurable.class);
    }

    /**
     * Returns the only registration of the given page, whose id and name are those which the page gives.
     */
    private @NotNull ConfigurableEP<Configurable> assertRegistered(
            @NotNull Class<? extends SearchableConfigurable> type) {
        var page = assertOneElement(Configurable.PROJECT_CONFIGURABLE.getExtensions(getProject()).stream()
                .filter(ep -> type.getName().equals(ep.instanceClass))
                .toList());
        var configurable = assertInstanceOf(page.createConfigurable(), type);
        try {
            assertEquals(configurable.getId(), page.id);
            assertEquals(configurable.getDisplayName(), page.getDisplayName());
        } finally {
            configurable.disposeUIResources();
        }
        return page;
    }
}
