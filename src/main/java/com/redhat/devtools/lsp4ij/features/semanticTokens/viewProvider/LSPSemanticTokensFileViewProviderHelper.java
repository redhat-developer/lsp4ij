/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/

package com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.util.ThreeState;
import com.intellij.util.containers.ContainerUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.client.features.EditorBehaviorFeature;
import com.redhat.devtools.lsp4ij.features.semanticTokens.SemanticTokenTypeResolver;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Helper class for {@link LSPSemanticTokensFileViewProvider} implementations to help fulfill its interface.
 */
public class LSPSemanticTokensFileViewProviderHelper implements LSPSemanticTokensContainer {

    private final LSPSemanticTokensFileViewProvider fileViewProvider;
    private final ThreadLocal<Integer> effectiveOffsetPtr = new InheritableThreadLocal<>();
    // The types and modifiers of the language server whose token a file view provider which overrides
    // addSemanticToken is given, while it is given it (#2446)
    private final ThreadLocal<SemanticTokenTypeResolver> addedTokenTypes = new ThreadLocal<>();

    /**
     * Creates a helper for the provided semantic tokens file view provider.
     *
     * @param fileViewProvider the semantic tokens file view provider
     */
    public LSPSemanticTokensFileViewProviderHelper(@NotNull LSPSemanticTokensFileViewProvider fileViewProvider) {
        this.fileViewProvider = fileViewProvider;
    }

    @Nullable
    private PsiFile getFile() {
        // There should only be one PSI file
        List<PsiFile> allFiles = fileViewProvider.getAllFiles();
        PsiFile file = allFiles.size() == 1 ? ContainerUtil.getFirstItem(allFiles) : null;
        return (file != null) && file.isValid() && EditorBehaviorFeature.enableSemanticTokensFileViewProvider(file) ? file : null;
    }

    @Override
    public boolean isEnabled() {
        return getFile() != null;
    }

    @Override
    public boolean isKeyword(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return (semanticToken != null) && (semanticToken.getElementType() == LSPSemanticTokenElementType.KEYWORD);
    }

    @Override
    public boolean isOperator(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return (semanticToken != null) && (semanticToken.getElementType() == LSPSemanticTokenElementType.OPERATOR);
    }

    @Override
    public boolean isStringLiteral(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return (semanticToken != null) && (semanticToken.getElementType() == LSPSemanticTokenElementType.STRING);
    }

    @Override
    public boolean isNumericLiteral(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return (semanticToken != null) && (semanticToken.getElementType() == LSPSemanticTokenElementType.NUMBER);
    }

    @Override
    public boolean isRegularExpression(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return (semanticToken != null) && (semanticToken.getElementType() == LSPSemanticTokenElementType.REGEXP);
    }

    @Override
    public boolean isComment(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return (semanticToken != null) && (semanticToken.getElementType() == LSPSemanticTokenElementType.COMMENT);
    }

    @Override
    public boolean isDeclaration(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return (semanticToken != null) && (semanticToken.getElementType() == LSPSemanticTokenElementType.DECLARATION);
    }

    @Override
    public boolean isReference(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return (semanticToken != null) && (semanticToken.getElementType() == LSPSemanticTokenElementType.REFERENCE);
    }

    @Override
    public boolean isUnknown(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return (semanticToken != null) && (semanticToken.getElementType() == LSPSemanticTokenElementType.UNKNOWN);
    }

    @NotNull
    public ThreeState isIdentifier(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return (semanticToken != null) ? semanticToken.isIdentifier() :
                isWhitespace(offset) ? ThreeState.NO :
                        ThreeState.UNSURE;
    }

    @Override
    @NotNull
    public ThreeState isType(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return (semanticToken != null) ? semanticToken.isType() : ThreeState.UNSURE;
    }

    @Override
    public boolean isWhitespace(int offset) {
        PsiFile file = getFile();
        Document document = (file != null) && (offset >= 0) && (offset < file.getTextLength()) ? LSPIJUtils.getDocument(file) : null;
        return (document != null) && Character.isWhitespace(document.getCharsSequence().charAt(offset));
    }

