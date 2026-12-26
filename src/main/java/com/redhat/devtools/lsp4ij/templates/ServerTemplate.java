/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.templates;

import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.lang.Language;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileNamePatternMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileTypeMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerLanguageMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Abstract class for LSP/DAP server template.
 */
public abstract class ServerTemplate {

    // OS keys
    private static final String WINDOWS_KEY = "windows";
    private static final String MAC_KEY = "mac";
    private static final String UNIX_KEY = "unix";
    public static final String DEFAULT_KEY = "default";

    public static final String OS_KEY = SystemInfo.isWindows ? WINDOWS_KEY : (SystemInfo.isMac ? MAC_KEY : (SystemInfo.isUnix ? UNIX_KEY : null));

    // ---------- Commons JSON descriptor file name
    public static final String TEMPLATE_FILE_NAME = "template.json";
    public static final String INSTALLER_FILE_NAME = "installer.json";

    // ---------- Commons JSON property for template.json

    // id, name, url
    public static final String ID_JSON_PROPERTY = "id";
    public static final String NAME_JSON_PROPERTY = "name";
    public static final String DEV_JSON_PROPERTY = "dev";
    public static final String URL_JSON_PROPERTY = "url";
    public static final String DEFAULT_JSON_PROPERTY = "default";
    // The LSP4IJ release in which the values of the template last changed (#2589)
    public static final String LAST_CHANGED_JSON_PROPERTY = "lastChanged";
    // What the Choose template popup shows of a template (#2762): its language, the name of its server and a
    // description
    public static final String TYPE_JSON_PROPERTY = "type";
    public static final String DESCRIPTION_JSON_PROPERTY = "description";

    // Env
    public static final String ENV_JSON_PROPERTY = "env";
    public static final String ENV_INCLUDE_SYSTEM_JSON_PROPERTY = "includeSystemEnvironmentVariables";
    public static final String ENV_VARIABLES_JSON_PROPERTY = "variables";

    // File mappings
    public static final String LANGUAGE_ID_JSON_PROPERTY = "languageId";
    public static final String FILE_TYPE_JSON_PROPERTY = "fileType";
    public static final String LANGUAGE_JSON_PROPERTY = "language";
    public static final String LANGUAGE_MAPPINGS_JSON_PROPERTY = "languageMappings";
    public static final String PATTERNS_JSON_PROPERTY = "patterns";
    public static final String FILE_TYPE_MAPPINGS_JSON_PROPERTY = "fileTypeMappings";

    // Working directory
    public static final String WORKING_DIR_JSON_PROPERTY = "workingDir";

    // How LSP4IJ talks to the server, which a language server and a debug adapter say the same way (#2588)
    public static final String SOCKET_JSON_PROPERTY = "socket";
    public static final String SOCKET_MODE_JSON_PROPERTY = "mode";
    public static final String SOCKET_HOST_JSON_PROPERTY = "host";
    public static final String SOCKET_PORT_JSON_PROPERTY = "port";

    private String id;
    private String name;
    private @Nullable String url;
    private Map<String /* OS */, String /* program args */> programArgs;
    private @Nullable String workingDir;
    private @Nullable EnvironmentVariablesData envData;

    private List<ServerMappingSettings> fileTypeMappings;
    private List<ServerMappingSettings> languageMappings;

    private String installerConfiguration;
    private @Nullable String minLsp4ijVersion;
    private @Nullable String lastChanged;
    private @Nullable String language;
    private @Nullable String type;
    private @Nullable String shortDescription;
    private List<ServerMapping> serverMappings;
    private boolean dev;
    private @NotNull List<String> problems = List.of();

    // ---------- Commons for id, name, command

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public boolean isDev() {
        return dev;
    }

    public void setDev(boolean dev) {
        this.dev = dev;
    }

    public @Nullable String getUrl() {
        return url;
    }

    public void setUrl(@Nullable String url) {
        this.url = url;
    }

    public String getProgramArgs() {
        return getOSProgramArgs();
    }

    public String getOSProgramArgs() {
        if (programArgs == null) {
            return null;
        }
        String args = programArgs.get(OS_KEY);
        if (args != null) {
            return args;
        }
        return programArgs.get(DEFAULT_KEY);
    }

    public void setProgramArgs(Map<String, String> programArgs) {
        this.programArgs = programArgs;
    }

    public @Nullable String getWorkingDir() {
        return workingDir;
    }

