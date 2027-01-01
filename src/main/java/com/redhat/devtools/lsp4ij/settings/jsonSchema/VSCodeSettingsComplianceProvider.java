/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.settings.jsonSchema;

import com.intellij.json.codeinsight.JsonStandardComplianceProvider;
import com.intellij.json.psi.JsonElement;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiElement;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * Allows comments and trailing commas in the {@code .vscode/settings.json} of the project, as VS Code does (#2920).
 */
@ApiStatus.Internal
public final class VSCodeSettingsComplianceProvider extends JsonStandardComplianceProvider {

    @Override
    public boolean isCommentAllowed(@NotNull PsiComment comment) {
        return isInSettingsFile(comment);
    }

    @Override
    public boolean isTrailingCommaAllowed(@NotNull JsonElement element) {
        return isInSettingsFile(element);
    }

    private static boolean isInSettingsFile(@NotNull PsiElement element) {
        var file = element.getContainingFile().getOriginalFile().getVirtualFile();
        return file != null && VSCodeSettings.getInstance(element.getProject()).isSettingsFile(file);
    }
}
