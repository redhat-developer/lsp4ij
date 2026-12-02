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
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * A custom semantic token modifier, which a language server sends besides the standard ones of
 * {@link org.eclipse.lsp4j.SemanticTokenModifiers}. A token with a custom modifier which has a super modifier, a
 * standard modifier or another custom one, is colored as if it had that super modifier too, and is a declaration when
 * its super modifier is {@code declaration} or {@code definition}: a variable with a custom modifier {@code constant}
 * whose super modifier is {@code readonly} is colored as a readonly variable, and one whose super modifier is
 * {@code deprecated} is struck through.
 *
 * @param name          the name of the modifier, as the language server sends it.
 * @param superModifier the super modifier, or null for none.
 * @see com.redhat.devtools.lsp4ij.client.features.LSPSemanticTokensFeature#getCustomSemanticTokenModifiers()
 */
public record LSPSemanticTokenModifier(@NotNull String name, @Nullable String superModifier) {
}
