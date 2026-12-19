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
import com.intellij.util.text.VersionComparatorUtil;
import com.intellij.util.xmlb.annotations.XCollection;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import org.jetbrains.annotations.ApiStatus;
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
 * The version is the LSP4IJ release of the last change of the values of the template which its users should get, its
 * {@code lastChanged}, as {@code 0.31.1} (#2589). A template without one, as one which a user imports or another plugin
 * adds, and the templates of LSP4IJ 0.31.0, which had none, have a hash of the values as their version,
 * {@code sha256:<hex>}: such a template changed when the hash of its current values differs.
 */
public abstract class ServerTemplateBase {

    private static final String HASH_PREFIX = "sha256:";

    /**
     * The release which a server took its template from when it has a hash as its version, or no base at all, while its
     * template has a {@code lastChanged} (#2589). LSP4IJ 0.31.0 was the only release which stored the hash of a bundled
     * template as the version, and the releases before it stored no base; the bundled templates got their
     * {@code lastChanged} after it, as {@code 0.31.0}, the first release of each. A change of a template since 0.31.0
     * which its users needn't get, as the installers of #2699, which install into the same folders, would otherwise make
     * every such server outdated: only a template whose {@code lastChanged} is later makes it outdated.
     */
    public static final String FIRST_BASE_RELEASE = "0.31.0";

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
        String lastChanged = template.getLastChanged();
        templateVersion = lastChanged != null && !lastChanged.isBlank() ? lastChanged.trim() : computeHash();
    }

    /**
     * Returns the version of the template which the server was created from, or last updated from.
     *
     * @return the version, as the release in which the template last changed, as {@code 0.31.1}, or as
     * {@code sha256:} and the hash of the values of a template without one.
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
     * Returns true if the given version is a hash of the values of a template, which a template without
     * {@code lastChanged} has, rather than a release.
     *
     * @param version a version of a template.
     * @return true if the version is a hash.
     */
    @ApiStatus.Internal
    public static boolean isHash(@Nullable String version) {
        return version != null && version.startsWith(HASH_PREFIX);
    }

    /**
     * Returns true if the given version of a template is a release later than the given one.
     *
     * @param version a version of a template, a release or a hash.
     * @param release a release.
     * @return true if the version is a later release, false for a hash, or no version.
     */
    @ApiStatus.Internal
    public static boolean isReleaseLaterThan(@Nullable String version, @NotNull String release) {
        return version != null && !version.isBlank() && !isHash(version)
                && VersionComparatorUtil.compare(version.trim(), release) > 0;
    }

    /**
     * Returns true if the template, whose values are now the given ones, changed since the server took this base from
     * it, in a way which its users should get (#2589):
     * <ul>
     *     <li>for a base whose version is a release, if the template's {@code lastChanged} is a later release;</li>
     *     <li>for a base whose version is a hash, as one which LSP4IJ 0.31.0 stored, if the template's
     *     {@code lastChanged} is later than {@link #FIRST_BASE_RELEASE}, and the values of the template now have
     *     another hash;</li>
     *     <li>for a base whose version is a hash, of a template without {@code lastChanged}, as one which another plugin
     *     adds, if the values of the template now have another hash.</li>
     * </ul>
     *
     * @param template the base of the template now, as {@link #getTemplateVersion()} and {@link #computeHash()} give
     *                 its version and its hash.
     * @return true if the template changed since the server took this base from it.
     */
    @ApiStatus.Internal
    public boolean isOlderThan(@NotNull ServerTemplateBase template) {
        String version = getTemplateVersion();
        String lastChanged = template.getTemplateVersion();
        boolean released = lastChanged != null && !lastChanged.isBlank() && !isHash(lastChanged);
        if (version != null && !version.isBlank() && !isHash(version)) {
            return isReleaseLaterThan(lastChanged, version.trim());
        }
        // A hash, or no version, which the values of this base then tell
        String hash = isHash(version) ? version : computeHash();
        if (released && !isReleaseLaterThan(lastChanged, FIRST_BASE_RELEASE)) {
            return false;
        }
        return !hash.equals(template.computeHash());
    }

    /**
     * Computes the hash of the values of the base, as {@code sha256:<hex>}: the SHA-256 hash of each value after its
     * name, in the order of their names, with the line separators of each value as {@code \n}, so that a template whose
     * files were checked out with other line separators has the same hash. It is the version of a template without
     * {@code lastChanged}, and the build checks with it that a template whose values change gets a new
     * {@code lastChanged} (#2589).
     *
     * @return the hash of the values of the base.
     */
    @ApiStatus.Internal
    public @NotNull String computeHash() {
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

    /**
     * Returns true if the given object is a base of the same kind with the same version and the same values, as the one
     * which a folder of {@code .lsp4ij} has when it is read again (#2588), which is a new object each time: the server
     * which a project shares is then the same.
     *
     * @param o another object.
     * @return true if it is a base of the same kind, version and values.
     */
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        var other = (ServerTemplateBase) o;
        return Objects.equals(templateVersion, other.templateVersion)
                && getHashedValues().equals(other.getHashedValues());
    }

    @Override
    public int hashCode() {
        return Objects.hash(getClass(), templateVersion, getHashedValues());
    }
}
