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
package com.redhat.devtools.lsp4ij.commands.editor;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.commands.LSPCommand;
import com.redhat.devtools.lsp4ij.commands.LSPCommandAction;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServer;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServer.AngularTemplateParams;
import com.redhat.devtools.lsp4ij.usages.LSPUsageType;
import com.redhat.devtools.lsp4ij.usages.LSPUsagesManager;
import com.redhat.devtools.lsp4ij.usages.LocationData;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.event.MouseEvent;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Emulates the {@code angular.goToComponentWithTemplateFile} command of the Angular extension of Visual Studio Code,
 * which the Angular Language Server gives the code lens <i>Go to component</i> of an HTML template (#3030). It has no
 * arguments: the action asks the language server for the components which use the template, with the request which the
 * server has for it, and opens the component, or shows them in a popup when there are several.
 */
@ApiStatus.Internal
public class GoToAngularComponentAction extends LSPCommandAction {

    private static final Logger LOGGER = LoggerFactory.getLogger(GoToAngularComponentAction.class);

    @Override
    protected void commandPerformed(@NotNull LSPCommand command, @NotNull AnActionEvent e) {
        Project project = e.getProject();
        VirtualFile file = e.getData(CommonDataKeys.VIRTUAL_FILE);
        LanguageServerItem languageServer = getLanguageServer(e);
        if (project == null || file == null || languageServer == null) {
            return;
        }
        String uri = FileUriSupport.toString(file, languageServer.getClientFeatures());
        DataContext dataContext = e.getDataContext();
        MouseEvent event = e.getInputEvent() instanceof MouseEvent mouseEvent ? mouseEvent : null;
        languageServer.getInitializedServer()
                .thenCompose(server -> getComponents(server, uri))
                .thenAccept(answer -> {
                    List<LocationData> components = toLocationData(answer, languageServer);
                    ApplicationManager.getApplication().invokeLater(() ->
                                    LSPUsagesManager.getInstance(project)
                                            .findShowUsagesInPopup(components, LSPUsageType.References,
                                                    dataContext, event),
                            ModalityState.nonModal(), project.getDisposed());
                })
                .exceptionally(error -> {
                    LOGGER.warn("Error while getting the components of the Angular template {}", uri, error);
                    return null;
                });
    }

    private static @NotNull CompletableFuture<@Nullable List<Location>> getComponents(@Nullable LanguageServer server,
                                                                                      @NotNull String uri) {
        if (server instanceof UserDefinedLanguageServer userDefined) {
            return userDefined.getAngularComponentsWithTemplateFile(
                    new AngularTemplateParams(new TextDocumentIdentifier(uri)));
        }
        // As the one of a plugin, whose server interface doesn't declare the request
        return CompletableFuture.failedFuture(
                new IllegalStateException("Only a user-defined language server gives the components of a template"));
    }

    private static @NotNull List<LocationData> toLocationData(@Nullable List<Location> locations,
                                                              @NotNull LanguageServerItem languageServer) {
        // null when the template is in no Angular project
        return locations == null ? List.of() : locations.stream()
                .map(location -> new LocationData(location, languageServer))
                .toList();
    }

    @Override
    protected @NotNull ActionUpdateThread getCommandPerformedThread() {
        return ActionUpdateThread.BGT;
    }
}
