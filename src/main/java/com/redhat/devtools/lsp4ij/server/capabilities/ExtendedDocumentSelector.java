/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.server.capabilities;

import com.redhat.devtools.lsp4ij.features.files.PathPatternMatcher;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.DocumentFilter;
import org.eclipse.lsp4j.RelativePattern;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Extended documentSelector.
 */
public class ExtendedDocumentSelector {

    interface DocumentFilersProvider {
        List<ExtendedDocumentFilter> getFilters();
    }

    @NotNull
    private final List<ExtendedDocumentFilter> filters;

    public class ExtendedDocumentFilter extends DocumentFilter {

        private final @Nullable PathPatternMatcher patternMatcher;

        public ExtendedDocumentFilter(DocumentFilter filter) {
            super.setLanguage(filter.getLanguage());
            super.setScheme(filter.getScheme());
            super.setPattern(filter.getPattern());
            this.patternMatcher = createPathPattern(filter.getPattern());
        }

        /**
         * Returns the matcher of the pattern of the filter: a glob pattern matches the whole path of a file, and a
         * relative pattern (LSP 3.18) the path of a file under its base, relative to it.
         *
         * @return the matcher of the pattern of the filter, and null if it has no pattern, or one which matches nothing,
         * as a relative pattern whose base isn't the URI of a path.
         */
        @Nullable
        public PathPatternMatcher getPathPattern() {
            return patternMatcher;
        }

        /**
         * Returns true if the filter has a pattern, a glob pattern or a relative pattern, and false otherwise.
         *
         * @return true if the filter has a pattern and false otherwise.
         */
        public boolean hasPattern() {
            var pattern = super.getPattern();
            return pattern != null && (pattern.isLeft() ? !StringUtils.isEmpty(pattern.getLeft()) : pattern.getRight() != null);
        }

        /**
         * Returns true if the file of the given URI matches the pattern of the filter and false otherwise.
         *
         * @param fileUri the file URI.
         * @return true if the file of the given URI matches the pattern of the filter and false otherwise.
         */
        public boolean matchesPattern(@NotNull URI fileUri) {
            return patternMatcher != null && patternMatcher.matchesUnderBasePath(fileUri);
        }

        private static @Nullable PathPatternMatcher createPathPattern(@Nullable Either<String, RelativePattern> pattern) {
            if (pattern == null) {
                return null;
            }
            if (pattern.isRight()) {
                return pattern.getRight() != null ? PathPatternMatcher.fromRelativePattern(pattern.getRight()) : null;
            }
            return !StringUtils.isEmpty(pattern.getLeft()) ? new PathPatternMatcher(pattern.getLeft(), null) : null;
        }
    }

    public ExtendedDocumentSelector(List<DocumentFilter> documentSelector) {
        this.filters = documentSelector != null ?
                documentSelector
                        .stream()
                        .filter(Objects::nonNull)
                        .map(f -> new ExtendedDocumentFilter(f))
                        .filter(f -> !(StringUtils.isEmpty(f.getLanguage()) && !f.hasPattern() && StringUtils.isEmpty(f.getScheme())))
                        .toList() :
                Collections.emptyList();
    }

    public @NotNull List<ExtendedDocumentFilter> getFilters() {
        return filters;
    }
}
