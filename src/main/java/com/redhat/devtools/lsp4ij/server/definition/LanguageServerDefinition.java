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
package com.redhat.devtools.lsp4ij.server.definition;

import com.intellij.icons.AllIcons;
import com.intellij.ide.lightEdit.LightEdit;
import com.intellij.lang.Language;
import com.intellij.openapi.fileTypes.FileNameMatcher;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypes;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerEnablementSupport;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.features.semanticTokens.DefaultSemanticTokensColorsProvider;
import com.redhat.devtools.lsp4ij.features.semanticTokens.SemanticTokensColorsProvider;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.server.DefaultLauncherBuilder;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.settings.contributors.LanguageServerSettingsContributor;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.Icon;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Base class for Language server definition.
 */
public abstract class LanguageServerDefinition implements LanguageServerFactory, LanguageServerEnablementSupport {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServerDefinition.class);

    private static final int DEFAULT_LAST_DOCUMENTED_DISCONNECTED_TIMEOUT = 5;

    @ApiStatus.Internal
    public static final SemanticTokensColorsProvider DEFAULT_SEMANTIC_TOKENS_COLORS_PROVIDER = new DefaultSemanticTokensColorsProvider();

    private final @NotNull String id;
    private final @NotNull String name;
    private final boolean isSingleton;
    private final String description;
    private final int lastDocumentDisconnectedTimeout;
    private final boolean supportsLightEdit;
    private final @NotNull
    Map<Language, String> languageIdLanguageMappings;
    private final @NotNull
    Map<FileType, String> languageIdFileTypeMappings;
    private final List<Pair<List<FileNameMatcher>, String>> languageIdFileNameMatcherMappings;
    private boolean enabled;
    // Set and reset with the lock, which is not held while the strategy is created
    private final Object workspaceFolderStrategyLock = new Object();
    private volatile @Nullable DefinitionStrategy workspaceFolderStrategy;
    private int workspaceFolderStrategyResets;
    private SemanticTokensColorsProvider semanticTokensColorsProvider;

    private boolean serverInstallerCreated;
    private @Nullable ServerInstaller serverInstaller;
    private @Nullable Boolean hasInstaller;

    private boolean languageServerSettingsContributorCreated;
    private @Nullable LanguageServerSettingsContributor languageServerSettingsContributor;

    public LanguageServerDefinition(@NotNull String id,
                                    @NotNull String name,
                                    String description,
                                    boolean isSingleton,
                                    Integer lastDocumentDisconnectedTimeout,
                                    boolean supportsLightEdit) {
        this(id, name, description, isSingleton, lastDocumentDisconnectedTimeout, supportsLightEdit, true);
    }

    protected LanguageServerDefinition(@NotNull String id,
                                       @NotNull String name,
                                       String description,
                                       boolean isSingleton,
                                       Integer lastDocumentDisconnectedTimeout,
                                       boolean supportsLightEdit,
                                       boolean updateEnabled) {
        this.id = id;
        this.name = name;
        this.description = description;
        this.isSingleton = isSingleton;
        this.lastDocumentDisconnectedTimeout = lastDocumentDisconnectedTimeout != null && lastDocumentDisconnectedTimeout > 0 ? lastDocumentDisconnectedTimeout : DEFAULT_LAST_DOCUMENTED_DISCONNECTED_TIMEOUT;
        this.languageIdLanguageMappings = new ConcurrentHashMap<>();
        this.languageIdFileTypeMappings = new ConcurrentHashMap<>();
        this.languageIdFileNameMatcherMappings = new CopyOnWriteArrayList<>();
        this.supportsLightEdit = supportsLightEdit;
        setSemanticTokensColorsProvider(DEFAULT_SEMANTIC_TOKENS_COLORS_PROVIDER);
        if (updateEnabled) {
            // Enable by default language server
            setEnabled(true, null);
        }
    }

    /**
     * Returns the language server id.
     *
     * @return the language server id.
     */
    @NotNull
    public String getId() {
        return id;
    }

    /**
     * Returns the language server display name.
     *
     * @return the language server display name.
     */
    @NotNull
    public String getDisplayName() {
        return name;
    }

    /**
     * Returns the language server description.
     *
     * @return the language server description.
     */
    public String getDescription() {
        return description;
    }

    /**
     * Returns true if the language server is a singleton and false otherwise.
     *
     * @return true if the language server is a singleton and false otherwise.
     */
    public boolean isSingleton() {
        return isSingleton;
    }

    /**
     * Returns true if the workspace folder strategy spreads the files of a project over several language server instances.
     *
     * @return true if the workspace folder strategy spreads the files of a project over several language server instances.
     * @see WorkspaceFolderStrategy#hasServerInstances()
     */
    @ApiStatus.Internal
    public boolean hasServerInstances() {
        return getWorkspaceFolderStrategy().strategy().hasServerInstances();
    }

    /**
     * Returns the root of the language server instance that serves the given file, and null if no instance serves it.
     * A strategy can do I/O here, so don't call this method in a synchronized block.
     *
     * @param file    the file.
     * @param project the project.
     * @return the root of the language server instance that serves the given file, and null if no instance serves it.
     */
    @ApiStatus.Internal
    public @Nullable WorkspaceFolder getServerInstanceRoot(@NotNull VirtualFile file,
                                                           @NotNull Project project) {
        var strategy = getWorkspaceFolderStrategy();
        try {
            var root = strategy.strategy().getServerInstanceRoot(file, project, strategy.fileUriSupport());
            return root != null ? normalizeServerInstanceRoot(root, strategy) : null;
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (Exception e) {
            // A failing strategy must not stop the other language servers of the file
            LOGGER.warn("Cannot get the language server instance of '" + file.getUrl() + "' for the language server '" + id + "'", e);
            return null;
        }
    }

    /**
     * Returns the given root of a language server instance with the URI that LSP4IJ gives its directory, so that a
     * directory has one instance however the URI of its root is written.
     *
     * @param root the root of a language server instance.
     * @return the given root with the URI that LSP4IJ gives its directory, or the given root if it has no directory.
     */
    @ApiStatus.Internal
    public @NotNull WorkspaceFolder normalizeServerInstanceRoot(@NotNull WorkspaceFolder root) {
        return normalizeServerInstanceRoot(root, getWorkspaceFolderStrategy());
    }

    private static @NotNull WorkspaceFolder normalizeServerInstanceRoot(@NotNull WorkspaceFolder root,
                                                                        @NotNull DefinitionStrategy strategy) {
        String uri = FileUriSupport.normalize(root.getUri(), strategy.fileUriSupport());
        return uri.equals(root.getUri()) ? root : new WorkspaceFolder(uri, root.getName());
    }

    /**
     * Drops the workspace folder strategy, for a definition whose strategy has changed or which goes.
     */
    @ApiStatus.Internal
    public void resetWorkspaceFolderStrategy() {
        DefinitionStrategy strategy;
        synchronized (workspaceFolderStrategyLock) {
            strategy = workspaceFolderStrategy;
            workspaceFolderStrategy = null;
            // A strategy that is being created meanwhile can come from the configuration before, so it is not kept
            workspaceFolderStrategyResets++;
        }
        if (strategy != null) {
            strategy.dispose();
        }
    }

    /**
     * Returns the workspace folder strategy, which decides about the language server instance before there is one,
     * so without a language server: it comes from client features that have none, which also give the file URI
     * support of the strategy.
     */
    private @NotNull DefinitionStrategy getWorkspaceFolderStrategy() {
        while (true) {
            var strategy = workspaceFolderStrategy;
            if (strategy != null) {
                return strategy;
            }
            int resets;
            synchronized (workspaceFolderStrategyLock) {
                resets = workspaceFolderStrategyResets;
            }
            // Without the lock: the client features come from the plugin, and the strategy can be asked for meanwhile
            var created = createWorkspaceFolderStrategy();
            synchronized (workspaceFolderStrategyLock) {
                if (workspaceFolderStrategy == null && resets == workspaceFolderStrategyResets) {
                    workspaceFolderStrategy = created;
                    return created;
                }
            }
            // Another thread kept its strategy first, or a reset came meanwhile, after which this one can be outdated
            created.dispose();
        }
    }

    private @NotNull DefinitionStrategy createWorkspaceFolderStrategy() {
        LSPClientFeatures clientFeatures = null;
        try {
            clientFeatures = createClientFeatures();
            clientFeatures.setServerDefinition(this);
            return new DefinitionStrategy(clientFeatures.getWorkspaceFolderFeature().getStrategy(), clientFeatures);
        } catch (ProcessCanceledException e) {
            if (clientFeatures != null) {
                clientFeatures.dispose();
            }
            throw e;
        } catch (Exception e) {
            if (clientFeatures != null) {
                clientFeatures.dispose();
            }
            // A strategy can need the language server: one instance per project works without it
            LOGGER.warn("Cannot get the workspace folder strategy of the language server '" + id + "'", e);
            return new DefinitionStrategy(WorkspaceFolderStrategy.getDefault(), null);
        }
    }

    /**
     * The workspace folder strategy of a definition, with the client features that gave it, which also give its file
     * URI support. A strategy that could not be created is the default one, without client features.
     */
    private record DefinitionStrategy(@NotNull WorkspaceFolderStrategy strategy,
                                      @Nullable LSPClientFeatures clientFeatures) {

        @NotNull FileUriSupport fileUriSupport() {
            return clientFeatures != null ? clientFeatures : FileUriSupport.DEFAULT;
        }

        void dispose() {
            if (clientFeatures != null) {
                // Only the strategy and the file URI support were used
                clientFeatures.dispose();
            }
        }
    }

    public int getLastDocumentDisconnectedTimeout() {
        return lastDocumentDisconnectedTimeout;
    }

    /**
     * Returns true if the language server definition is enabled and false otherwise: it is not while it is switched
     * off for the IDE session, as by a stop, nor while the user switched it off in its settings, in all projects or in
     * the given project, see {@link #isDisabledInSettings(Project)}.
     *
     * @param project the project.
     * @return true if the language server definition is enabled and false otherwise.
     */
    @Override
    public boolean isEnabled(@NotNull Project project) {
        return enabled && !isDisabledInSettings(project);
    }

    /**
     * Returns true if the user switched this language server off in its settings, in all projects or in the given
     * project, which keeps it off after a restart of the IDE, whatever else switches it on. Its language servers, its
     * file associations and {@link LanguageServerManager#start} check it apart from
     * {@link #isEnabled(Project)}.
     *
     * @param project the project.
     * @return true if the user switched this language server off in its settings.
     * @see LanguageServerEnablement
     */
    @ApiStatus.Internal
    public final boolean isDisabledInSettings(@NotNull Project project) {
        return LanguageServerEnablement.getDisabledScope(this, project) != null;
    }

    /**
     * Set enabled the language server definition.
     *
     * @param enabled enabled the language server definition.
     * @param project the project and null otherwise.
     */
    public void setEnabled(boolean enabled, @Nullable Project project) {
        this.enabled = enabled;
    }

    @ApiStatus.Internal
    public void removeAssociations() {
        this.languageIdLanguageMappings.clear();
        this.languageIdFileTypeMappings.clear();
        this.languageIdFileNameMatcherMappings.clear();
    }

    public void registerAssociation(@NotNull Language language, @NotNull String languageId) {
        this.languageIdLanguageMappings.put(language, languageId);
    }

    public void registerAssociation(@NotNull FileType fileType, @NotNull String languageId) {
        this.languageIdFileTypeMappings.put(fileType, languageId);
    }

    public void registerAssociation(List<FileNameMatcher> matchers, String languageId) {
        this.languageIdFileNameMatcherMappings.add(Pair.create(matchers, languageId));
    }

    @ApiStatus.Internal
    public void unregisterAssociation(@NotNull Language language) {
        this.languageIdLanguageMappings.remove(language);
    }

    @ApiStatus.Internal
    public void unregisterAssociation(@NotNull FileType fileType) {
        this.languageIdFileTypeMappings.remove(fileType);
    }

    @ApiStatus.Internal
    public void unregisterFileNamePatternAssociation(@NotNull Set<String> presentablePatterns,
                                                     @Nullable String languageId) {
        this.languageIdFileNameMatcherMappings.removeIf(p -> {
            if (!java.util.Objects.equals(p.getSecond(), languageId)) {
                return false;
            }
            Set<String> existing = p.getFirst().stream()
                    .map(FileNameMatcher::getPresentableString)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            return existing.equals(presentablePatterns);
        });
    }

    public Map<Language, String> getLanguageMappings() {
        return languageIdLanguageMappings;
    }

    public Map<FileType, String> getFileTypeMappings() {
        return languageIdFileTypeMappings;
    }

    public List<Pair<List<FileNameMatcher>, String>> getFilenameMatcherMappings() {
        return languageIdFileNameMatcherMappings;
    }

    /**
     * Creates the {@link Launcher.Builder} used to build the LSP launcher.
     *
     * <p>The default implementation returns a {@link DefaultLauncherBuilder}. Subclasses
     * can override this to return a custom builder, but the preferred extension point
     * is {@link LSPClientFeatures#createLauncherBuilder()} which avoids requiring
     * a custom {@link LanguageServerDefinition}.</p>
     *
     * @param clientFeatures the client features.
     * @param <S>            the language server interface type.
     * @return the launcher builder.
     */
    public <S extends LanguageServer> Launcher.Builder<S> createLauncherBuilder(@NotNull LSPClientFeatures clientFeatures) {
        return new DefaultLauncherBuilder<>(clientFeatures);
    }

    public boolean supportsCurrentEditMode(@NotNull Project project) {
        return (supportsLightEdit || !LightEdit.owns(project));
    }

    public Icon getIcon() {
        return AllIcons.Webreferences.Server;
    }


    @NotNull
    public SemanticTokensColorsProvider getSemanticTokensColorsProvider() {
        return semanticTokensColorsProvider;
    }

    public void setSemanticTokensColorsProvider(@NotNull SemanticTokensColorsProvider semanticTokensColorsProvider) {
        this.semanticTokensColorsProvider = semanticTokensColorsProvider;
    }

    /**
     * Returns the LSP language id defined in mapping otherwise null.
     *
     * @param file the PsiFile file.
     * @return the LSP language id or null.
     */
    @Nullable
    public String getLanguageIdOrNull(@NotNull PsiFile file) {
        return getLanguageId(file.getLanguage(), file.getFileType(), file.getName(), true);
    }

    /**
     * Returns the LSP language id defined in mapping otherwise the {@link Language#getID()} otherwise the {@link FileType#getName()} otherwise 'unknown'.
     *
     * @param file the PsiFile file.
     * @return the LSP language id.
     */
    @NotNull
    public String getLanguageId(@NotNull PsiFile file) {
        return getLanguageId(file.getLanguage(), file.getFileType(), file.getName());
    }

    /**
     * Returns the LSP language id defined in mapping otherwise the {@link Language#getID()} otherwise the {@link FileType#getName()} otherwise 'unknown'.
     *
     * @param file the virtual file.
     * @param project the project.
     * @return the LSP language id.
     */
    @NotNull
    public String getLanguageId(@Nullable VirtualFile file,
                                @NotNull Project project) {
        if (file == null) {
            return FileTypes.UNKNOWN.getName().toLowerCase(Locale.ROOT);
        }
        Language language = LSPIJUtils.getFileLanguage(file, project);
        return getLanguageId(language, file.getFileType(), file.getName());
    }

    /**
     * Returns the LSP language id defined in mapping otherwise the {@link Language#getID()} otherwise the {@link FileType#getName()} otherwise 'unknown'.
     *
     * @param language the language.
     * @param fileType the file type.
     * @param fileName the file name.
     * @return the LSP language id.
     */
    @NotNull
    public String getLanguageId(@Nullable Language language,
                                @Nullable FileType fileType,
                                @NotNull String fileName) {
        return getLanguageId(language, fileType, fileName, false);
    }
    /**
     * Returns the LSP language id defined in mapping otherwise the {@link Language#getID()} otherwise the {@link FileType#getName()} otherwise 'unknown'.
     *
     * @param language the language.
     * @param fileType the file type.
     * @param fileName the file name.
     * @param nullIfNotFound returns null if not found.
     * @return the LSP language id.
     */
    @Nullable
    private String getLanguageId(@Nullable Language language,
                                 @Nullable FileType fileType,
                                 @NotNull String fileName,
                                 boolean nullIfNotFound) {
        // 1. Try to get the LSP languageId by using language mapping
        String languageId = getLanguageId(language);
        if (languageId != null) {
            return languageId;
        }

        // 2. Try to get the LSP languageId by using the fileType mapping
        languageId = getLanguageId(fileType);
        if (languageId != null) {
            return languageId;
        }

        // 3. Try to get the LSP languageId by using the file name pattern mapping
        languageId = getLanguageId(fileName);
        if (languageId != null) {
            return languageId;
        }

        // At this step there is no mapping
        if (nullIfNotFound) {
            return null;
        }

        // We return the language Id if it exists or file type name
        // with 'lower case' to try to map the recommended languageId specified at
        // https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocumentItem
        if (language != null) {
            // The language exists, use its ID with lower case
            return language.getID().toLowerCase(Locale.ROOT);
        }
        // Returns the existing file type or 'unknown' with lower case
        return fileName.toLowerCase(Locale.ROOT);
    }

    /**
     * @return The language ID that this wrapper is dealing with if defined in the
     * language mapping for the language server
     */
    @Nullable
    public String getLanguageId(@Nullable Language language) {
        while (language != null) {
            String languageId =  languageIdLanguageMappings.get(language);
            if (languageId != null) {
                return languageId;
            }
            language = language.getBaseLanguage();
        }
        return null;
    }

    /**
     * @return The language ID that this wrapper is dealing with if defined in the
     * file type mapping for the language server
     */
    @Nullable
    public String getLanguageId(@Nullable FileType fileType) {
        if (fileType == null) {
            return null;
        }
        return languageIdFileTypeMappings.get(fileType);
    }
    /**
     * @return The language ID that this wrapper is dealing with if defined in the
     * file type mapping for the language server
     */
    public @Nullable String getLanguageId(String filename) {
        for (var mapping : languageIdFileNameMatcherMappings) {
            for (var matcher : mapping.getFirst()) {
                if (matcher.acceptsCharSequence(filename)) {
                    return mapping.getSecond();
                }
            }
        }
        return null;
    }

    /**
     * Returns the global installer and null otherwise.
     *
     * @return the global installer and null otherwise.
     */
    public @Nullable ServerInstaller getServerInstaller() {
        if (serverInstallerCreated) {
            return serverInstaller;
        }
        return getServerInstallerSync();
    }

    private synchronized @Nullable ServerInstaller getServerInstallerSync() {
        if (serverInstallerCreated) {
            return serverInstaller;
        }
        serverInstaller = createServerInstaller();
        serverInstallerCreated = true;
        return serverInstaller;
    }

    /**
     * Returns true if the server definition has an installer and false otherwise.
     *
     * @return  true if the server definition has an installer and false otherwise.
     */
    public boolean hasInstaller() {
        if (getServerInstaller() != null) {
            // Global installer
            return true;
        }
        if (hasInstaller != null) {
            return hasInstaller;
        }
        // We cache the installer to avoid creating client features on each call of this method.
        hasInstaller = hasInstallerSync();
        return hasInstaller;
    }

    synchronized boolean hasInstallerSync() {
        try {
            return createClientFeatures().getServerInstaller() != null;
        }
        catch(Throwable e) {
            // Ignore error
            return false;
        }
    }

    public @Nullable LanguageServerSettingsContributor getLanguageServerSettingsContributor() {
        if (languageServerSettingsContributorCreated) {
            return languageServerSettingsContributor;
        }
        return getLanguageServerSettingsContributorSync();
    }

    private synchronized @Nullable LanguageServerSettingsContributor getLanguageServerSettingsContributorSync() {
        if (languageServerSettingsContributorCreated) {
            return languageServerSettingsContributor;
        }
        languageServerSettingsContributor = createLanguageServerSettingsContributor();
        languageServerSettingsContributorCreated = true;
        return languageServerSettingsContributor;
    }

}
