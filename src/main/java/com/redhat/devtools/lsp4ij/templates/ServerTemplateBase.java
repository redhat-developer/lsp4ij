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
package com.redhat.devtools.lsp4ij.templates;

import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.xmlb.annotations.XCollection;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The base of a user-defined server: the values of the template which it was created from, as the template had them
 * then, and the version of the template, which the settings of the server store with it (#2604). A server copies the
 * values of its template once, so a later change of the template doesn't reach it: with the base, an update from the
 * template can tell what the template changed since from what the user changed, and merge both (#2589). A server
 * created without a template, or by an LSP4IJ before 0.31.0, has no base.
 * <p>
 * The templates of LSP4IJ have no version of their own, so the version is a hash of the values, as
 * {@code sha256:<hex>}: the template changed when the hash of its current values differs. The prefix leaves room for a
 * version which the templates may get later.
 */
public abstract class ServerTemplateBase {

    private static final String HASH_PREFIX = "sha256:";

    private String templateVersion;
    private String installerConfiguration;
    @XCollection(elementTypes = ServerMappingSettings.class)
    private List<ServerMappingSettings> mappings;

    /**
     * Takes the values which every server takes from its template, and computes the version from all the values of the
     * base: a subclass sets its own values before.
     *
     * @param template the template which the server is created from.
     */
    protected void setFrom(@NotNull ServerTemplate template) {
        installerConfiguration = template.getInstallerConfiguration();
        // Copies, which share no list with the template, whose mappings the dialog shows in its tables
        mappings = template.getAllMappings().stream()
                .map(ServerMappingSettings::copy)
                .toList();
        templateVersion = computeVersion();
    }

    /**
     * Returns the version of the template which the server was created from.
     *
     * @return the version, as {@code sha256:} and the hash of the values of the template.
     */
    public String getTemplateVersion() {
        return templateVersion;
    }

    public void setTemplateVersion(String templateVersion) {
        this.templateVersion = templateVersion;
    }

    public String getInstallerConfiguration() {
        return installerConfiguration;
    }

    public void setInstallerConfiguration(String installerConfiguration) {
        this.installerConfiguration = installerConfiguration;
    }

    public @NotNull List<ServerMappingSettings> getMappings() {
        return mappings != null ? mappings : Collections.emptyList();
    }

    public void setMappings(List<ServerMappingSettings> mappings) {
        this.mappings = mappings;
    }

    /**
     * Writes the paths of the application's path macros in the values of the base as those macros, as
     * {@code $USER_HOME$} for the user's home: the storage of the application expands the path macros of the settings
     * when it loads them, and the base keeps the values as the template has them, as the installer of a template which
     * installs into {@code $USER_HOME$/.lsp4ij}.
     */
    public void collapsePathMacros() {
        installerConfiguration = CommandUtils.collapsePathMacros(installerConfiguration);
    }

    /**
     * Returns the values of the base which the version hashes, by their names: those which every server has, to which a
     * subclass adds its own.
     *
     * @return the values of the base, by their names, a missing one as an empty one.
     */
    protected @NotNull Map<String, String> getHashedValues() {
        Map<String, String> values = new HashMap<>();
        values.put("installer", nonNull(installerConfiguration));
        values.put("mappings", ServerMappingSettings.toTemplateJson(getMappings()));
        return values;
    }

    /**
     * Computes the version of the values of the base: the SHA-256 hash of each value after its name, in the order of
     * their names, with the line separators of each value as {@code \n}, so that a template whose files were checked
     * out with other line separators has the same version.
     */
    private @NotNull String computeVersion() {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            // Every Java platform has SHA-256
            throw new IllegalStateException(e);
        }
        getHashedValues().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(value -> {
                    digest.update(value.getKey().getBytes(StandardCharsets.UTF_8));
                    digest.update((byte) 0);
                    digest.update(StringUtil.convertLineSeparators(value.getValue()).getBytes(StandardCharsets.UTF_8));
                    digest.update((byte) 0);
                });
        return HASH_PREFIX + HexFormat.of().formatHex(digest.digest());
    }

    /**
     * Returns the given value, or an empty one for a value which the template doesn't have.
     */
    protected static @NotNull String nonNull(@Nullable String value) {
        return Objects.requireNonNullElse(value, "");
    }
}