    public void setWorkingDir(@Nullable String workingDir) {
        this.workingDir = workingDir;
    }

    public @Nullable EnvironmentVariablesData getEnvData() {
        return envData;
    }

    public void setEnvData(@Nullable EnvironmentVariablesData envData) {
        this.envData = envData;
    }

    /**
     * Returns what LSP4IJ couldn't use in the template, such as a socket mode it doesn't know, each as a message which
     * says what it does instead.
     *
     * @return the problems of the template as escaped HTML fragments for validation, empty if it has none.
     */
    public @NotNull List<String> getProblems() {
        return problems;
    }

    public void setProblems(@NotNull List<String> problems) {
        this.problems = List.copyOf(problems);
    }

    // ---------- Commons Methods for file mappings

    public @NotNull List<ServerMappingSettings> getLanguageMappings() {
        if (languageMappings == null) {
            languageMappings = new ArrayList<>();
        }
        return languageMappings;
    }

    public void addLanguageMapping(@NotNull ServerMappingSettings s) {
        if (this.languageMappings == null) {
            this.languageMappings = new ArrayList<>();
        }
        this.languageMappings.add(s);
    }

    public @NotNull List<ServerMappingSettings> getFileTypeMappings() {
        if (fileTypeMappings == null) {
            fileTypeMappings = new ArrayList<>();
        }
        return fileTypeMappings;
    }

    public void addFileTypeMapping(@NotNull ServerMappingSettings s) {
        if (this.fileTypeMappings == null) {
            this.fileTypeMappings = new ArrayList<>();
        }
        this.fileTypeMappings.add(s);
    }

    // ---------- Minimum version of LSP4IJ (#2090)

    /**
     * Returns the minimum version of LSP4IJ that the {@code template.json} says, {@code minLsp4ijVersion}, or null when
     * it says none.
     *
     * @return the minimum version of LSP4IJ of the template, or null.
     */
    public @Nullable String getMinLsp4ijVersion() {
        return minLsp4ijVersion;
    }

    public void setMinLsp4ijVersion(@Nullable String minLsp4ijVersion) {
        this.minLsp4ijVersion = minLsp4ijVersion;
    }

    /**
     * Returns the message which refuses the template when the running LSP4IJ is older than the minimum version that
     * its {@code template.json} or its {@code installer.json} says, as it would misread what it doesn't know, or null
     * otherwise, as for a template without a minimum (#2090).
     *
     * @return the message which refuses the template, or null.
     */
    public @Nullable String checkMinLsp4ijVersion() {
        String template = name != null ? "the template \"" + name + "\"" : "this template";
        String refusal = MinLsp4ijVersion.check(minLsp4ijVersion, StringUtil.capitalize(template));
        if (refusal != null) {
            return refusal;
        }
        return MinLsp4ijVersion.check(MinLsp4ijVersion.read(installerConfiguration), "The installer of " + template);
    }

    // ---------- Version of the template (#2589)

    /**
     * Returns the LSP4IJ release of the last change of the values of the template which its users should get, which
     * its {@code template.json} says as {@code lastChanged}, as {@code "0.31.1"}: a server created from the template
     * stores it as the version of its template, and is offered an update when a later LSP4IJ has a template which
     * changed in a later release. The {@code updateTemplateVersions} task of the build sets it.
     *
     * @return the release in which the template last changed, or null for a template which doesn't say, as one which
     * a user imports: its version is then a hash of its values.
     */
    @ApiStatus.Internal
    public @Nullable String getLastChanged() {
        return lastChanged;
    }

    /**
     * Sets the release of the last change of the values of the template which its users should get
     * ({@link #getLastChanged()}).
     *
     * @param lastChanged the release, or null for a template which doesn't say.
     */
    @ApiStatus.Internal
    public void setLastChanged(@Nullable String lastChanged) {
        this.lastChanged = lastChanged;
    }

    // ---------- What the Choose template popup shows (#2762)

    /**
     * Returns the languages of the template, as its {@code template.json} says them for the Choose template popup, as
     * {@code "C, C++, Objective-C"}: the first column of its row, by which the popup sorts. Unlike the {@code language}
     * of a mapping, it is only shown.
     *
     * @return the languages, or null for a template which doesn't say, whose row shows its name and its id.
     */
    @ApiStatus.Internal
    public @Nullable String getLanguage() {
        return language;
    }

