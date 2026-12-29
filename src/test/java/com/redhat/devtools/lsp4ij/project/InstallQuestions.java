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
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.project;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.installation.InstallQuestion;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The questions whether to install a server outside LSP4IJ, which wait for their answers without UI, and an installer
 * which asks them, whose check a test holds and whose run installs nothing.
 */
final class InstallQuestions {

    private static final String TASK = "projectInstallQuestionTask";
    static final String INSTALLER = """
            {
              "name": "Test server",
              "scope": "global",
              "check": {"%s": {"name": "check"}},
              "run": {"%s": {"name": "run"}}
            }""".formatted(TASK, TASK);
    private static final int TIMEOUT = 30;

    final List<CompletableFuture<Boolean>> answers = new CopyOnWriteArrayList<>();
    volatile boolean installed;
    // Each check waits for it, after it read the settings
    volatile CompletableFuture<Void> checkRelease = CompletableFuture.completedFuture(null);

    InstallQuestions(@NotNull Disposable lifetime) {
        ServerInstallerManager.getInstance().registerFactory(TASK, (json, descriptor) -> {
            String name = json.get("name").getAsString();
            return new InstallerTask(null, name, null, null, descriptor) {
                @Override
                public boolean run(@NotNull InstallerContext context) {
                    boolean passes = installed;
                    checkRelease.join();
                    return passes;
                }
            };
        });
        Disposer.register(lifetime, () -> {
            checkRelease.complete(null);
            ServerInstallerManager.getInstance().unregisterFactory(TASK);
        });
        InstallQuestion.setAsker((question, project) -> {
            var answer = new CompletableFuture<Boolean>();
            answers.add(answer);
            return answer;
        }, lifetime);
    }

    /**
     * Waits until the given number of questions were asked, of which the last one waits for its answer.
     */
    void waitForQuestion(int number) {
        PlatformTestUtil.waitWithEventsDispatching(() -> number + " questions, rather than " + answers.size(),
                () -> answers.size() == number, TIMEOUT);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    boolean isOpen(int number) {
        return !answers.get(number - 1).isDone();
    }
}
