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
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;

/**
 * The macro {@code $ProjectLocationHash$}, in the command of a language server, is the name of the project with a hash
 * of its location, which differs for two projects of the same name (#1960).
 */
public class ProjectLocationHashMacroTest extends BasePlatformTestCase {

    public void testTheMacroIsTheLocationHashOfTheProject() {
        String locationHash = getProject().getLocationHash();

        assertEquals("data/" + locationHash, CommandUtils.resolveCommandLine("data/$ProjectLocationHash$", getProject()));
    }
}
