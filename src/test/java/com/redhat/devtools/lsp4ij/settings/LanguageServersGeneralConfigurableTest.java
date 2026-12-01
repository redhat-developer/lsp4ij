/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.ui.UIUtil;

import javax.swing.JSpinner;

/**
 * The settings for all the language servers are on the page General, below the page of their list, which starts with
 * the list (#2383).
 */
public class LanguageServersGeneralConfigurableTest extends BasePlatformTestCase {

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

    public void testTheGeneralPageShowsAndAppliesTheTimeoutOfTheFileOperations() {
        var configurable = new LanguageServersGeneralConfigurable();
        try {
            var spinner = UIUtil.findComponentOfType(configurable.createComponent(), JSpinner.class);
            assertNotNull("The page has the timeout of the file operations", spinner);
            assertEquals(timeout, spinner.getValue());
            assertFalse(configurable.isModified());

            spinner.setValue(timeout + 500);
            assertTrue(configurable.isModified());
            configurable.apply();
            assertEquals(timeout + 500, GlobalLanguageServerSettings.getInstance().getFileOperationsTimeout());
            assertFalse(configurable.isModified());
        } finally {
            configurable.disposeUIResources();
        }
    }

    public void testThePageOfTheLanguageServersStartsWithTheirList() {
        var configurable = new LanguageServerListConfigurable(getProject());
        try {
            assertNull("The timeout of the file operations is on the page General",
                    UIUtil.findComponentOfType(configurable.createComponent(), JSpinner.class));
        } finally {
            configurable.disposeUIResources();
        }
    }
}