    @Nullable
    @Override
    public TextRange getSemanticTokenTextRange(int offset) {
        LSPSemanticToken semanticToken = getSemanticToken(offset);
        return semanticToken != null ? semanticToken.getTextRange() : null;
    }

    /**
     * The semantic tokens of the file, one entry per token by its start offset (#2347): a token is found for an offset
     * by the greatest start at or before it. A token added at the start of another one takes the offsets it covers, and
     * a longer earlier one keeps the rest, as when each offset had its token.
     *
     * @param byStart   the tokens by their start offsets.
     * @param longer    the longer tokens that a later token at their start replaced, by start, in the order they were
     *                  added, which only overlapping tokens have: a token of the same range replaces the one added
     *                  before, so that adding the tokens again, as a highlighting pass does for a file view provider
     *                  which overrides {@link #addSemanticToken} (#2446), doesn't make the list grow.
     * @param maxLength the length of the longest token: an earlier token can cover the offset only if it starts less
     *                  than that before it, when tokens overlap.
     * @param answer    the answer whose semantic tokens were added last.
     */
    record SemanticTokens(@NotNull ConcurrentNavigableMap<Integer, LSPSemanticToken> byStart,
                          @NotNull ConcurrentMap<Integer, List<LSPSemanticToken>> longer,
                          @NotNull AtomicInteger maxLength,
                          @NotNull AtomicReference<Object> answer) {

        void add(@NotNull LSPSemanticToken semanticToken) {
            var textRange = semanticToken.getTextRange();
            maxLength.accumulateAndGet(textRange.getLength(), Math::max);
            var replaced = byStart.put(textRange.getStartOffset(), semanticToken);
            if (replaced != null && replaced.getTextRange().getEndOffset() > textRange.getEndOffset()) {
                var replacedRange = replaced.getTextRange();
                longer.merge(textRange.getStartOffset(), List.of(replaced),
                        (earlier, added) -> Stream.concat(
                                earlier.stream().filter(token -> !token.getTextRange().equals(replacedRange)),
                                added.stream()).toList());
            }
        }

        @Nullable LSPSemanticToken at(int offset) {
            for (var entry = byStart.floorEntry(offset);
                 entry != null && entry.getKey() > offset - maxLength.get();
                 entry = byStart.lowerEntry(entry.getKey())) {
                if (offset < entry.getValue().getTextRange().getEndOffset()) {
                    // The token that starts last at or before the offset and covers it
                    return entry.getValue();
                }
                var replaced = longer.isEmpty() ? null : longer.get(entry.getKey());
                if (replaced != null) {
                    // A longer token at that start which was added before it, the last one first
                    for (int i = replaced.size() - 1; i >= 0; i--) {
                        if (offset < replaced.get(i).getTextRange().getEndOffset()) {
                            return replaced.get(i);
                        }
                    }
                }
            }
            return null;
        }
    }

    // Store the file's semantic tokens so that we have logarithmic-time lookup of an element for a given offset
    @Nullable
    private SemanticTokens getSemanticTokens() {
        PsiFile file = getFile();
        return file != null ? getSemanticTokens(file) : null;
    }

    @NotNull
    private static SemanticTokens getSemanticTokens(@NotNull PsiFile file) {
        // By caching the storage on the file this way, it's automatically evicted when the file changes
        return CachedValuesManager.getCachedValue(file, new CachedValueProvider<>() {
            @Override
            @NotNull
            public Result<SemanticTokens> compute() {
                var semanticTokens = new SemanticTokens(new ConcurrentSkipListMap<>(), new ConcurrentHashMap<>(),
                        new AtomicInteger(), new AtomicReference<>());
                return Result.create(semanticTokens, file);
            }
        });
    }

    @Override
    public void addSemanticToken(@NotNull TextRange textRange,
                                 @Nullable String tokenType,
                                 @Nullable List<String> tokenModifiers) {
        PsiFile file = getFile();
        if (file == null) return;

        if (!textRange.isEmpty()) {
            SemanticTokenTypeResolver tokenTypes = addedTokenTypes.get();
            getSemanticTokens(file).add(tokenTypes != null
                    ? new LSPSemanticToken(file, textRange, tokenType, tokenModifiers, tokenTypes)
                    : new LSPSemanticToken(file, textRange, tokenType, tokenModifiers));
        }
    }

