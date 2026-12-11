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
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.xdebugger.XDebugSession;
import org.jetbrains.annotations.NotNull;

/**
 * What the console of a debug session printed, also once IntelliJ disposed the console, for the tests which read the
 * console of a session that stops or ends (#2543).
 * <p>
 * IntelliJ 2026.3 disposes the console of a session which stops before its tab has a client, as the session of a test
 * which stops as soon as it starts may: on the EDT, once the session has stopped, which can be after the stop printed
 * its last line. The console then loses what it showed, that line included, and shows only what is printed afterwards,
 * in an editor that its component gets anew. A session without its tab loses its console as it stops too.
 */
public final class DebugSessionConsoleText {

    private final @NotNull ConsoleViewImpl console;
    // What the console showed when IntelliJ disposed it, empty until then
    private volatile @NotNull String disposedText = "";
    // Whether that text is kept: not once the test tears down, as the closing project disposes the console, whose text
    // can't be highlighted anymore then
    private volatile boolean keeping = true;

    private DebugSessionConsoleText(@NotNull ConsoleViewImpl console) {
        this.console = console;
    }

    /**
     * Keeps what the console of the given session prints, also once IntelliJ disposes the console. It must be called
     * before the session can stop: as soon as the test has the session, before it dispatches the events of the EDT, as
     * IntelliJ stops a session, and disposes its console, only in those events.
     *
     * @param session        the debug session, whose console is a {@link ConsoleViewImpl}.
     * @param testDisposable the root disposable of the test, which the test disposes before it closes its project.
     * @return what the console of the session prints.
     */
    public static @NotNull DebugSessionConsoleText keep(@NotNull XDebugSession session,
                                                        @NotNull Disposable testDisposable) {
        var console = (ConsoleViewImpl) session.getConsoleView();
        var text = new DebugSessionConsoleText(console);
        // With its editor, which exists once its component does, what the console printed is flushed into it as the
        // console is disposed: without one, it stays in a buffer which the disposal empties
        console.getComponent();
        // The children of the console are disposed before it, while its editor still shows its text
        Disposer.register(console, () -> {
            if (text.keeping) {
                text.disposedText = read(console);
            }
        });
        Disposer.register(testDisposable, () -> text.keeping = false);
        return text;
    }

    /**
     * Returns what the console printed: what it showed when IntelliJ disposed it, if it did, and then what it shows.
     *
     * @return what the console printed.
     */
    public @NotNull String get() {
        return disposedText + read(console);
    }

    private static @NotNull String read(@NotNull ConsoleViewImpl console) {
        // The console's editor exists once its component does. Once IntelliJ disposed the console, its component gets
        // a new editor, which shows what was printed since
        console.getComponent();
        console.flushDeferredText();
        var editor = console.getEditor();
        return editor != null ? editor.getDocument().getText() : "";
    }
}
