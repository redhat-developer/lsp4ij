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

import com.intellij.ide.macro.Macro;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The macro {@code $ProjectLocationHash$}: the name of the project with a hash of its location, which IntelliJ gives
 * each project ({@link Project#getLocationHash()}) for the data it keeps of it. Unlike {@code $ProjectName$}, it
 * differs for two projects of the same name, as two checkouts of a repository. So a language server can keep the data
 * of each project in a folder of its own outside the project, as the JDT Language Server template does with
 * {@code -data "$USER_HOME$/.lsp4ij/lsp/jdt-ls/data/$ProjectLocationHash$"} (#1960).
 */
public final class ProjectLocationHashMacro extends Macro {

    @Override
    public @NotNull String getName() {
        return "ProjectLocationHash";
    }

    @Override
    public @NotNull String getDescription() {
        return LanguageServerBundle.message("macro.project.location.hash.description");
    }

    @Override
    public @Nullable String expand(@NotNull DataContext dataContext) {
        Project project = CommonDataKeys.PROJECT.getData(dataContext);
        return project != null ? project.getLocationHash() : null;
    }
}
