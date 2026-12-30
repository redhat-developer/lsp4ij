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

import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.features.LSPTypeDefinitionFeature;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * User-defined type definition feature.
 */
@ApiStatus.Internal
public class UserDefinedTypeDefinitionFeature extends LSPTypeDefinitionFeature {

    @Override
    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
        // A user-defined language server knows nothing of the IDE, so it needs none of its indexes
        return true;
    }
}
