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
package com.redhat.devtools.lsp4ij.settings.runtimes;

import com.intellij.ide.DataManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.options.ex.Settings;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.ui.ComponentUtil;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeLookup;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.ActionListener;
import java.awt.event.HierarchyEvent;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

/**
 * The row of the details of a language server which shows the runtimes that it needs, as {@code Node.js 22.11.0}, each
 * as a link to the page Runtimes (#3011). It is hidden until they are looked up, and stays so when none is known. They
 * are looked up each time the page of the details shows, and when what they depend on changes meanwhile.
 */
@ApiStatus.Internal
public class RuntimeLinks {

    private final @NotNull Project project;
    private final @NotNull LanguageServerDefinition definition;
    private final @NotNull JComponent page;
    private final JPanel component = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)) {
        @Override
        public Dimension getMinimumSize() {
            // A long name of a runtime doesn't keep the page from being narrower
            return new Dimension(0, super.getMinimumSize().height);
        }
    };
    // Only on the EDT, as the rest
    private boolean disposed;
    // What the last lookup depended on
    private @Nullable Start start;
    // The lookup which runs, whose result shows
    private @Nullable ProgressIndicator lookup;
    private @NotNull Future<?> lookupTask = CompletableFuture.completedFuture(null);

    /**
     * What the runtimes of a user-defined language server depend on.
     */
    private record Start(@Nullable String command,
                         @Nullable String directory,
                         @Nullable Map<String, String> environment,
                         boolean includeSystemEnvironment,
                         @Nullable Map<String, String> inputs,
                         @Nullable UserDefinedTransport transport,
                         @Nullable String installer) {
    }

    /**
     * Creates the row.
     *
     * @param definition the language server.
     * @param project    the project.
     * @param page       the page which has the row: the runtimes run only while it shows.
     */
    public RuntimeLinks(@NotNull LanguageServerDefinition definition,
                        @NotNull Project project,
                        @NotNull JComponent page) {
        this.definition = definition;
        this.project = project;
        this.page = page;
        component.setVisible(false);
        page.addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
                if (ComponentUtil.isShowing(page, false)) {
                    lookUp();
                } else {
                    cancelLookup();
                }
            }
        });
    }

    public @NotNull JComponent getComponent() {
        return component;
    }

    /**
     * Looks the runtimes up again if the page shows, and the language server changed in what they depend on, as its
     * command by an installer. Else it is cheap, as for a page which the IDE asks repeatedly whether it is modified.
     */
    public void refreshIfChanged() {
        if (ComponentUtil.isShowing(page, false) && !Objects.equals(start, getStart())) {
            lookUp();
        }
    }

    private @Nullable Start getStart() {
        return definition instanceof UserDefinedLanguageServerDefinition userDefined
                ? new Start(userDefined.getCommandLine(), userDefined.getWorkingDir(),
                userDefined.getUserEnvironmentVariables(), userDefined.isIncludeSystemEnvironmentVariables(),
                userDefined.getInputValues(), userDefined.getTransport(),
                userDefined.getInstallerConfigurationContent()) : null;
    }

    private void lookUp() {
        cancelLookup();
        if (disposed) {
            return;
        }
        start = getStart();
        var indicator = new EmptyProgressIndicator();
        lookup = indicator;
        lookupTask = ApplicationManager.getApplication().executeOnPooledThread(() -> {
            List<RuntimeLookup> runtimes;
            try {
                runtimes = ProgressManager.getInstance()
                        .runProcess(() -> RuntimesCollector.collect(definition, project), indicator);
            } catch (ProcessCanceledException e) {
                if (indicator.isCanceled()) {
                    return;
                }
                // Something else is, as a service which is disposed
                runtimes = List.of();
            }
            var found = runtimes;
            // Any modality: the page can be in a modal dialog, and only this row changes
            ApplicationManager.getApplication().invokeLater(() -> show(found, indicator), ModalityState.any());
        });
    }

    private void show(@NotNull List<RuntimeLookup> runtimes, @NotNull ProgressIndicator indicator) {
        if (lookup != indicator) {
            return;
        }
        lookup = null;
        component.removeAll();
        if (!runtimes.isEmpty()) {
            component.add(new JBLabel(LanguageServerBundle.message("language.server.runtime")));
        }
        for (var runtime : runtimes) {
            var link = new ActionLink(getText(runtime), (ActionListener) e -> openPage());
            link.setIcon(RuntimesConfigurable.getStateIcon(runtime.state()));
            link.setToolTipText(RuntimesConfigurable.getTooltip(RuntimesConfigurable.getPathText(runtime), runtime));
            component.add(Box.createHorizontalStrut(JBUI.scale(6)));
            component.add(link);
        }
        component.setVisible(!runtimes.isEmpty());
        component.revalidate();
        component.repaint();
    }

    /**
     * Returns the runtime with its version, and with what keeps the language server from using it, if anything does.
     */
    @VisibleForTesting
    static @NotNull String getText(@NotNull RuntimeLookup runtime) {
        String text = (runtime.runtime() + " " + Objects.requireNonNullElse(runtime.version(), "")).trim();
        return runtime.state() == RuntimeLookup.State.FOUND ? text
                : LanguageServerBundle.message("language.server.runtime.state", text,
                RuntimesConfigurable.getStateText(runtime.state()));
    }

    /**
     * Opens the page Runtimes: in the settings which show this row, or, as from the LSP Consoles, in new ones.
     */
    private void openPage() {
        var settings = Settings.KEY.getData(DataManager.getInstance().getDataContext(component));
        var page = settings != null ? settings.find(RuntimesConfigurable.ID) : null;
        if (page != null) {
            settings.select(page);
        } else {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, RuntimesConfigurable.class);
        }
    }

    public void dispose() {
        disposed = true;
        cancelLookup();
    }

    private void cancelLookup() {
        if (lookup != null) {
            lookup.cancel();
            lookup = null;
        }
    }

    @VisibleForTesting
    @NotNull Future<?> getLookupTask() {
        return lookupTask;
    }

    @VisibleForTesting
    boolean isLookingUp() {
        return lookup != null;
    }
}
