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
package com.redhat.devtools.lsp4ij.features.codeAction;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.util.Key;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * A time that the user asks for the code actions at the caret of an editor, with Show Context Actions (Alt+Enter). It
 * lasts while the action runs, in which IntelliJ checks the intentions and the quick fixes at the caret: those checks
 * ask the language servers with the trigger kind {@code Invoked}, also when they have the answer to an automatic
 * request, once for each time the user asks. The checks made as the caret moves, as the highlighting restarts, or for
 * the tooltip of a diagnostic, ask with {@code Automatic} (#2824). Its identity is the time the user asks: each one is a
 * new invocation. A click on the light bulb shows the code actions that the checks made as the caret moved found, and
 * asks for none.
 */
@ApiStatus.Internal
public final class CodeActionInvocation {

    private static final Key<CodeActionInvocation> INVOCATION = Key.create("lsp4ij.codeAction.invocation");

    private CodeActionInvocation() {
    }

    /**
     * Notes that the user asks for the code actions at the caret of the given editor, as Show Context Actions starts.
     *
     * @param editor the editor.
     */
    public static void begin(@NotNull Editor editor) {
        editor.putUserData(INVOCATION, new CodeActionInvocation());
    }

    /**
     * Notes that Show Context Actions has ended in the given editor.
     *
     * @param editor the editor.
     */
    public static void end(@NotNull Editor editor) {
        editor.putUserData(INVOCATION, null);
    }

    /**
     * Returns the time that the user asks for the code actions at the caret of the given editor, while Show Context
     * Actions runs there, and null otherwise.
     *
     * @param editor the editor, or null.
     * @return the invocation that runs in the editor, or null.
     */
    public static @Nullable CodeActionInvocation of(@Nullable Editor editor) {
        return editor != null ? editor.getUserData(INVOCATION) : null;
    }
}
