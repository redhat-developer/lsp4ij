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
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The message of a {@code showMessage} task, in HTML, as the console of an installation shows it when the task fails
 * (#2481): a line per paragraph, a link as its text and its URL, and no tags nor entities.
 */
public class ShowMessageTaskPlainTextTest {

    @Test
    public void aParagraphIsALineAndALinkKeepsItsUrl() {
        // As the vscode-js-debug installer gives its message, an array of paragraphs
        assertEquals("""
                        vscode-js-debug runs on Node.js (https://nodejs.org/), and node --version failed.
                        Install Node.js, and make sure that node is in your PATH.""",
                ShowMessageTask.toPlainText("<p>vscode-js-debug runs on <a href=\"https://nodejs.org/\">Node.js</a>, and "
                        + "<code>node --version</code> failed.</p><p>Install Node.js, and make sure that <code>node</code> "
                        + "is in your PATH.</p>"));
    }

    @Test
    public void aLineBreakStartsALineAndEntitiesAreText() {
        assertEquals("Tom & Jerry's <tool>\nhttps://example.com",
                ShowMessageTask.toPlainText("Tom &amp; Jerry&#39;s &lt;tool&gt;<br/><a href=\"https://example.com\">https://example.com</a>"));
    }
}