    /**
     * Runs the given adding of a semantic token of a language server, with the given types and modifiers of the
     * language server: a token that it adds with {@link #addSemanticToken} has them, as those of
     * {@link #semanticTokenAdder} have.
     *
     * @param tokenTypes the types and modifiers of the language server.
     * @param add        the adding of the token.
     */
    void addSemanticToken(@NotNull SemanticTokenTypeResolver tokenTypes, @NotNull Runnable add) {
        addedTokenTypes.set(tokenTypes);
        try {
            add.run();
        } finally {
            addedTokenTypes.remove();
        }
    }

    @Override
    public @Nullable SemanticTokenAdder semanticTokenAdder(@NotNull Object answer,
                                                           @NotNull SemanticTokenTypeResolver tokenTypes) {
        PsiFile file = getFile();
        if (file == null) return null;

        SemanticTokens semanticTokens = getSemanticTokens(file);
        if (semanticTokens.answer().get() == answer) {
            // The tokens of the answer were added since the file last changed
            return null;
        }
        return new SemanticTokenAdder() {
            @Override
            public void add(@NotNull TextRange textRange, @Nullable String tokenType, @Nullable List<String> tokenModifiers) {
                if (!textRange.isEmpty()) {
                    semanticTokens.add(new LSPSemanticToken(file, textRange, tokenType, tokenModifiers, tokenTypes));
                }
            }

            @Override
            public void addedAll() {
                semanticTokens.answer().set(answer);
            }
        };
    }

    /**
     * Returns the semantic token for the offset.
     *
     * @param offset the offset
     * @return the semantic token or null if no semantic token exists at the offset
     */
    @Nullable
    LSPSemanticToken getSemanticToken(int offset) {
        PsiFile file = getFile();
        if (file == null) return null;

        // If this file has semantic tokens, use them
        SemanticTokens semanticTokens = getSemanticTokens();
        if (semanticTokens != null && !semanticTokens.byStart().isEmpty()) {
            LSPSemanticToken semanticToken = semanticTokens.at(offset);
            // Update the view provider's effective offset as appropriate
            setEffectiveOffset(semanticToken == null ? offset : -1);
            return semanticToken;
        }
        // Otherwise stub a semantic token for the entire file so that it won't highlight as a link on mouse hover
        else {
            // By caching the stub on the file this way, it's automatically evicted when the file changes
            LSPSemanticToken fileLevelSemanticToken = CachedValuesManager.getCachedValue(file, new CachedValueProvider<>() {
                @Override
                @NotNull
                public Result<LSPSemanticToken> compute() {
                    LSPSemanticToken stubSemanticToken = new LSPSemanticToken(file, file.getTextRange(), null, null);
                    return Result.create(stubSemanticToken, file);
                }
            });
            // Update the file-level token's requested offset
            fileLevelSemanticToken.setLastRequestedOffset(offset);
            return fileLevelSemanticToken;
        }
    }

    /**
     * Stores the effective offset as a thread local.
     *
     * @param offset the effective offset
     */
    private void setEffectiveOffset(int offset) {
        effectiveOffsetPtr.set(offset);
    }

    @Override
    public int getEffectiveOffset(@NotNull PsiElement element) {
        PsiFile file = getFile();
        if (file != null) {
            int effectiveOffset = -1;

            // First try to get it from the element; this will generally be for a file with no semantic tokens
            if ((element instanceof LSPSemanticTokenPsiElement semanticTokenElement) &&
                    (element.getContainingFile().getViewProvider() == fileViewProvider)) {
                effectiveOffset = semanticTokenElement.getEffectiveOffset();
            }

            // Failing that, try to get it from the view provider; this will generally for a file with semantic tokens
            // but the provided element doesn't correspond to one
            Integer viewProviderEffectiveOffset = effectiveOffsetPtr.get();
            if (viewProviderEffectiveOffset != null) {
                effectiveOffset = viewProviderEffectiveOffset;
            }

            // If we have a valid offset for the file, return it
            if ((effectiveOffset > -1) && file.getTextRange().contains(effectiveOffset)) {
                return effectiveOffset;
            }
        }

        return -1;
    }
}
