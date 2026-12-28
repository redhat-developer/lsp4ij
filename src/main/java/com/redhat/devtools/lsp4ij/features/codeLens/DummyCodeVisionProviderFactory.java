/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeLens;

import com.intellij.codeInsight.codeVision.CodeVisionAnchorKind;
import com.intellij.codeInsight.codeVision.CodeVisionProvider;
import com.intellij.codeInsight.codeVision.CodeVisionProviderFactory;
import com.intellij.openapi.project.Project;
import kotlin.sequences.Sequence;
import kotlin.sequences.SequencesKt;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Factory to create the dummy code vision providers of the code lenses of a line after the first, with the ids
 * 'LSPCodeLensProvider0', 'LSPCodeLensProvider1', etc., and those of the code lenses which show at the end of their line,
 * with the ids 'LSPCodeLensProviderRight', 'LSPCodeLensProviderRight0', etc.
 */
public class DummyCodeVisionProviderFactory implements CodeVisionProviderFactory {

    private static final int NB_PROVIDERS  = 10;

    /**
     * The id of the provider of the first code lens of a line which shows at the end of the line (#781), whose code
     * lenses after the first have the providers of this id followed by an index, as those of
     * {@link LSPCodeLensProvider#LSP_CODE_LENS_PROVIDER_ID}, which show above the line, do.
     */
    public static final String LSP_CODE_LENS_RIGHT_PROVIDER_ID = LSPCodeLensProvider.LSP_CODE_LENS_PROVIDER_ID + "Right";

    public static final Collection<String> LSP_CODE_VISION_PROVIDER_IDS;

    static {
        LSP_CODE_VISION_PROVIDER_IDS =new ArrayList<>();
        for (String baseId : List.of(LSPCodeLensProvider.LSP_CODE_LENS_PROVIDER_ID, LSP_CODE_LENS_RIGHT_PROVIDER_ID)) {
            LSP_CODE_VISION_PROVIDER_IDS.add(baseId);
            for (int i = 0; i < NB_PROVIDERS; i++) {
                LSP_CODE_VISION_PROVIDER_IDS.add(generateProviderId(baseId, i));
            }
        }
    }
    @NotNull
    @Override
    public Sequence<CodeVisionProvider<?>> createProviders(@NotNull Project project) {
        CodeVisionProvider<?>[] s = createDummyProviders(NB_PROVIDERS);
        return SequencesKt.sequenceOf(s);
    }

    private CodeVisionProvider<?>[] createDummyProviders(int size) {
        List<CodeVisionProvider<?>> list = new ArrayList<>(size);
        for (int i = 0; i <=size; i++) {
            list.add(new DummyCodeVisionProvider(i));
        }
        // The providers of the code lenses which show at the end of their line, the first one of a line included
        for (int i = -1; i <= size; i++) {
            list.add(new DummyCodeVisionProvider(LSP_CODE_LENS_RIGHT_PROVIDER_ID, i, CodeVisionAnchorKind.Right));
        }
        return list.toArray(new CodeVisionProvider<?>[0]);
    }

    static String generateProviderId(int index) {
        return generateProviderId(LSPCodeLensProvider.LSP_CODE_LENS_PROVIDER_ID, index);
    }

    static String generateProviderId(@NotNull String baseId, int index) {
        return baseId + index;
    }
}