    /**
     * Sets the languages of the template, which the Choose template popup shows ({@link #getLanguage()}).
     *
     * @param language the languages, or null.
     */
    @ApiStatus.Internal
    public void setLanguage(@Nullable String language) {
        this.language = language;
    }

    /**
     * Returns the name of the server of the template, as its {@code template.json} says it for the Choose template
     * popup, as {@code "Metals"} for the Scala language server: the second column of its row, which tells apart two
     * templates of the same languages.
     *
     * @return the name of the server, or null for a template whose id already names it, as {@code gopls}.
     */
    @ApiStatus.Internal
    public @Nullable String getType() {
        return type;
    }

    /**
     * Sets the name of the server of the template, which the Choose template popup shows ({@link #getType()}).
     *
     * @param type the name of the server, or null.
     */
    @ApiStatus.Internal
    public void setType(@Nullable String type) {
        this.type = type;
    }

    /**
     * Returns the description of the template, one sentence, as the {@code description} of its {@code template.json}
     * says it, which the tooltip of its row in the Choose template popup shows. It isn't the description of a language
     * server template, its instructions from a {@code README.md}, which the help button of the New Language Server
     * dialog shows.
     *
     * @return the description, or null.
     */
    @ApiStatus.Internal
    public @Nullable String getShortDescription() {
        return shortDescription;
    }

    /**
     * Sets the description of the template, which the tooltip of the Choose template popup shows
     * ({@link #getShortDescription()}).
     *
     * @param shortDescription the description, or null.
     */
    @ApiStatus.Internal
    public void setShortDescription(@Nullable String shortDescription) {
        this.shortDescription = shortDescription;
    }

    // ---------- Commons Methods for installation

    public String getInstallerConfiguration() {
        return installerConfiguration;
    }

    public void setInstallerConfiguration(String installerConfiguration) {
        this.installerConfiguration = installerConfiguration;
    }

    public String getMatchedMapping(@NotNull VirtualFile file,
                                   @NotNull Project project) {
        Language language = null;
        for (var mapping : getServerMappings()) {
            if (mapping instanceof ServerFileTypeMapping s) {
                if (file.getFileType().equals(s.getFileType())) {
                    return s.getFileType().getName();
                }
            } else if (mapping instanceof ServerFileNamePatternMapping s) {
                String filename = file.getName();
                for (var matcher : s.getFileNameMatchers()) {
                    if (matcher.acceptsCharSequence(filename)) {
                        return matcher.getPresentableString();
                    }
                }
            } else if (mapping instanceof ServerLanguageMapping s) {
                if (language == null) {
                    language = LSPIJUtils.getFileLanguage(file, project);
                }
                if (s.getLanguage().equals(language)) {
                    return language.getDisplayName();
                }
            }
        }
        return null;
    }

    private@NotNull List<ServerMapping> getServerMappings() {
        if (serverMappings == null) {
            serverMappings = getServerMappingsSync();
        }
        return serverMappings;
    }

    private synchronized @NotNull List<ServerMapping> getServerMappingsSync() {
        if (serverMappings != null) {
            return serverMappings;
        }
        List<ServerMappingSettings> allMappings = getAllMappings();
        String serverId = getId() != null ? getId() : "dummy";
        return ServerMappingSettings.toServerMappings(serverId, allMappings);
    }

    public @NotNull List<ServerMappingSettings> getAllMappings() {
        List<ServerMappingSettings> allMappings = new ArrayList<>();
        allMappings.addAll(getLanguageMappings());
        allMappings.addAll(getFileTypeMappings());
        return allMappings;
    }

    /**
     * Returns the terms of the mappings of this template, by which the popup of Choose template... finds it besides
     * its name and id, as a search for the language of a template whose name doesn't say it (#2761): the languages,
     * the names of the file types, the file name patterns and the LSP language ids.
     *
     * @return the terms, each once, in the order of the mappings.
     */
    @ApiStatus.Internal
    public @NotNull List<String> getMappingSearchTerms() {
        return getAllMappings().stream()
                .flatMap(mapping -> Stream.concat(
                        Stream.of(mapping.getLanguage(), mapping.getFileType(), mapping.getLanguageId()),
                        mapping.getFileNamePatterns() != null ? mapping.getFileNamePatterns().stream() : Stream.empty()))
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(term -> !term.isEmpty())
                .distinct()
                .toList();
    }
}
