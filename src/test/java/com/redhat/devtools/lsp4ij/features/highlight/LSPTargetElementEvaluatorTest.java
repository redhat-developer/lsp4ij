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
package com.redhat.devtools.lsp4ij.features.highlight;

import org.junit.Test;

/**
 * {@link LSPTargetElementEvaluator} knows Go to Declaration by the names of the IntelliJ classes which handle it, as
 * IntelliJ tells it nothing else of the action which asks it (#2722).
 */
public class LSPTargetElementEvaluatorTest {

    @Test
    public void theHandlersOfGoToDeclarationAreClassesOfIntelliJ() throws ClassNotFoundException {
        // An IntelliJ which renames one of them fails here, rather than with a link on every word
        for (String handler : LSPTargetElementEvaluator.GOTO_DECLARATION_HANDLERS) {
            Class.forName(handler, false, LSPTargetElementEvaluator.class.getClassLoader());
        }
    }
}
