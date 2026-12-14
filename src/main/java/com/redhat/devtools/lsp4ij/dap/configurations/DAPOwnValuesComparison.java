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
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.DiffDialogHints;
import com.intellij.diff.DiffManager;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.diff.util.DiffUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.ui.EditorNotificationPanel;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationMigration.DebugAdapterValues;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationMigration.InEffect;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Show differences (#2622): shows the values which a run configuration runs with, its own values of the settings of its
 * debug adapter and those of its debug adapter which it has no own value of, against those of its debug adapter, in the
 * diff viewer of the IDE. The editor of a run configuration doesn't show these values, which only a plugin, or an
 * earlier LSP4IJ, sets, so that the user can see what the links of its hint change before choosing one: the debug
 * adapter's values are what the run uses after "Use the debug adapter's settings". They are shown as the conversion of
 * "Move them to a debug adapter of the settings" compares them ({@link InEffect}), as a command with the paths of path
 * macros written as the macros, and the diff viewer says above them what that conversion does: whether it uses the
 * debug adapter as it is, uses another one of the settings, or adds a new one.
 */
final class DAPOwnValuesComparison {

    private DAPOwnValuesComparison() {
    }

    /**
     * The values of a run configuration and of its debug adapter, as texts which the diff viewer compares.
     *
     * @param configurationName the name of the run configuration.
     * @param debugAdapterName  the name of the debug adapter.
     * @param runConfiguration  the values which the run configuration runs with.
     * @param debugAdapter      the values of the debug adapter.
     * @param conversion        what "Move them to a debug adapter of the settings" does, or null if the hint doesn't
     *                          offer it.
     */
    record Comparison(@NotNull String configurationName,
                      @NotNull String debugAdapterName,
                      @NotNull String runConfiguration,
                      @NotNull String debugAdapter,
                      @Nullable @Nls String conversion) {
    }

    /**
     * Compares the values which the given run configuration runs with to those of the given debug adapter.
     *
     * @param configuration a copy of the run configuration, with what its editor shows applied, which this method
     *                      converts to tell what "Move them to a debug adapter of the settings" does.
     * @param name          the name of the run configuration.
     * @param debugAdapter  the user-defined debug adapter which the run configuration refers to.
     * @param canConvert    true if the hint offers "Move them to a debug adapter of the settings".
     * @return the comparison.
     */
    static @NotNull Comparison compare(@NotNull DAPRunConfiguration configuration,
                                       @NotNull String name,
                                       @NotNull UserDefinedDebugAdapterServerDefinition debugAdapter,
                                       boolean canConvert) {
        Project project = configuration.getProject();
        // Before the conversion, which removes the own values of the copy
        String runConfiguration = toText(DebugAdapterValues.of(configuration, debugAdapter).inEffect(project));
        String debugAdapterValues = toText(DebugAdapterValues.of(debugAdapter).inEffect(project));
        String conversion = null;
        if (canConvert) {
            // On the copy, as the link converts it: neither the run configuration nor the settings change, and a debug
            // adapter which the conversion creates is only an object, which nothing keeps
            var converting = DAPRunConfigurationMigration.convert(configuration, name, true);
            if (converting != null) {
                var target = converting.debugAdapter();
                conversion = converting.created()
                        ? DAPBundle.message("dap.settings.editor.override.compare.conversion.new",
                        target.getDisplayName())
                        : target == debugAdapter
                        ? DAPBundle.message("dap.settings.editor.override.compare.conversion.same",
                        target.getDisplayName())
                        : DAPBundle.message("dap.settings.editor.override.compare.conversion.other",
                        target.getDisplayName());
            }
        }
        return new Comparison(name, debugAdapter.getDisplayName(), runConfiguration, debugAdapterValues, conversion);
    }

    /**
     * Returns the request which the diff viewer shows for the given comparison: the run configuration on the left, as
     * what a link of its hint changes, and its debug adapter on the right, both read only.
     *
     * @param project    the project.
     * @param comparison the comparison.
     * @return the diff request.
     */
    static @NotNull SimpleDiffRequest createRequest(@NotNull Project project, @NotNull Comparison comparison) {
        var factory = DiffContentFactory.getInstance();
        var request = new SimpleDiffRequest(
                DAPBundle.message("dap.settings.editor.override.compare.title", comparison.configurationName(),
                        comparison.debugAdapterName()),
                factory.create(project, comparison.runConfiguration()),
                factory.create(project, comparison.debugAdapter()),
                DAPBundle.message("dap.settings.editor.override.compare.runConfiguration",
                        comparison.configurationName()),
                DAPBundle.message("dap.settings.editor.override.compare.debugAdapter", comparison.debugAdapterName()));
        String conversion = comparison.conversion();
        if (conversion != null) {
            DiffUtil.addNotification(viewer -> new EditorNotificationPanel(EditorNotificationPanel.Status.Info)
                    .text(conversion), request);
        }
        return request;
    }

    /**
     * Shows the given comparison in the diff viewer, modal over the given component, as the dialog of the run
     * configurations.
     *
     * @param project    the project.
     * @param parent     the component which the diff viewer opens over.
     * @param comparison the comparison.
     */
    static void show(@NotNull Project project, @NotNull JComponent parent, @NotNull Comparison comparison) {
        DiffManager.getInstance().showDiff(project, createRequest(project, comparison), new DiffDialogHints(null, parent));
    }

    /**
     * Returns the given values as the diff viewer shows them: one block per setting, each value on a line of its own,
     * in an order which doesn't depend on how they are stored, so that only the values which differ are highlighted.
     */
    static @NotNull @NlsSafe String toText(@NotNull InEffect values) {
        List<String> lines = new ArrayList<>();
        lines.add(DAPBundle.message("dap.settings.editor.server.command.field"));
        lines.add(indent(values.command().isEmpty() ? none() : values.command()));
        lines.add("");
        lines.add(DAPBundle.message("dap.settings.editor.override.compare.environmentVariables"));
        var environmentVariables = values.environmentVariables().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(variable -> indent(variable.getKey() + "=" + variable.getValue()))
                .toList();
        lines.addAll(environmentVariables.isEmpty() ? List.of(indent(none())) : environmentVariables);
        lines.add(indent(DAPBundle.message(values.includeSystemEnvironmentVariables()
                ? "dap.settings.editor.override.compare.environmentVariables.ide"
                : "dap.settings.editor.override.compare.environmentVariables.noIde")));
        lines.add("");
        lines.add(DAPBundle.message("dap.settings.editor.override.compare.debugServerWait"));
        var wait = values.debugServerWait();
        lines.add(indent(wait.strategy() == DebugServerWaitStrategy.TRACE
                ? DAPBundle.message("dap.settings.editor.override.compare.debugServerWait.trace", wait.readyPattern())
                : wait.connectTimeout() > 0
                // As the settings show it, without a separator of thousands
                ? DAPBundle.message("dap.settings.editor.override.compare.debugServerWait.timeout",
                String.valueOf(wait.connectTimeout()))
                : DAPBundle.message("dap.settings.editor.override.compare.debugServerWait.none")));
        lines.add("");
        lines.add(DAPBundle.message("dap.settings.editor.override.compare.mappings"));
        var mappings = values.mappings().entrySet().stream()
                .flatMap(mapping -> Collections.nCopies(mapping.getValue().intValue(), toText(mapping.getKey()))
                        .stream())
                .sorted()
                .map(DAPOwnValuesComparison::indent)
                .toList();
        lines.addAll(mappings.isEmpty() ? List.of(indent(none())) : mappings);
        return String.join("\n", lines) + "\n";
    }

    private static @NotNull String toText(@NotNull ServerMappingSettings mapping) {
        String text;
        if (StringUtils.isNotEmpty(mapping.getLanguage())) {
            text = DAPBundle.message("dap.settings.editor.override.compare.mapping",
                    DAPBundle.message("dap.settings.editor.mappings.language"), mapping.getLanguage());
        } else if (StringUtils.isNotEmpty(mapping.getFileType())) {
            text = DAPBundle.message("dap.settings.editor.override.compare.mapping",
                    DAPBundle.message("dap.settings.editor.mappings.fileType"), mapping.getFileType());
        } else {
            var patterns = mapping.getFileNamePatterns();
            text = DAPBundle.message("dap.settings.editor.override.compare.mapping",
                    DAPBundle.message("dap.settings.editor.mappings.fileNamePattern"),
                    String.join(";", patterns != null ? patterns : List.of()));
        }
        return StringUtils.isNotEmpty(mapping.getLanguageId())
                ? DAPBundle.message("dap.settings.editor.override.compare.mapping.languageId", text,
                mapping.getLanguageId())
                : text;
    }

    private static @NotNull String none() {
        return DAPBundle.message("dap.settings.editor.override.compare.none");
    }

    private static @NotNull String indent(@NotNull String value) {
        // A value of several lines, as a command, keeps its lines below the heading
        return Stream.of(value.split("\n", -1))
                .map(line -> "    " + line)
                .reduce((first, second) -> first + "\n" + second)
                .orElse("");
    }
}
