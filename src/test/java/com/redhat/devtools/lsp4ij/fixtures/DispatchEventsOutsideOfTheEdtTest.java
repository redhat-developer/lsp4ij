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
package com.redhat.devtools.lsp4ij.fixtures;

import com.intellij.openapi.application.ApplicationManager;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A test whose set up and steps run outside the EDT can wait for an event of the EDT, also when the event is still to
 * come as the wait starts.
 */
public class DispatchEventsOutsideOfTheEdtTest extends LSPCodeInsightFixtureTestCase {

    public DispatchEventsOutsideOfTheEdtTest() {
        super("*.txt");
    }

    @Override
    protected boolean runInDispatchThread() {
        return false;
    }

    public void testAWaitOutsideOfTheEdtGetsAnEventWhichComesAfterItsFirstCheck() {
        var application = ApplicationManager.getApplication();
        assertFalse(application.isDispatchThread());
        var posted = new AtomicBoolean();
        var arrived = new AtomicBoolean();

        dispatchEventsUntil("the event must arrive", () -> {
            // Posted by the first check, so that the wait always has to dispatch it
            if (posted.compareAndSet(false, true)) {
                application.invokeLater(() -> arrived.set(true));
            }
            return arrived.get();
        }, IN_MEMORY_TIMEOUT_SECONDS);

        assertTrue(arrived.get());
    }
}
