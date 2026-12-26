/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.impl.LaterInvocator;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.ui.LanguageServerSuggestionEditorNotificationProvider;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

/**
 * The page Language Servers (LSP4IJ) has two tabs: Servers, the list of language servers, and Configuration, the
 * settings for all of them, the file operations timeout and the GitHub token (#2383).
 */
public class LanguageServersConfigurationTabTest extends BasePlatformTestCase {

    private int timeout;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        timeout = GlobalLanguageServerSettings.getInstance().getFileOperationsTimeout();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            GlobalLanguageServerSettings.getInstance().setFileOperationsTimeout(timeout);
            LanguageServerSuggestionEditorNotificationProvider.suggestDismissedAgain();
        } finally {
            super.tearDown();
        }
    }

    public void testThePageHasTheTabsServersAndConfiguration() {
        var configurable = new LanguageServerListConfigurable(getProject());
        try {
            var tabs = (JBTabbedPane) configurable.createComponent();

            assertEquals(List.of("Servers", "Configuration"),
                    IntStream.range(0, tabs.getTabCount()).mapToObj(tabs::getTitleAt).toList());
            assertNull("The list of language servers has no timeout",
                    UIUtil.findComponentOfType((JComponent) tabs.getComponentAt(0), JSpinner.class));
            assertNotNull("The tab Configuration has the timeout of the file operations",
                    UIUtil.findComponentOfType((JComponent) tabs.getComponentAt(1), JSpinner.class));
        } finally {
            configurable.disposeUIResources();
        }
    }

    /**
     * The tab Configuration lists the templates whose suggestion the user dismissed in the banner of a file, and
     * "Suggest them again", once applied, makes the banner suggest them again; Cancel keeps them dismissed (#1173).
     */
    public void testTheTabConfigurationSuggestsTheDismissedTemplatesAgainOnceApplied() throws Exception {
        LanguageServerSuggestionEditorNotificationProvider.dismiss(List.of("erlang-elp"));
        String elp = Objects.requireNonNull(LanguageServerTemplateManager.getInstance().findTemplateById("erlang-elp"))
                .getName();
        var configurable = new LanguageServerListConfigurable(getProject());
        try {
            var tab = (JComponent) ((JBTabbedPane) configurable.createComponent()).getComponentAt(1);
            configurable.reset();
            var link = UIUtil.findComponentsOfType(tab, ActionLink.class).stream()
                    .filter(l -> LanguageServerBundle.message("language.server.suggest.dismissed.again").equals(l.getText()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("The tab Configuration has 'Suggest them again'"));
            assertTrue(link.isVisible());
            assertTrue("it lists the dismissed template", hasLabel(tab, elp));
            assertFalse(configurable.isModified());

            link.doClick();
            assertTrue(configurable.isModified());
            assertTrue(hasLabel(tab, LanguageServerBundle.message("language.server.suggest.dismissed.none")));
            configurable.reset();
            assertFalse("Cancel keeps the template dismissed", configurable.isModified());
            assertEquals(List.of("erlang-elp"), LanguageServerSuggestionEditorNotificationProvider.getDismissedTemplateIds());

            link.doClick();
            configurable.apply();
            assertEquals(List.of(), LanguageServerSuggestionEditorNotificationProvider.getDismissedTemplateIds());
            assertFalse(configurable.isModified());
            assertFalse("no template left to suggest again", link.isVisible());
        } finally {
            configurable.disposeUIResources();
        }
    }

    /**
     * The templates are read from the JAR of LSP4IJ, which would block the Settings dialog, and which IntelliJ reports
     * as an error (#2895).
     */
    public void testTheTemplatesAreNotLoadedOnTheUiThread() {
        LanguageServerSuggestionEditorNotificationProvider.dismiss(List.of("erlang-elp"));
        var templates = LanguageServerTemplateManager.getInstance();
        String elp = Objects.requireNonNull(templates.findTemplateById("erlang-elp")).getName();
        var loaded = new AtomicReference<LanguageServerTemplateManager>();
        var onUiThread = new AtomicReference<Boolean>();
        var tab = new LanguageServersConfigurationTab(loaded::get, () -> {
            onUiThread.set(ApplicationManager.getApplication().isDispatchThread());
            loaded.set(templates);
        });
        // As in the Settings dialog, which is modal
        Object settingsDialog = new Object();
        LaterInvocator.enterModal(settingsDialog);
        try {
            var component = tab.createComponent();
            assertTrue("the id, until the templates are loaded", hasLabel(component, "erlang-elp"));

            PlatformTestUtil.waitWithEventsDispatching("The name of the template must show",
                    () -> hasLabel(component, elp), 30);
            assertEquals(Boolean.FALSE, onUiThread.get());
        } finally {
            LaterInvocator.leaveModal(settingsDialog);
            tab.dispose();
        }
    }

    private static boolean hasLabel(@NotNull JComponent component, @NotNull String text) {
        return UIUtil.findComponentsOfType(component, JLabel.class).stream().anyMatch(label -> text.equals(label.getText()));
    }

    public void testTheTabConfigurationShowsAndAppliesTheTimeoutOfTheFileOperations() throws Exception {
        var configurable = new LanguageServerListConfigurable(getProject());
        try {
            var tabs = (JBTabbedPane) configurable.createComponent();
            configurable.reset();
            var spinner = UIUtil.findComponentOfType((JComponent) tabs.getComponentAt(1), JSpinner.class);
            assertNotNull(spinner);
            assertEquals(timeout, spinner.getValue());
            assertFalse(configurable.isModified());

            spinner.setValue(timeout + 500);
            assertTrue("A change of the tab Configuration is a change of the page", configurable.isModified());
            configurable.apply();
            assertEquals(timeout + 500, GlobalLanguageServerSettings.getInstance().getFileOperationsTimeout());
            assertFalse(configurable.isModified());
        } finally {
            configurable.disposeUIResources();
        }
    }
}
