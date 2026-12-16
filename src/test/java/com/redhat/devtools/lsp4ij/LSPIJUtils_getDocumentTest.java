/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc. and others.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.FileContentUtilCore;

/**
 * Tests {@link LSPIJUtils#getDocument(com.intellij.psi.PsiElement)}.
 */
public class LSPIJUtils_getDocumentTest extends BasePlatformTestCase {

    public void testAnElementThatIsNoLongerValidHasNoDocument() {
        CheckedTextFiles.register(getTestRootDisposable());
        var psiFile = myFixture.addFileToProject("reparsed.txt", "content");
        assertInstanceOf(psiFile, CheckedTextFiles.CheckedTextFile.class);
        assertNotNull(LSPIJUtils.getDocument(psiFile));

        // The IDE makes a new PSI for the file, as it does once it has loaded a plugin
        FileContentUtilCore.reparseFiles(psiFile.getVirtualFile());

        assertFalse("the PSI from before must be invalid", psiFile.isValid());
        assertNull(LSPIJUtils.getDocument(psiFile));
    }
}
