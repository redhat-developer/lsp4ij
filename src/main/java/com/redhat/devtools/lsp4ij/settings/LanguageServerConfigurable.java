/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.NamedConfigurable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.NlsContexts;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.*;
import java.util.Set;
import java.util.function.Supplier;

/**
 * UI settings to configure a given language server:
 *
 * <ul>
 *     <li>Debug port</li>
 *     <li>Suspend and wait for a debugger</li>
 * </ul>
 */
public class LanguageServerConfigurable extends NamedConfigurable<LanguageServerDefinition> implements LanguageServerView.LanguageServerNameProvider {

    private final LanguageServerDefinition languageServerDefinition;
    private final Project project;

    private LanguageServerView myView;
    // The name of a language server which a project shares (#2588) as the page has it: the one which it had as the page
    // was reset, or the one which the user typed, which the language server doesn't take until the page is applied, as
    // a load of its folder, as by a pull, gives it the name of the folder, which the page takes then where the user
    // didn't type one. Null for another language server, which takes the name as it is typed
    private @Nullable String pageName;
    // The names which this language server can't take: those of the other user-defined language servers, also as the
    // pages of the list have them, with a rename of a language server of the project which isn't applied yet (#2770)
    private Supplier<? extends Set<String>> takenNames;

    public LanguageServerConfigurable(LanguageServerDefinition languageServerDefinition, Runnable updater, Project project) {
        super(languageServerDefinition instanceof UserDefinedLanguageServerDefinition, updater);
        this.languageServerDefinition = languageServerDefinition;
        this.project = project;
        this.pageName = languageServerDefinition instanceof ProjectUserDefinedLanguageServerDefinition
                ? languageServerDefinition.getDisplayName()
                : null;
        this.takenNames = () -> LanguageServerNames.takenIn(project, languageServerDefinition.getId());
    }

    /**
     * Sets the names which this language server can't take, as the list of the settings gives them, which has the
     * names of its other pages too.
     */
    @ApiStatus.Internal
    void setTakenNames(@NotNull Supplier<? extends Set<String>> takenNames) {
        this.takenNames = takenNames;
    }

    @Override
    public void setDisplayName(String name) {
        if (pageName != null) {
            pageName = name;
            return;
        }
        // Do nothing: the language server name is not editable.
        if (languageServerDefinition instanceof UserDefinedLanguageServerDefinition launchConfiguration) {
            launchConfiguration.setName(name);
        }
    }

    /**
     * Refuses a name which another user-defined language server of the IDE or of the project has, as the name field
     * then tells, rather than the language server taking it: two language servers of the same name can't be told apart,
     * neither on this page nor in the LSP Consoles (#2770). Not the name of this language server, nor of its copy in the
     * project, which has its id (#2588). A name which another page has, which isn't applied yet, is taken too.
     */
    @Override
    protected void checkName(@NotNull String name) throws ConfigurationException {
        super.checkName(name);
        if (languageServerDefinition instanceof UserDefinedLanguageServerDefinition
                && takenNames.get().contains(name.trim())) {
            throw new ConfigurationException(
                    LanguageServerBundle.messagePlain("new.language.server.dialog.validation.serverName.taken", name));
        }
    }

    @Override
    @ApiStatus.Internal
    public void takeDisplayName(@NotNull String name) {
        if (pageName != null && !pageName.equals(name)) {
            pageName = name;
            updateName();
        }
    }

    @Override
    public LanguageServerDefinition getEditableObject() {
        return languageServerDefinition;
    }

    @Override
    public @NlsContexts.DetailedDescription String getBannerSlogan() {
        return languageServerDefinition.getDisplayName();
    }

    @Override
    public JComponent createOptionsPanel() {
        if (myView == null) {
            myView = new LanguageServerView(languageServerDefinition, this, false, project);
        }
        return myView.getComponent();
    }

    @Override
    public @NlsContexts.ConfigurableName String getDisplayName() {
        return pageName != null ? pageName : languageServerDefinition.getDisplayName();
    }

    @Override
    public @Nullable Icon getIcon(boolean expanded) {
        return languageServerDefinition.getIcon();
    }

    @Override
    public boolean isModified() {
        return myView != null && myView.isModified();
    }

    @Override
    public void apply() throws ConfigurationException {
        // A rename of a language server of the project, which it takes only now: another language server may have
        // taken the name since it was typed, as by a pull. A name which it has already, as one which another language
        // server had before 0.31.1 too, doesn't keep its other edits from being applied
        if (pageName != null && !pageName.equals(languageServerDefinition.getDisplayName())) {
            checkName(pageName);
        }
        if (myView != null) {
            myView.apply();
        }
    }

    /**
     * Tells whether the page of this language server of the project has edits which aren't applied, also once its
     * folder is gone ({@link LanguageServerView#hasEditsOfItsFolder()}).
     */
    boolean hasEditsOfItsFolder() {
        return myView != null && myView.hasEditsOfItsFolder();
    }

    @ApiStatus.Internal
    public void syncInstallerUpdates() {
        if (myView != null) {
            myView.syncInstallerUpdates();
        } else {
            // A page which isn't shown yet has no name typed in it: it takes the one which a load gave the language
            // server of the project, as by a pull
            takeDisplayName(languageServerDefinition.getDisplayName());
        }
    }

    @TestOnly
    @Nullable LanguageServerView getView() {
        return myView;
    }

    @Override
    public void reset() {
        if (pageName != null) {
            pageName = languageServerDefinition.getDisplayName();
            updateName();
        }
        if (myView != null) {
            myView.reset();
        }
    }

    @Override
    public void disposeUIResources() {
        if (myView != null) Disposer.dispose(myView);
    }
}
