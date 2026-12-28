/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.inlayhint;

import com.intellij.lang.Language;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.SimpleLanguageUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;

/**
 * The descriptions of the entries which LSP4IJ has for each language in <em>Settings | Editor | Inlay Hints</em>.
 * <p>
 * The entry of plain text is also for files whose type has no language of its own, and the one of TextMate is for the
 * files of all TextMate bundles, so their descriptions say so.
 *
 * @see <a href="https://github.com/redhat-developer/lsp4ij/issues/1132">Issue #1132</a>
 */
@ApiStatus.Internal
public final class InlayHintsSettingsDescriptions {

    private InlayHintsSettingsDescriptions() {
    }

    /**
     * Returns the description of the inlay hints of the given language.
     */
    public static @Nls @NotNull String getHintsDescription(@NotNull Language language) {
        if (language == PlainTextLanguage.INSTANCE) {
            return LanguageServerBundle.message("lsp.hints.declarative.provider.description.text");
        }
        // The simple languages are plain text, handled above, and TextMate
        return SimpleLanguageUtils.isSupported(language) ?
                LanguageServerBundle.message("lsp.hints.declarative.provider.description.textmate") :
                LanguageServerBundle.message("lsp.hints.declarative.provider.description");
    }

    /**
     * Returns the description of the colors of the given language.
     */
    public static @Nls @NotNull String getColorsDescription(@NotNull Language language) {
        if (language == PlainTextLanguage.INSTANCE) {
            return LanguageServerBundle.message("lsp.color.provider.description.text");
        }
        // The simple languages are plain text, handled above, and TextMate
        return SimpleLanguageUtils.isSupported(language) ?
                LanguageServerBundle.message("lsp.color.provider.description.textmate") :
                LanguageServerBundle.message("lsp.color.provider.description");
    }
}
