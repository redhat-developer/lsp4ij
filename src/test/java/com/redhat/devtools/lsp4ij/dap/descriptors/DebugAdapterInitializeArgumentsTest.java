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
package com.redhat.devtools.lsp4ij.dap.descriptors;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.util.Map;

/**
 * The capabilities that LSP4IJ announces to a debug adapter in its 'initialize' request.
 */
public class DebugAdapterInitializeArgumentsTest extends BasePlatformTestCase {

    public void testTheDebugAdapterMayAskForItsTerminalArgumentsToBeInterpretedByTheShell() {
        // #2170
        var args = new DebugAdapterDescriptorTest.TestDescriptor().createInitializeRequestArguments(Map.of());

        assertEquals(Boolean.TRUE, args.getSupportsArgsCanBeInterpretedByShell());
    }

    public void testTheDebugAdapterGetsTheLanguageOfTheIDE() {
        // #2948: English, as no language pack is installed, whatever the language of the operating system
        var args = new DebugAdapterDescriptorTest.TestDescriptor().createInitializeRequestArguments(Map.of());

        assertEquals("en", args.getLocale());
    }
}
