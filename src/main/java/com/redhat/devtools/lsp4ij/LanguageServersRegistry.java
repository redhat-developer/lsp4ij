/*******************************************************************************
 * Copyright (c) 2019 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.codeInsight.hints.ProviderInfo;
import com.intellij.codeInsight.hints.declarative.InlayProviderInfo;
import com.intellij.lang.Language;
import com.intellij.lang.findUsages.EmptyFindUsagesProvider;
import com.intellij.lang.findUsages.LanguageFindUsages;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.extensions.ExtensionPointListener;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.fileTypes.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.LightVirtualFile;
import com.redhat.devtools.lsp4ij.features.color.LSPColorProvider;
import com.redhat.devtools.lsp4ij.features.documentContent.DocumentContentFile;
import com.redhat.devtools.lsp4ij.features.inlayhint.LSPInlayHintsProvider;
import com.redhat.devtools.lsp4ij.features.semanticTokens.SemanticTokensColorsProvider;
import com.redhat.devtools.lsp4ij.internal.SimpleLanguageUtils;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.launching.UserDefinedInputSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.server.definition.*;
import com.redhat.devtools.lsp4ij.server.definition.extension.*;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.usages.LSPFindUsagesProvider;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.JobKt;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.templates.ServerMappingSettings.toServerMappingSettings;
import static com.redhat.devtools.lsp4ij.templates.ServerMappingSettings.toServerMappings;

/**
 * Language servers registry.
 */
