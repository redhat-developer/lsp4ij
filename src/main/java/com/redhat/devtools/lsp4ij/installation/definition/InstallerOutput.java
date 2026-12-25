/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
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
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition;

import com.intellij.execution.ui.ConsoleViewContentType;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayDeque;
import java.util.List;

/**
 * What an installation printed, as its consoles show it, whatever consoles are registered, as when none is: the LSP
 * Consoles get the output of an installation only once they show its language server (#2772). Show Installer Output
 * of the notification which says how the installation ended keeps this, rather than the {@link InstallerContext},
 * which holds what the installation was started from, as the Settings page, which a notification that IntelliJ keeps
 * in its history would otherwise keep once it is closed (#2657). The tasks print from the threads of the installation
 * and of its processes, so it is thread safe.
 */
@ApiStatus.Internal
public final class InstallerOutput {

    /**
     * The most that it keeps of what an installation printed, in characters, as a console keeps a megabyte: the oldest
     * texts go first, and of one text longer than that, as the whole output of a command which an ExecTask prints when
     * it doesn't match, only its end stays.
     */
    static final int MAX_LENGTH = 1024 * 1024;

    /**
     * A text which the installation printed, with its line separator, and its content type.
     *
     * @param text        the text.
     * @param contentType its content type, as {@link ConsoleViewContentType#ERROR_OUTPUT} for an error.
     */
    public record PrintedText(@NotNull String text, @NotNull ConsoleViewContentType contentType) {
    }

    private final @NotNull ArrayDeque<PrintedText> printed = new ArrayDeque<>();
    private int length;

    InstallerOutput() {
    }

    /**
     * Returns what the installation printed. The progress of a task, which a console shows in its last line, isn't
     * kept, and {@link InstallerContext#clear()} clears it, as it clears the consoles.
     *
     * @return the texts, in the order the installation printed them.
     */
    public synchronized @NotNull List<PrintedText> getPrinted() {
        return List.copyOf(printed);
    }

    synchronized void keep(@NotNull String text, @NotNull ConsoleViewContentType contentType) {
        String kept = text.length() > MAX_LENGTH ? text.substring(text.length() - MAX_LENGTH) : text;
        printed.addLast(new PrintedText(kept, contentType));
        length += kept.length();
        while (length > MAX_LENGTH && printed.size() > 1) {
            length -= printed.removeFirst().text().length();
        }
    }

    synchronized void clear() {
        printed.clear();
        length = 0;
    }
}
