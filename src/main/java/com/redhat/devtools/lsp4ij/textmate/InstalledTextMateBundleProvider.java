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
package com.redhat.devtools.lsp4ij.textmate;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.textmate.TextMateService;
import org.jetbrains.plugins.textmate.api.TextMateBundleProvider;
import org.jetbrains.plugins.textmate.bundles.TextMateFileNameMatcher;
import org.jetbrains.plugins.textmate.configuration.TextMateUserBundlesSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Gives the IDE the TextMate bundles which the installers of the servers installed (#3045), without those for files
 * which a bundle of the user has: the IDE registers both at once, so that either could win.
 */
@ApiStatus.Internal
public final class InstalledTextMateBundleProvider implements TextMateBundleProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(InstalledTextMateBundleProvider.class);

    @Override
    public @NotNull List<PluginBundle> getBundles() {
        var installed = InstalledTextMateBundles.getInstance().load();
        if (installed.isEmpty()) {
            return List.of();
        }
        var ofUser = getFilesOfUser();
        return installed.stream()
                .filter(bundle -> Collections.disjoint(readFiles(bundle.directory()), ofUser))
                .map(bundle -> new PluginBundle("lsp4ij-" + bundle.name(), bundle.directory()))
                .toList();
    }

    private static @NotNull Set<TextMateFileNameMatcher> getFilesOfUser() {
        var settings = TextMateUserBundlesSettings.getInstance();
        Set<TextMateFileNameMatcher> files = new HashSet<>();
        if (settings != null) {
            settings.getBundles().forEach((path, bundle) -> {
                if (bundle.getEnabled()) {
                    files.addAll(readFiles(Path.of(path)));
                }
            });
        }
        return files;
    }

    private static @NotNull Set<TextMateFileNameMatcher> readFiles(@NotNull Path directory) {
        Set<TextMateFileNameMatcher> files = new HashSet<>();
        try {
            var reader = TextMateService.getInstance().readBundle(directory);
            if (reader != null) {
                for (var grammars = reader.readGrammars().iterator(); grammars.hasNext(); ) {
                    files.addAll(grammars.next().getFileNameMatchers());
                }
            }
        } catch (RuntimeException e) {
            // The IDE tells the user about a bundle which it can't read
            LOGGER.debug("Cannot read the TextMate bundle {}", directory, e);
        }
        return files;
    }
}
