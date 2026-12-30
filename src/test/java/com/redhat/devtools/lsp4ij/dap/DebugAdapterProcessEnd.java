/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at https://www.eclipse.org/legal/epl-v20.html
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.process.ProcessHandler;
import org.jetbrains.annotations.NotNull;

/**
 * Says when a test may dispose the project of a debug session whose debug adapter's process has ended.
 */
public final class DebugAdapterProcessEnd {

    private DebugAdapterProcessEnd() {
    }

    /**
     * Returns true once the process of the given handler has ended and the handler has told all the listeners of its
     * end, on the thread which waited for the process. {@link ProcessHandler#isProcessTerminated()} is true before
     * then: among those listeners is the debug session, which stops and publishes its stop on the message bus of its
     * project. A project which a test disposes meanwhile disposes that bus under the publication, and the test logger
     * throws the error which says so in the middle of it: the message is left as the one that the pooled thread
     * delivers, so that the next process whose end that thread waits for never ends, nor does its debug session.
     *
     * @param handler the process handler of a debug adapter.
     * @return true once the end of the process has been told to all its listeners, and false otherwise.
     */
    public static boolean isNotified(@NotNull ProcessHandler handler) {
        // Without waiting: true once the handler has notified the end and the thread which waited for it is done
        return handler.waitFor(0);
    }
}