public class LanguageServersRegistry implements Disposable {
    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServersRegistry.class);

    public static LanguageServersRegistry getInstance() {
        return ApplicationManager.getApplication().getService(LanguageServersRegistry.class);
    }

    private @Nullable Set<Language> supportedLanguages;

    // Concurrent: mutated by EP listener callbacks on any thread; read from many call sites.
    private final Map<String, LanguageServerDefinition> serverDefinitions = new ConcurrentHashMap<>();

    private final List<LanguageServerFileAssociation> fileAssociations = new CopyOnWriteArrayList<>();

    private final Map<String /* languageId (ex : typescript) */,
            List<String> /* file extensions (ex : ts) */> languageIdFileExtensionsCache = new ConcurrentHashMap<>();

    private final Collection<LanguageServerDefinitionListener> listeners = new CopyOnWriteArrayList<>();

    // Volatile + replaced wholesale so readers never see a half-rebuilt state.
    private volatile Map<String, List<InlayProviderInfo>> declarativeInlayHintsProviders = Map.of();

    private volatile List<ProviderInfo<?>> inlayHintsProviders = List.of();

    private final Set<Language> customLanguageFindUsages = ConcurrentHashMap.newKeySet();

    // Tracks our registrations with the platform-side LanguageFindUsages so we can unregister
    // them; otherwise the platform retains a hard ref to the contributing plugin's Language.
    private final Map<Language, LSPFindUsagesProvider> registeredFindUsagesProviders = new ConcurrentHashMap<>();

    // The scope of the extension point listeners, which dispose() cancels, so that they end with this service, as with
    // a Disposable as their parent: ExtensionPoint's overload with a scope is public, unlike ExtensionPointName's,
    // which is internal up to 2026.2 (#2274), and the one with a Disposable is deprecated (#1971). The CoroutineScope
    // that a service can get in its constructor ends earlier: when LSP4IJ is unloaded, before the extensions of the
    // plugins unloaded with it are removed
    private final CoroutineScope extensionPointListenersScope = CoroutineScopeKt.CoroutineScope(JobKt.Job(null));

    private LanguageServersRegistry() {
        initialize();
        registerExtensionPointListeners();
    }

    private void initialize() {
        // Load language servers / mappings / semanticTokensColorsProvider from user extension point
        loadServersAndMappingsFromExtensionPoint();

        // Load language servers / mappings from user settings
        loadServersAndMappingFromSettings();
        updateLanguages();
    }

    private void registerExtensionPointListeners() {
        registerEpListener(ServerExtensionPointBean.EP_NAME,
                this::handleServerExtensionAdded,
                this::handleServerExtensionRemoved);
        registerEpListener(LanguageMappingExtensionPointBean.EP_NAME,
                this::handleLanguageMappingAdded,
                this::handleLanguageMappingRemoved);
        registerEpListener(FileTypeMappingExtensionPointBean.EP_NAME,
                this::handleFileTypeMappingAdded,
                this::handleFileTypeMappingRemoved);
        registerEpListener(FileNamePatternMappingExtensionPointBean.EP_NAME,
                this::handleFileNamePatternMappingAdded,
                this::handleFileNamePatternMappingRemoved);
        registerEpListener(SemanticTokensColorsProviderExtensionPointBean.EP_NAME,
                this::handleSemanticTokensColorsProviderAdded,
                this::handleSemanticTokensColorsProviderRemoved);
    }

    private <T> void registerEpListener(@NotNull ExtensionPointName<T> epName,
                                        @NotNull java.util.function.Consumer<T> onAdded,
                                        @NotNull java.util.function.Consumer<T> onRemoved) {
        var listener = new ExtensionPointListener<T>() {
            @Override
            public void extensionAdded(@NotNull T extension, @NotNull PluginDescriptor pluginDescriptor) {
                try {
                    onAdded.accept(extension);
                } catch (Exception e) {
                    LOGGER.error("Error while handling extensionAdded for {}", epName.getName(), e);
                }
            }

            @Override
            public void extensionRemoved(@NotNull T extension, @NotNull PluginDescriptor pluginDescriptor) {
                try {
                    onRemoved.accept(extension);
                } catch (Exception e) {
                    LOGGER.error("Error while handling extensionRemoved for {}", epName.getName(), e);
                }
            }
        };
        epName.getPoint().addExtensionPointListener(extensionPointListenersScope, false, listener);
    }

    @Override
    public void dispose() {
        // Removes the extension point listeners
        CoroutineScopeKt.cancel(extensionPointListenersScope, null);
        // Undo platform-side LanguageFindUsages registrations: on lsp4ij's own unload, no
        // updateLanguages() call would otherwise prune them.
        for (var entry : registeredFindUsagesProviders.entrySet()) {
            try {
                LanguageFindUsages.INSTANCE.removeExplicitExtension(entry.getKey(), entry.getValue());
            } catch (Exception e) {
                LOGGER.warn("Error while unregistering LSPFindUsagesProvider for language '{}'", entry.getKey().getID(), e);
            }
        }
        registeredFindUsagesProviders.clear();
        // Disposes the client features that gave the workspace folder strategies, which can come from other plugins
        for (var definition : serverDefinitions.values()) {
            definition.resetWorkspaceFolderStrategy();
        }
    }

    private void loadServersAndMappingsFromExtensionPoint() {
        Map<String /* server id */, List<ServerMapping>> mappings = new HashMap<>();
        Map<String /* server id */, SemanticTokensColorsProvider> semanticTokensColorsProviders = new HashMap<>();

        // Load language mappings from extensions point
        for (LanguageMappingExtensionPointBean extension : LanguageMappingExtensionPointBean.EP_NAME.getExtensions()) {
            Language language = Language.findLanguageByID(extension.language);
            if (language != null) {
                String serverId = extension.serverId;
                List<ServerMapping> mappingsForServer = mappings.computeIfAbsent(serverId, k -> new ArrayList<>());
                @Nullable String languageId = extension.languageId;
                mappingsForServer.add(new ServerLanguageMapping(language, serverId, languageId, extension.getDocumentMatcher()));
            }
        }

        // Load fileType mappings from extensions point
        for (FileTypeMappingExtensionPointBean extension : FileTypeMappingExtensionPointBean.EP_NAME.getExtensions()) {
            FileType fileType = FileTypeManager.getInstance().findFileTypeByName(extension.fileType);
            if (fileType != null) {
                String serverId = extension.serverId;
                List<ServerMapping> mappingsForServer = mappings.computeIfAbsent(serverId, k -> new ArrayList<>());
                @Nullable String languageId = extension.languageId;
                mappingsForServer.add(new ServerFileTypeMapping(fileType, extension.serverId, languageId, extension.getDocumentMatcher()));
            }
        }

        // Load file name patterns mappings from extensions point
        for (FileNamePatternMappingExtensionPointBean extension : FileNamePatternMappingExtensionPointBean.EP_NAME.getExtensions()) {
            String serverId = extension.serverId;
            List<ServerMapping> mappingsForServer = mappings.computeIfAbsent(serverId, k -> new ArrayList<>());
            @Nullable String languageId = extension.languageId;
            List<String> patterns = Arrays.asList(extension.patterns.split(";"));
            mappingsForServer.add(new ServerFileNamePatternMapping(patterns, extension.serverId, languageId, extension.getDocumentMatcher()));
        }

        // Load semantic tokens colors providers from extensions point
        for (SemanticTokensColorsProviderExtensionPointBean extension : SemanticTokensColorsProviderExtensionPointBean.EP_NAME.getExtensions()) {
            String serverId = extension.serverId;
            try {
                semanticTokensColorsProviders.put(serverId, extension.getSemanticTokensColorsProvider());
            } catch (Exception e) {
                LOGGER.warn("Error while creating custom semanticTokensColorsProvider for server id='{}'.", serverId, e);
            }
        }

        // Load language servers from extensions point
        for (ServerExtensionPointBean server : ServerExtensionPointBean.EP_NAME.getExtensions()) {
            String serverId = server.id;
            if (serverId != null && !serverId.isEmpty()) {
                List<ServerMapping> mappingsForServer = mappings.getOrDefault(serverId, Collections.emptyList());
                mappings.remove(serverId);
                var serverDefinition = new ExtensionLanguageServerDefinition(server);
                SemanticTokensColorsProvider semanticTokensColorsProvider = semanticTokensColorsProviders.get(serverId);
                if (semanticTokensColorsProvider != null) {
                    serverDefinition.setSemanticTokensColorsProvider(semanticTokensColorsProvider);
                }
                addServerDefinitionWithoutNotification(serverDefinition, mappingsForServer, false);
            }
        }

        for (List<ServerMapping> mappingsPerServer : mappings.values()) {
            for (ServerMapping mapping : mappingsPerServer) {
                LOGGER.warn(getServerNotAvailableMessage(mapping));
            }
        }
    }

    private void loadServersAndMappingFromSettings() {
        try {
            for (var settings : UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings()) {
                String serverId = settings.getServerId();
                if (serverId != null) {
                    var globalSettings = GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(serverId);
                    List<ServerMapping> mappings = toServerMappings(serverId, settings.getMappings());
                    // Register server definition from settings
                    addServerDefinitionWithoutNotification(createUserDefinedServerDefinition(serverId, settings, globalSettings),
                            mappings, false);
                }
            }
        } catch (Exception e) {
            LOGGER.error("Error while loading user defined language servers from settings", e);
        }
    }

    /**
     * Returns the definition of a user-defined language server, from its settings.
     *
     * @param serverId       the id of the language server.
     * @param settings       the user-defined language server's settings.
     * @param globalSettings the language server's global settings, or null if it has none.
     * @return the definition of the user-defined language server.
     */
    static @NotNull UserDefinedLanguageServerDefinition createUserDefinedServerDefinition(
            @NotNull String serverId,
            @NotNull UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings settings,
            @Nullable LanguageServerSettings.LanguageServerDefinitionSettings globalSettings) {
        var definition = new UserDefinedLanguageServerDefinition(
                serverId,
                settings.getTemplateId(),
                settings.getServerName(),
                settings.getServerUrl(),
                "",
                settings.getCommandLine(),
                settings.getWorkingDir(),
                settings.getUserEnvironmentVariables(),
                settings.isIncludeSystemEnvironmentVariables(),
                globalSettings != null ? globalSettings.getConfigurationContent() : null,
                globalSettings == null || globalSettings.isExpandConfiguration(),
                globalSettings != null ? globalSettings.getConfigurationSchemaContent() : null,
                globalSettings != null ? globalSettings.getInitializationOptionsContent() : null,
                globalSettings != null ? globalSettings.getExperimentalContent() : null,
                settings.getClientConfigurationContent(),
                settings.getInstallerConfigurationContent(),
                settings.getWorkspaceFolderStrategyConfiguration());
        definition.setTransport(settings.getTransport());
        definition.setInputs(UserDefinedInputSettings.toInputs(settings.getInputs()));
        definition.setInputValues(settings.getInputValues());
        definition.setTemplateBase(settings.getTemplateBase());
        definition.setIgnoredTemplateVersion(settings.getIgnoredTemplateVersion());
        return definition;
    }

    /**
     * Collect languages from the declared mappings and associate
     * for each language an instance of LSPInlayHintsProvider, LSPColorProvider
     * LSPFindUsagesProvider to activate inlay hint, color, and find usages for those languages.
     */
    private void updateLanguages() {
        var supportedLanguages = getSupportedLanguages(true);
        // register LSPInlayHintsProvider automatically
        // for all languages associated with a language server.
        updateDeclarativeInlayHintsProviders(supportedLanguages);
        // register LSPColorProvider automatically
        // for all languages associated with a language server.
        updateInlayHintsProviders(supportedLanguages);
        // register LSPFindUsagesProvider automatically
        // for all languages associated with a language server.
        updateFindUsagesProvider(supportedLanguages);
    }

    /**
     * Returns all distinct {@link Language} instances that are currently associated
     * with at least one registered {@link LanguageServerDefinition}.
     * <p>
     * A language is considered <em>supported</em> if it is linked to a language server
     * through a {@link LanguageServerFileAssociation}. This includes mappings defined
     * by language, file type, or file name pattern. Additionally, fallback languages
     * such as {@code textmate} and {@code PlainTextLanguage.INSTANCE} are included to
     * ensure proper LSP support for files without a specific language.
     * </p>
     *
     * @return a non-null set of distinct supported languages (may be empty)
     * @see #getSupportedLanguages(boolean)
     * @see #computeSupportedLanguages()
     */
    public @NotNull Set<Language> getSupportedLanguages() {
        return getSupportedLanguages(false);
    }

    /**
     * Returns all distinct {@link Language} instances supported by the currently
     * registered {@link LanguageServerDefinition}s.
     * <p>
     * This method optionally recomputes the supported languages from the current
     * {@link LanguageServerFileAssociation}s if {@code refresh} is {@code true}.
     * Otherwise, it may return a cached result from a previous computation.
     * </p>
     *
     * @param refreshCache if {@code true}, forces a recomputation of supported languages;
     *                     if {@code false}, may return cached data
     * @return a non-null set of distinct supported languages (may be empty)
     * @see #computeSupportedLanguages()
     * @see #getSupportedLanguages()
     */
    public @NotNull Set<Language> getSupportedLanguages(boolean refreshCache) {
        if (supportedLanguages != null && !refreshCache) {
            return supportedLanguages;
        }
        supportedLanguages = computeSupportedLanguages();
        return supportedLanguages;
    }

    /**
     * Computes and returns all distinct {@link Language} instances that are currently
     * associated with registered {@link LanguageServerDefinition}s.
     * <p>
     * This method scans all {@link LanguageServerFileAssociation}s to determine which
     * languages are mapped to an active language server. Associations can be based on
     * language ID, file type, or file name pattern. The resulting set may also include
     * fallback languages such as {@code textmate} or {@code PlainTextLanguage.INSTANCE}
     * to ensure basic LSP support for untyped files.
     * </p>
     * <p>
     * Unlike {@link #getSupportedLanguages()}, this method always recomputes the result
     * and does not rely on cached values.
     * </p>
     *
     * @return a non-null set of distinct supported languages (may be empty)
     * @see #getSupportedLanguages()
     * @see LanguageServerFileAssociation
     */
    private @NotNull Set<Language> computeSupportedLanguages() {
        List<Pair<Language, List<FileNameMatcher>>> languageMatchers = null;
        Set<Language> distinctLanguages = new HashSet<>();
        for (var association : fileAssociations) {
            var language = association.getLanguage();
            if (language != null) {
                // case1: Language mapping
                distinctLanguages.add(language);
            } else {
                var fileType = association.getFileType();
                if (fileType != null) {
                    // case 2: FileType mapping, collect the language is file type is a LanguageFileType
                    if (fileType instanceof LanguageFileType languageFileType) {
                        language = languageFileType.getLanguage();
                        distinctLanguages.add(language);
                    }
                } else {
                    var fileNameMatchers = association.getFileNameMatchers();
                    if (fileNameMatchers != null) {
                        // case 3: file name matchers mapping
                        if (languageMatchers == null) {
                            // Initialize list of Language /  List<FileNameMatcher> by using the standard IntelliJ registered file types.
                            languageMatchers = new ArrayList<>();
                            FileTypeManager fileTypeManager = FileTypeManager.getInstance();
                            for (FileType ft : fileTypeManager.getRegisteredFileTypes()) {
                                if (ft instanceof LanguageFileType languageFileType) {
                                    languageMatchers.add(Pair.create(languageFileType.getLanguage(), fileTypeManager.getAssociations(languageFileType)));
                                }
                            }
                        }
                        // Loop for file name matchers mappings to try to get languages
                        for (var fileNameMatcher : fileNameMatchers) {
                            String fileName = fileNameMatcher.getPresentableString();
                            for (var languageMatcher : languageMatchers) {
                                if (match(fileName, languageMatcher.getSecond())) {
                                    distinctLanguages.add(languageMatcher.getFirst());
                                }
                            }
                        }
                    }
                }
            }
        }
        // When a file is not linked to a language
        //  - if the file is associated to a textmate to support syntax coloration
        //  - otherwise if the file is associated (by default) to plain/text file type
        // the language received in InlayHintProviders
        // is "textmate" / "TEXT" language, we add them to support
        // LSP codeLens, inlayHint, color for a file which is not linked to a language.
        distinctLanguages.addAll(SimpleLanguageUtils.getSupportedSimpleLanguages());
        // When a file is not linked to a language (just with a file type) and not linked to a textmate,
        // the language received in InlayHintProviders is plain/text, we add it to support
        // LSP inlayHint, color for a file which is not linked to a language.
        distinctLanguages.add(PlainTextLanguage.INSTANCE);
        return distinctLanguages;
    }

    private static boolean match(@NotNull String fileName,
                                 @NotNull List<FileNameMatcher> matchers) {
        for (var matcher : matchers) {
            if (matcher.acceptsCharSequence(fileName)) {
                return true;
            }
        }
        return false;
    }

    private void updateDeclarativeInlayHintsProviders(Set<Language> distinctLanguages) {
        LSPInlayHintsProvider lspInlayHintsProvider = new LSPInlayHintsProvider();
        Map<String, List<InlayProviderInfo>> next = new HashMap<>();
        for (Language language : distinctLanguages) {
            List<InlayProviderInfo> hints = new ArrayList<>();
            hints.add(new InlayProviderInfo(lspInlayHintsProvider, LSPInlayHintsProvider.getProviderId(language.getID()), Collections.emptySet(), true, LanguageServerBundle.message("lsp.hints.declarative.provider.name")));
            next.put(language.getID(), hints);
        }
        declarativeInlayHintsProviders = Map.copyOf(next);
    }

    private void updateInlayHintsProviders(Set<Language> distinctLanguages) {
        LSPColorProvider lspColorProvider = new LSPColorProvider();
        List<ProviderInfo<?>> next = new ArrayList<>(distinctLanguages.size());
        for (Language language : distinctLanguages) {
            next.add(new ProviderInfo<>(language, lspColorProvider));
        }
        inlayHintsProviders = List.copyOf(next);
    }

    private void updateFindUsagesProvider(Set<Language> distinctLanguages) {
        customLanguageFindUsages.clear();
        // Drop platform registrations for languages no longer backed by any LSP server; otherwise
        // LanguageFindUsages keeps a hard ref to the unloading plugin's Language.
        var staleEntries = new ArrayList<Map.Entry<Language, LSPFindUsagesProvider>>();
        for (var entry : registeredFindUsagesProviders.entrySet()) {
            if (!distinctLanguages.contains(entry.getKey())) {
                staleEntries.add(entry);
            }
        }
        for (var entry : staleEntries) {
            LanguageFindUsages.INSTANCE.removeExplicitExtension(entry.getKey(), entry.getValue());
            registeredFindUsagesProviders.remove(entry.getKey());
        }
        LSPFindUsagesProvider provider = new LSPFindUsagesProvider();
        for (Language language : distinctLanguages) {
            if (registeredFindUsagesProviders.containsKey(language)) {
                continue;
            }
            var existingProviders = LanguageFindUsages.INSTANCE.allForLanguage(language);
            if (existingProviders.isEmpty() || (existingProviders.size() == 1 && existingProviders.get(0) instanceof EmptyFindUsagesProvider)) {
                LanguageFindUsages.INSTANCE.addExplicitExtension(language, provider);
                registeredFindUsagesProviders.put(language, provider);
            } else {
                customLanguageFindUsages.add(language);
            }
        }
    }

    /**
     * Returns true if the given language is associated to a custom FindUsagesProvider and false otherwise.
     *
     * @param language the language.
     * @return true if the given language is associated to a custom FindUsagesProvider and false otherwise.
     */
    public boolean hasCustomLanguageFindUsages(@Nullable Language language) {
        return language != null && customLanguageFindUsages.contains(language);
    }

    private static String getServerNotAvailableMessage(ServerMapping mapping) {
        StringBuilder message = new StringBuilder("server '");
        message.append(mapping.getServerId());
        message.append("' for mapping IntelliJ ");
        if (mapping instanceof ServerLanguageMapping languageMapping) {
            message.append("language '");
            message.append(languageMapping.getLanguage());
            message.append("'");
        } else if (mapping instanceof ServerFileTypeMapping fileTypeMapping) {
            message.append("file type '");
            message.append(fileTypeMapping.getFileType());
            message.append("'");
        } else if (mapping instanceof ServerFileNamePatternMapping fileNamePatternMapping) {
            message.append("file name pattern '");
            message.append(String.join(",", fileNamePatternMapping.getFileNamePatterns()));
            message.append("'");
        }
        message.append(" not available");
        return message.toString();
    }

    /**
     * @param language the language
     * @param fileType the file type.
     * @param fileName the file name
     * @return the {@link LanguageServerDefinition}s <strong>directly</strong> associated to the given content-type.
     * This does <strong>not</strong> include the one that match transitively as per content-type hierarchy
     */
    List<LanguageServerFileAssociation> findLanguageServerDefinitionFor(final @Nullable Language language, @Nullable FileType fileType, @NotNull String fileName) {
        return fileAssociations.stream()
                .filter(mapping -> mapping.match(language, fileType, fileName))
                .collect(Collectors.toList());
    }

    public List<LanguageServerFileAssociation> findLanguageServerDefinitionFor(final @NotNull String serverId) {
        return fileAssociations.stream()
                .filter(mapping -> serverId.equals(mapping.getServerDefinition().getId()))
                .collect(Collectors.toList());
    }

    public void registerAssociation(@NotNull LanguageServerDefinition serverDefinition, @NotNull ServerMapping mapping) {
        if (mapping instanceof ServerLanguageMapping languageMapping) {
            @NotNull Language language = languageMapping.getLanguage();
            @Nullable String languageId = mapping.getLanguageId();
            if (!StringUtils.isEmpty(languageId)) {
                serverDefinition.registerAssociation(language, languageId);
            }
            fileAssociations.add(new LanguageServerFileAssociation(language, serverDefinition, mapping.getDocumentMatcher(), languageId));
        } else if (mapping instanceof ServerFileTypeMapping fileTypeMapping) {
            @NotNull FileType fileType = fileTypeMapping.getFileType();
            @Nullable String languageId = mapping.getLanguageId();
            if (!StringUtils.isEmpty(languageId)) {
                serverDefinition.registerAssociation(fileType, languageId);
            }
            fileAssociations.add(new LanguageServerFileAssociation(fileType, serverDefinition, mapping.getDocumentMatcher(), languageId));
        } else if (mapping instanceof ServerFileNamePatternMapping fileNamePatternMapping) {
            List<FileNameMatcher> matchers = fileNamePatternMapping.getFileNameMatchers();
            @Nullable String languageId = mapping.getLanguageId();
            if (!StringUtils.isEmpty(languageId)) {
                serverDefinition.registerAssociation(matchers, languageId);
                // Update the mapping languageId -> file extensions
                var fileExtensions = languageIdFileExtensionsCache.computeIfAbsent(languageId, k -> new ArrayList<>());
                fileExtensions.addAll(fileNamePatternMapping
                        .getFileNamePatterns()
                        .stream()
                        .map(fileExtension -> {
                            int index = fileExtension.indexOf('.');
                            return index != -1 ? fileExtension.substring(index + 1) : fileExtension;
                        })
                        .toList());

            }
            fileAssociations.add(new LanguageServerFileAssociation(matchers, serverDefinition, mapping.getDocumentMatcher(), languageId));
        }
    }

    /**
     * Returns the language server definition for the given language server id and null otherwise.
     *
     * @param languageServerId the language server id.
     * @return the language server definition for the given language server id and null otherwise.
     */
    public @Nullable LanguageServerDefinition getServerDefinition(@NotNull String languageServerId) {
        return serverDefinitions.get(languageServerId);
    }

    /**
     * Returns the registered server definitions.
     *
     * @return the registered server definitions.
     */
    public Collection<LanguageServerDefinition> getServerDefinitions() {
        return serverDefinitions.values();
    }

    /**
     * Returns the place of the first mapping of the given server definition among the mappings of all the server
     * definitions, in the order in which they were registered: the order of the extensions of the plugins, then of the
     * user-defined language servers. It orders the server definitions of a file in the same way from one start of the
     * IDE to the next, unlike the order in which their language servers start.
     *
     * @param serverDefinition the server definition.
     * @return the place of the first mapping of the given server definition, or {@link Integer#MAX_VALUE} when it has
     * none.
     */
    @ApiStatus.Internal
    public int getMappingOrder(@NotNull LanguageServerDefinition serverDefinition) {
        int order = 0;
        for (var association : fileAssociations) {
            if (association.getServerDefinition().equals(serverDefinition)) {
                return order;
            }
            order++;
        }
        return Integer.MAX_VALUE;
    }

    public void addServerDefinition(@NotNull Project project,
                                    @NotNull LanguageServerDefinition serverDefinition,
                                    @Nullable List<ServerMappingSettings> mappings) {
        String languageServerId = serverDefinition.getId();
        addServerDefinitionWithoutNotification(serverDefinition, toServerMappings(languageServerId, mappings), true);
        updateLanguages();
        LanguageServerDefinitionListener.LanguageServerAddedEvent event = new LanguageServerDefinitionListener.LanguageServerAddedEvent(project, Collections.singleton(serverDefinition));
        for (LanguageServerDefinitionListener listener : this.listeners) {
            try {
                listener.handleAdded(event);
            } catch (Exception e) {
                LOGGER.error("Error while server definition is added of the language server '{}'", languageServerId, e);
            }
        }
    }

    private void addServerDefinitionWithoutNotification(@NotNull LanguageServerDefinition serverDefinition,
                                                        @NotNull List<ServerMapping> mappings,
                                                        boolean updateSettings) {
        String languageServerId = serverDefinition.getId();
        serverDefinitions.put(languageServerId, serverDefinition);

        // Update associations
        updateAssociations(serverDefinition, mappings);

        if (updateSettings) {
            // 1. Update user defined language settings
            if (serverDefinition instanceof UserDefinedLanguageServerDefinition userDefinedServer) {
                UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings settings = new UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings();
                settings.setTemplateId(userDefinedServer.getTemplateId());
                settings.setTemplateBase(userDefinedServer.getTemplateBase());
                settings.setIgnoredTemplateVersion(userDefinedServer.getIgnoredTemplateVersion());
                settings.setServerId(languageServerId);
                settings.setServerName(userDefinedServer.getDisplayName());
                settings.setServerUrl(userDefinedServer.getUrl());
                settings.setCommandLine(userDefinedServer.getCommandLine());
                settings.setWorkingDir(userDefinedServer.getWorkingDir());
                settings.setTransport(userDefinedServer.getTransport());
                settings.setUserEnvironmentVariables(userDefinedServer.getUserEnvironmentVariables());
                settings.setIncludeSystemEnvironmentVariables(userDefinedServer.isIncludeSystemEnvironmentVariables());
                settings.setInputs(UserDefinedInputSettings.toInputSettings(userDefinedServer.getInputs()));
                settings.setInputValues(userDefinedServer.getInputValues());
                settings.setMappings(toServerMappingSettings(mappings));
                settings.setClientConfigurationContent(userDefinedServer.getClientConfigurationContent());
                settings.setWorkspaceFolderStrategyConfiguration(userDefinedServer.getWorkspaceFolderStrategyConfiguration());
                settings.setInstallerConfigurationContent(userDefinedServer.getInstallerConfigurationContent());
                UserDefinedLanguageServerSettings.getInstance().setUserDefinedLanguageServerSettings(languageServerId, settings);
            }
        }

        // 2. Update settings contributor
        var languageServerSettingsContributor = serverDefinition.getLanguageServerSettingsContributor();
        if (languageServerSettingsContributor != null) {

            var serverConfigurationContributor = languageServerSettingsContributor.getServerConfigurationContributor();
            var serverInitializationOptionsContributor = languageServerSettingsContributor.getServerInitializationOptionsContributor();
            var experimentalContributor = languageServerSettingsContributor.getServerExperimentalContributor();
            var globalSettings = GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(languageServerId);
            if (globalSettings == null) {
                globalSettings = new LanguageServerSettings.LanguageServerDefinitionSettings();
            }
            if (StringUtils.isBlank(globalSettings.getConfigurationContent())) {
                globalSettings.setConfigurationContent(serverConfigurationContributor != null ? serverConfigurationContributor.getDefaultConfigurationContent() : null);
            }
            if (globalSettings.isExpandConfiguration()) {
                globalSettings.setExpandConfiguration(serverConfigurationContributor == null || serverConfigurationContributor.isDefaultExpandConfiguration());
            }
            if (StringUtils.isBlank(globalSettings.getConfigurationSchemaContent())) {
                globalSettings.setConfigurationSchemaContent(serverConfigurationContributor != null ? serverConfigurationContributor.getDefaultConfigurationSchemaContent() : null);
            }
            if (StringUtils.isBlank(globalSettings.getInitializationOptionsContent())) {
                globalSettings.setInitializationOptionsContent(serverInitializationOptionsContributor != null ? serverInitializationOptionsContributor.getDefaultInitializationOptionsContent() : null);
            }
            if (StringUtils.isBlank(globalSettings.getExperimentalContent())) {
                globalSettings.setExperimentalContent(experimentalContributor != null ? experimentalContributor.getDefaultExperimentalContent() : null);
            }
            GlobalLanguageServerSettings.getInstance().updateSettings(languageServerId, globalSettings, false);

        }

    }

    private void updateAssociations(@NotNull LanguageServerDefinition definition,
                                    @NotNull List<ServerMapping> mappings) {
        for (ServerMapping mapping : mappings) {
            registerAssociation(definition, mapping);
        }
    }

    public void removeServerDefinition(@NotNull Project project, @NotNull LanguageServerDefinition serverDefinition) {
        String languageServerId = serverDefinition.getId();
        // remove server
        serverDefinitions.remove(languageServerId);
        // remove associations
        removeAssociationsFor(serverDefinition);

        updateLanguages();
        // Update settings
        UserDefinedLanguageServerSettings.getInstance().removeServerDefinition(languageServerId);
        // Notifications
        LanguageServerDefinitionListener.LanguageServerRemovedEvent event = new LanguageServerDefinitionListener.LanguageServerRemovedEvent(project, Collections.singleton(serverDefinition));
        for (LanguageServerDefinitionListener listener : this.listeners) {
            try {
                listener.handleRemoved(event);
            } catch (Exception e) {
                LOGGER.error("Error while server definition is removed of the language server '{}'", languageServerId, e);
            }
        }
        // Disposes the client features that gave its workspace folder strategy
        serverDefinition.resetWorkspaceFolderStrategy();
    }

    private void removeAssociationsFor(LanguageServerDefinition definition) {
        List<LanguageServerFileAssociation> mappingsToRemove = fileAssociations
                .stream()
                .filter(mapping -> definition.equals(mapping.getServerDefinition()))
                .toList();
        fileAssociations.removeAll(mappingsToRemove);
        definition.removeAssociations();
    }

    // ---------------------------------------------------------------------------------------
    // Dynamic extension point handlers.
    // Invoked by the platform when a plugin contributing one of the LSP extension points is
    // loaded or unloaded at runtime. They keep the registry in sync without an IDE restart.
    // ---------------------------------------------------------------------------------------

    private void handleServerExtensionAdded(@NotNull ServerExtensionPointBean ext) {
        String serverId = ext.id;
        if (serverId == null || serverId.isEmpty()) {
            return;
        }
        if (serverDefinitions.containsKey(serverId)) {
            return;
        }
        var serverDefinition = new ExtensionLanguageServerDefinition(ext);
        for (var stExt : SemanticTokensColorsProviderExtensionPointBean.EP_NAME.getExtensions()) {
            if (serverId.equals(stExt.serverId)) {
                try {
                    serverDefinition.setSemanticTokensColorsProvider(stExt.getSemanticTokensColorsProvider());
                } catch (Exception e) {
                    LOGGER.warn("Error while creating custom semanticTokensColorsProvider for server id='{}'.", serverId, e);
                }
                break;
            }
        }
        List<ServerMapping> mappings = collectMappingsFromExtensionPoints(serverId);
        addServerDefinitionWithoutNotification(serverDefinition, mappings, false);
        updateLanguages();
        notifyServerAdded(Collections.singleton(serverDefinition));
    }

    private void handleServerExtensionRemoved(@NotNull ServerExtensionPointBean ext) {
        String serverId = ext.id;
        if (serverId == null || serverId.isEmpty()) {
            return;
        }
        LanguageServerDefinition definition = serverDefinitions.remove(serverId);
        if (definition == null) {
            return;
        }
        removeAssociationsFor(definition);
        updateLanguages();
        notifyServerRemoved(Collections.singleton(definition));
        // Disposes the client features that gave its workspace folder strategy, which come from the plugin that goes
        definition.resetWorkspaceFolderStrategy();
    }

    private boolean hasLanguageAssociation(@NotNull LanguageServerDefinition definition, @NotNull Language language) {
        return fileAssociations.stream()
                .anyMatch(association -> definition.equals(association.getServerDefinition())
                        && language.equals(association.getLanguage()));
    }

    private boolean hasFileTypeAssociation(@NotNull LanguageServerDefinition definition, @NotNull FileType fileType) {
        return fileAssociations.stream()
                .anyMatch(association -> definition.equals(association.getServerDefinition())
                        && fileType.equals(association.getFileType()));
    }

    private boolean hasFileNamePatternAssociation(@NotNull LanguageServerDefinition definition, @NotNull List<String> patterns) {
        Set<String> targetPatternSet = Set.copyOf(patterns);
        return fileAssociations.stream()
                .anyMatch(association -> {
                    if (!definition.equals(association.getServerDefinition())) return false;
                    var matchers = association.getFileNameMatchers();
                    if (matchers == null) return false;
                    Set<String> associationPatterns = matchers.stream()
                            .map(FileNameMatcher::getPresentableString)
                            .collect(Collectors.toUnmodifiableSet());
                    return associationPatterns.equals(targetPatternSet);
                });
    }

    private void handleLanguageMappingAdded(@NotNull LanguageMappingExtensionPointBean ext) {
        Language language = Language.findLanguageByID(ext.language);
        if (language == null) {
            return;
        }
        LanguageServerDefinition definition = serverDefinitions.get(ext.serverId);
        if (definition == null) {
            // Mapping will be picked up later via collectMappingsFromExtensionPoints when the server arrives.
            return;
        }
        if (hasLanguageAssociation(definition, language)) {
            // Already registered by handleServerExtensionAdded via collectMappingsFromExtensionPoints.
            return;
        }
        var mapping = new ServerLanguageMapping(language, ext.serverId, ext.languageId, ext.getDocumentMatcher());
        registerAssociation(definition, mapping);
        updateLanguages();
        notifyMappingsChanged(definition);
    }

    private void handleLanguageMappingRemoved(@NotNull LanguageMappingExtensionPointBean ext) {
        Language language = Language.findLanguageByID(ext.language);
        if (language == null) {
            return;
        }
        LanguageServerDefinition definition = serverDefinitions.get(ext.serverId);
        if (definition == null) {
            return;
        }
        boolean removed = fileAssociations.removeIf(association ->
                definition.equals(association.getServerDefinition())
                        && language.equals(association.getLanguage()));
        if (removed) {
            // Drop the per-language ref inside the def too — otherwise it pins the plugin's Language.
            definition.unregisterAssociation(language);
            updateLanguages();
            notifyMappingsChanged(definition);
        }
    }

    private void handleFileTypeMappingAdded(@NotNull FileTypeMappingExtensionPointBean ext) {
        FileType fileType = FileTypeManager.getInstance().findFileTypeByName(ext.fileType);
        if (fileType == null) {
            return;
        }
        LanguageServerDefinition definition = serverDefinitions.get(ext.serverId);
        if (definition == null) {
            return;
        }
        if (hasFileTypeAssociation(definition, fileType)) {
            // Already registered by handleServerExtensionAdded via collectMappingsFromExtensionPoints.
            return;
        }
        var mapping = new ServerFileTypeMapping(fileType, ext.serverId, ext.languageId, ext.getDocumentMatcher());
        registerAssociation(definition, mapping);
        updateLanguages();
        notifyMappingsChanged(definition);
    }

    private void handleFileTypeMappingRemoved(@NotNull FileTypeMappingExtensionPointBean ext) {
        FileType fileType = FileTypeManager.getInstance().findFileTypeByName(ext.fileType);
        if (fileType == null) {
            return;
        }
        LanguageServerDefinition definition = serverDefinitions.get(ext.serverId);
        if (definition == null) {
            return;
        }
        boolean removed = fileAssociations.removeIf(association ->
                definition.equals(association.getServerDefinition())
                        && fileType.equals(association.getFileType()));
        if (removed) {
            definition.unregisterAssociation(fileType);
            updateLanguages();
            notifyMappingsChanged(definition);
        }
    }

    private void handleFileNamePatternMappingAdded(@NotNull FileNamePatternMappingExtensionPointBean ext) {
        LanguageServerDefinition definition = serverDefinitions.get(ext.serverId);
        if (definition == null) {
            return;
        }
        List<String> patterns = Arrays.asList(ext.patterns.split(";"));
        if (hasFileNamePatternAssociation(definition, patterns)) {
            // Already registered by handleServerExtensionAdded via collectMappingsFromExtensionPoints.
            return;
        }
        var mapping = new ServerFileNamePatternMapping(patterns, ext.serverId, ext.languageId, ext.getDocumentMatcher());
        registerAssociation(definition, mapping);
        updateLanguages();
        notifyMappingsChanged(definition);
    }

    private void handleFileNamePatternMappingRemoved(@NotNull FileNamePatternMappingExtensionPointBean ext) {
        LanguageServerDefinition definition = serverDefinitions.get(ext.serverId);
        if (definition == null) {
            return;
        }
        List<String> patterns = Arrays.asList(ext.patterns.split(";"));
        // Set equality (not anyMatch on individual patterns) so overlapping pattern sets don't co-remove.
        Set<String> targetPatternSet = Set.copyOf(patterns);
        boolean removed = fileAssociations.removeIf(association -> {
            if (!definition.equals(association.getServerDefinition())) return false;
            var matchers = association.getFileNameMatchers();
            if (matchers == null) return false;
            Set<String> associationPatterns = matchers.stream()
                    .map(FileNameMatcher::getPresentableString)
                    .collect(Collectors.toUnmodifiableSet());
            return associationPatterns.equals(targetPatternSet);
        });
        if (removed) {
            definition.unregisterFileNamePatternAssociation(targetPatternSet, ext.languageId);
            if (ext.languageId != null) {
                List<String> languageExtensions = languageIdFileExtensionsCache.get(ext.languageId);
                if (languageExtensions != null) {
                    List<String> extensions = patterns.stream()
                            .map(p -> {
                                int idx = p.indexOf('.');
                                return idx != -1 ? p.substring(idx + 1) : p;
                            })
                            .toList();
                    languageExtensions.removeAll(extensions);
                    if (languageExtensions.isEmpty()) {
                        languageIdFileExtensionsCache.remove(ext.languageId);
                    }
                }
            }
            updateLanguages();
            notifyMappingsChanged(definition);
        }
    }

    private void handleSemanticTokensColorsProviderAdded(@NotNull SemanticTokensColorsProviderExtensionPointBean ext) {
        LanguageServerDefinition definition = serverDefinitions.get(ext.serverId);
        if (definition == null) {
            return;
        }
        try {
            definition.setSemanticTokensColorsProvider(ext.getSemanticTokensColorsProvider());
        } catch (Exception e) {
            LOGGER.warn("Error while creating custom semanticTokensColorsProvider for server id='{}'.", ext.serverId, e);
        }
    }

    private void handleSemanticTokensColorsProviderRemoved(@NotNull SemanticTokensColorsProviderExtensionPointBean ext) {
        LanguageServerDefinition definition = serverDefinitions.get(ext.serverId);
        if (definition == null) {
            return;
        }
        // Prefer any surviving provider for this server before falling back to the default.
        for (var stExt : SemanticTokensColorsProviderExtensionPointBean.EP_NAME.getExtensions()) {
            if (stExt == ext) {
                continue;
            }
            if (ext.serverId.equals(stExt.serverId)) {
                try {
                    definition.setSemanticTokensColorsProvider(stExt.getSemanticTokensColorsProvider());
                    return;
                } catch (Exception e) {
                    LOGGER.warn("Error while creating custom semanticTokensColorsProvider for server id='{}'.", stExt.serverId, e);
                }
            }
        }
        definition.setSemanticTokensColorsProvider(LanguageServerDefinition.DEFAULT_SEMANTIC_TOKENS_COLORS_PROVIDER);
    }

    private @NotNull List<ServerMapping> collectMappingsFromExtensionPoints(@NotNull String serverId) {
        List<ServerMapping> result = new ArrayList<>();
        for (var ext : LanguageMappingExtensionPointBean.EP_NAME.getExtensions()) {
            if (!serverId.equals(ext.serverId)) continue;
            Language language = Language.findLanguageByID(ext.language);
            if (language != null) {
                result.add(new ServerLanguageMapping(language, serverId, ext.languageId, ext.getDocumentMatcher()));
            }
        }
        for (var ext : FileTypeMappingExtensionPointBean.EP_NAME.getExtensions()) {
            if (!serverId.equals(ext.serverId)) continue;
            FileType fileType = FileTypeManager.getInstance().findFileTypeByName(ext.fileType);
            if (fileType != null) {
                result.add(new ServerFileTypeMapping(fileType, serverId, ext.languageId, ext.getDocumentMatcher()));
            }
        }
        for (var ext : FileNamePatternMappingExtensionPointBean.EP_NAME.getExtensions()) {
            if (!serverId.equals(ext.serverId)) continue;
            List<String> patterns = Arrays.asList(ext.patterns.split(";"));
            result.add(new ServerFileNamePatternMapping(patterns, serverId, ext.languageId, ext.getDocumentMatcher()));
        }
        return result;
    }

    private void notifyServerAdded(@NotNull Collection<LanguageServerDefinition> definitions) {
        for (Project project : ProjectManager.getInstance().getOpenProjects()) {
            var event = new LanguageServerDefinitionListener.LanguageServerAddedEvent(project, definitions);
            for (LanguageServerDefinitionListener listener : this.listeners) {
                try {
                    listener.handleAdded(event);
                } catch (Exception e) {
                    LOGGER.error("Error while notifying server added", e);
                }
            }
        }
    }

    private void notifyServerRemoved(@NotNull Collection<LanguageServerDefinition> definitions) {
        for (Project project : ProjectManager.getInstance().getOpenProjects()) {
            var event = new LanguageServerDefinitionListener.LanguageServerRemovedEvent(project, definitions);
            for (LanguageServerDefinitionListener listener : this.listeners) {
                try {
                    listener.handleRemoved(event);
                } catch (Exception e) {
                    LOGGER.error("Error while notifying server removed", e);
                }
            }
        }
    }

    private void notifyMappingsChanged(@NotNull LanguageServerDefinition definition) {
        for (Project project : ProjectManager.getInstance().getOpenProjects()) {
            var event = new LanguageServerDefinitionListener.LanguageServerChangedEvent(
                    LanguageServerDefinitionListener.LanguageServerDefinitionEvent.UpdatedBy.USER,
                    project,
                    definition,
                    /* nameChanged */ false,
                    /* commandChanged */ false,
                    /* workingDirChanged */ false,
                    /* userEnvironmentVariablesChanged */ false,
                    /* includeSystemEnvironmentVariablesChanged */ false,
                    /* mappingsChanged */ true,
                    /* clientConfigurationContentChanged */ false,
                    /* installerConfigurationContentChanged */ false,
                    /* workspaceFolderStrategyConfigurationChanged*/ false);
            handleChangeEvent(event);
        }
    }

    public LanguageServerDefinitionListener.@Nullable LanguageServerChangedEvent updateServerDefinition(@NotNull UpdateServerDefinitionRequest request,
                                                                                                        boolean notify) {
        String languageServerId = request.serverDefinition().getId();
        var serverDefinition = request.serverDefinition();
        UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings settings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(languageServerId);
        // A request without the values of the inputs keeps them
        Map<String, String> inputValues = request.inputValues() != null ? request.inputValues() : settings.getInputValues();

        if (serverDefinition instanceof UserDefinedLanguageServerDefinition ls) {
            ls.setName(request.name());
            ls.setUrl(request.url());
            ls.setCommandLine(request.commandLine());
            ls.setWorkingDir(request.workingDir());
            ls.setTransport(request.transport());
            ls.setUserEnvironmentVariables(request.userEnvironmentVariables());
            ls.setIncludeSystemEnvironmentVariables(request.includeSystemEnvironmentVariables());
            ls.setInputValues(inputValues);
            ls.setClientConfigurationContent(request.clientConfigurationContent());
            ls.setInstallerConfigurationContent(request.installerConfigurationContent());
            ls.setWorkspaceFolderStrategyConfiguration(request.workspaceFolderStrategyConfiguration());

            // remove associations
            removeAssociationsFor(request.serverDefinition());
            // Update associations
            updateAssociations(request.serverDefinition(), toServerMappings(languageServerId, request.mappings()));

        }

        boolean nameChanged = !Objects.equals(settings.getServerName(), request.name());
        // A language server reached another way, or whose command takes other values for its inputs, is started
        // again, as one with another command is
        boolean commandChanged = !Objects.equals(settings.getCommandLine(), request.commandLine())
                || !settings.getTransport().equals(request.transport())
                || !settings.getInputValues().equals(inputValues);
        boolean workingDirChanged = !Objects.equals(settings.getWorkingDir(), request.workingDir());
        boolean userEnvironmentVariablesChanged = !Objects.equals(settings.getUserEnvironmentVariables(), request.userEnvironmentVariables());
        boolean includeSystemEnvironmentVariablesChanged = settings.isIncludeSystemEnvironmentVariables() != request.includeSystemEnvironmentVariables();
        boolean mappingsChanged = !Objects.deepEquals(settings.getMappings(), request.mappings());
        if (mappingsChanged) {
            updateLanguages();
        }

        boolean clientConfigurationContentChanged = !Objects.equals(settings.getClientConfigurationContent(), request.clientConfigurationContent());
        boolean installerConfigurationContentChanged = !Objects.equals(settings.getInstallerConfigurationContent(), request.installerConfigurationContent());
        boolean workspaceFolderStrategyConfigurationChanged = !Objects.equals(settings.getWorkspaceFolderStrategyConfiguration(), request.workspaceFolderStrategyConfiguration());

        settings.setServerName(request.name());
        settings.setServerUrl(request.url());
        settings.setCommandLine(request.commandLine());
        settings.setWorkingDir(request.workingDir());
        settings.setTransport(request.transport());
        settings.setUserEnvironmentVariables(request.userEnvironmentVariables());
        settings.setIncludeSystemEnvironmentVariables(request.includeSystemEnvironmentVariables());
        settings.setInputValues(inputValues);
        settings.setClientConfigurationContent(request.clientConfigurationContent());
        settings.setInstallerConfigurationContent(request.installerConfigurationContent());
        settings.setWorkspaceFolderStrategyConfiguration(request.workspaceFolderStrategyConfiguration());
        settings.setMappings(request.mappings());
        // The strategy reads its configuration from the settings
        serverDefinition.resetWorkspaceFolderStrategy();

        if (nameChanged || commandChanged || workingDirChanged || userEnvironmentVariablesChanged ||
                includeSystemEnvironmentVariablesChanged ||
                mappingsChanged || clientConfigurationContentChanged || installerConfigurationContentChanged ||
                workspaceFolderStrategyConfigurationChanged) {
            // Notifications
            LanguageServerDefinitionListener.LanguageServerChangedEvent event = new LanguageServerDefinitionListener.LanguageServerChangedEvent(
                    LanguageServerDefinitionListener.LanguageServerDefinitionEvent.UpdatedBy.USER,
                    request.project(),
                    request.serverDefinition(),
                    nameChanged,
                    commandChanged,
                    workingDirChanged,
                    userEnvironmentVariablesChanged,
                    includeSystemEnvironmentVariablesChanged,
                    mappingsChanged,
                    clientConfigurationContentChanged,
                    installerConfigurationContentChanged,
                    workspaceFolderStrategyConfigurationChanged);
            if (notify) {
                handleChangeEvent(event);
            }
            return event;
        }
        return null;
    }

    public void handleChangeEvent(@NotNull LanguageServerDefinitionListener.LanguageServerChangedEvent event) {
        for (LanguageServerDefinitionListener listener : this.listeners) {
            try {
                listener.handleChanged(event);
            } catch (Exception e) {
                LOGGER.error("Error while server definition has changed of the language server '{}'", event.serverDefinition.getId(), e);
            }
        }
    }

    public void addLanguageServerDefinitionListener(LanguageServerDefinitionListener listener) {
        this.listeners.add(listener);
    }

    public void removeLanguageServerDefinitionListener(LanguageServerDefinitionListener listener) {
        this.listeners.remove(listener);
    }

    /**
     * Returns true if the language of the file is supported by a language server and false otherwise.
     *
     * @param file the file.
     * @return true if the language of the file is supported by a language server and false otherwise.
     */
    public boolean isFileSupported(@Nullable PsiFile file) {
        if (file == null || file.getVirtualFile() == null) {
            return false;
        }
        Language language = LSPIJUtils.getFileLanguage(file);
        FileType fileType = file.getFileType();
        return isFileSupported(language, fileType, file.getName(), null, file, file.getProject());
    }

    /**
     * Returns true if the language of the file is supported by a language server and false otherwise.
     *
     * @param file    the file.
     * @param project the project.
     * @return true if the language of the file is supported by a language server and false otherwise.
     */
    public boolean isFileSupported(@Nullable VirtualFile file, @NotNull Project project) {
        if (file == null) {
            return false;
        }
        Language language = LSPIJUtils.getFileLanguage(file, project);
        FileType fileType = file.getFileType();
        return isFileSupported(language, fileType, file.getName(), file, null, project);
    }

    private boolean isFileSupported(@Nullable Language language,
                                    @Nullable FileType fileType,
                                    @NotNull String filename,
                                    @Nullable VirtualFile file,
                                    @Nullable PsiFile psiFile,
                                    @NotNull Project project) {
        if (fileAssociations
                .stream()
                .anyMatch(mapping -> mapping.match(language, fileType, filename))) {
            @Nullable VirtualFile f = file != null ? file : psiFile.getVirtualFile();
            if (f != null && !f.isInLocalFileSystem()) {
                if (f instanceof DocumentContentFile) {
                    // A document that a language server provides with workspace/textDocumentContent: it is open on
                    // that server under its own URI, so the features of the server work in it as in a file.
                    return true;
                }
                if (f instanceof LightVirtualFile) {
                    return false;
                }
                @Nullable PsiFile pf = psiFile != null ? psiFile : LSPIJUtils.getPsiFile(file, project);
                return pf == null || pf.isPhysical();
            }
            return true;
        }
        return false;
    }

    /**
     * Returns true if the virtual file and optional language are supported by a language server and false otherwise.
     * This signature should be used only when it is not yet possible yet to check the PSI file because it is in the
     * process of being created via a file view provider factory. If a PSI file is available, one of the other
     * signatures of {@link #isFileSupported} should be used instead.
     *
     * @param virtualFile the virtual file
     * @param language    the language
     * @return true if the virtual file is supported by a configured language server and false otherwise.
     */
    @ApiStatus.Internal
    public boolean isFileSupported(@Nullable VirtualFile virtualFile, @Nullable Language language) {
        if (virtualFile == null) {
            return false;
        }

        FileType fileType = virtualFile.getFileType();
        String fileName = virtualFile.getName();
        if (fileAssociations
                .stream()
                .anyMatch(mapping -> mapping.match(language, fileType, fileName))) {
            return virtualFile.isInLocalFileSystem() || !(virtualFile instanceof LightVirtualFile)
                    || virtualFile instanceof DocumentContentFile;
        }

        return false;
    }

    /**
     * @return the LSP codeLens / color inlay hint providers for all languages which are associated with a language server.
     */
    public List<ProviderInfo<?>> getInlayHintProviderInfos() {
        return inlayHintsProviders;
    }

    /**
     * @return the LSP inlayHint inlay hint providers for all languages which are associated with a language server.
     */
    public Map<String, List<InlayProviderInfo>> getDeclarativeInlayHintProviderInfos() {
        return declarativeInlayHintsProviders;
    }

    /**
     * The new settings of a language server.
     *
     * @param inputValues the values of the inputs of the command, by their id, or null to keep the values it has.
     */
    public record UpdateServerDefinitionRequest(@NotNull Project project,
                                                @NotNull LanguageServerDefinition serverDefinition,
                                                @Nullable String name,
                                                @Nullable String url,
                                                @Nullable String commandLine,
                                                @Nullable String workingDir,
                                                @Nullable Map<String, String> userEnvironmentVariables,
                                                boolean includeSystemEnvironmentVariables,
                                                @NotNull List<ServerMappingSettings> mappings,
                                                @Nullable String clientConfigurationContent,
                                                @Nullable String installerConfigurationContent,
                                                @Nullable String workspaceFolderStrategyConfiguration,
                                                @NotNull UserDefinedTransport transport,
                                                @Nullable Map<String, String> inputValues) {

        /**
         * The new settings of a language server, which keeps the values of the inputs of its command.
         */
        public UpdateServerDefinitionRequest(@NotNull Project project,
                                             @NotNull LanguageServerDefinition serverDefinition,
                                             @Nullable String name,
                                             @Nullable String url,
                                             @Nullable String commandLine,
                                             @Nullable String workingDir,
                                             @Nullable Map<String, String> userEnvironmentVariables,
                                             boolean includeSystemEnvironmentVariables,
                                             @NotNull List<ServerMappingSettings> mappings,
                                             @Nullable String clientConfigurationContent,
                                             @Nullable String installerConfigurationContent,
                                             @Nullable String workspaceFolderStrategyConfiguration,
                                             @NotNull UserDefinedTransport transport) {
            this(project, serverDefinition, name, url, commandLine, workingDir, userEnvironmentVariables,
                    includeSystemEnvironmentVariables, mappings, clientConfigurationContent,
                    installerConfigurationContent, workspaceFolderStrategyConfiguration, transport, null);
        }
    }

    /**
     * Returns the list of supported file extensions (ex: ts) for the given language Id (ex : typescript) and null otherwise.
     *
     * @param languageId the language Id (ex : typescript).
     * @return the list of supported file extensions (ex: ts) for the given language Id (ex : typescript) and null otherwise.
     */
    @Nullable
    public List<String> getFileExtensions(String languageId) {
        return languageIdFileExtensionsCache.get(languageId);
    }
}
