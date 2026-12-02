/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.util.ui.UIUtil;

import javax.swing.*;
import java.util.List;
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
