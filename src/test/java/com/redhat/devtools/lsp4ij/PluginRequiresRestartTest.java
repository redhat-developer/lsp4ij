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
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.util.JDOMUtil;
import org.jdom.Element;
import org.jdom.JDOMException;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * The IDE restarts to install or update LSP4IJ, instead of loading and unloading it while it runs (#2382).
 */
public class PluginRequiresRestartTest {

    @Test
    public void theIdeRestartsToInstallOrUpdateThePlugin() throws IOException, JDOMException {
        assertEquals("true", findPluginDescriptor().getAttributeValue("require-restart"));
    }

    /**
     * Returns the descriptor of LSP4IJ among the plugin descriptors of the class path, which the bundled plugins have
     * too.
     */
    private static Element findPluginDescriptor() throws IOException, JDOMException {
        var urls = PluginRequiresRestartTest.class.getClassLoader().getResources("META-INF/plugin.xml");
        for (URL url : Collections.list(urls)) {
            try (InputStream in = url.openStream()) {
                Element root = JDOMUtil.load(in);
                if ("com.redhat.devtools.lsp4ij".equals(root.getChildTextTrim("id"))) {
                    return root;
                }
            }
        }
        fail("The class path has no META-INF/plugin.xml of LSP4IJ");
        return null;
    }
}
