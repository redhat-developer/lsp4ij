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
package com.redhat.devtools.lsp4ij.internal.capabilities;

import org.eclipse.lsp4j.SignatureInformationCapabilities;
import org.jetbrains.annotations.Nullable;

/**
 * The client capabilities of signature information, with LSP 3.18's {@code noActiveParameterSupport}, which LSP4J
 * 1.0.0 has no field for (eclipse-lsp4j/lsp4j#977). Remove this once LSP4IJ uses an LSP4J release with the field: Gson
 * then fails to serialize the capabilities, as two of their fields have the same name, which
 * ClientCapabilitiesFactoryTest catches.
 */
public class LSPSignatureInformationCapabilities extends SignatureInformationCapabilities {

    /**
     * The client supports an {@code activeParameter} which is {@code null}, for no active parameter.
     *
     * @since LSP 3.18.0
     */
    private @Nullable Boolean noActiveParameterSupport;

    public @Nullable Boolean getNoActiveParameterSupport() {
        return noActiveParameterSupport;
    }

    public void setNoActiveParameterSupport(@Nullable Boolean noActiveParameterSupport) {
        this.noActiveParameterSupport = noActiveParameterSupport;
    }
}
