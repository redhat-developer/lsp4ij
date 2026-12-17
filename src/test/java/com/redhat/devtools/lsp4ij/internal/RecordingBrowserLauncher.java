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
package com.redhat.devtools.lsp4ij.internal;

import com.intellij.ide.browsers.BrowserLauncher;
import com.intellij.ide.browsers.WebBrowser;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.ServiceContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A browser launcher which opens nothing and records what it is asked to open, so that a test can run the action of a
 * link of a notification (#2655) without opening the browser of the machine which runs it.
 */
public final class RecordingBrowserLauncher extends BrowserLauncher {

    private final List<String> urls = new CopyOnWriteArrayList<>();

    private RecordingBrowserLauncher() {
    }

    /**
     * Replaces the browser launcher of the IDE with one which records the URLs, until the given disposable is disposed.
     *
     * @param disposable what the replacement lasts as long as, as the disposable of the test.
     * @return the browser launcher which records the URLs.
     */
    public static @NotNull RecordingBrowserLauncher install(@NotNull Disposable disposable) {
        var launcher = new RecordingBrowserLauncher();
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), BrowserLauncher.class, launcher,
                disposable);
        return launcher;
    }

    /**
     * Returns the URLs which the launcher was asked to open, in order.
     *
     * @return the URLs which the launcher was asked to open.
     */
    public @NotNull List<String> getUrls() {
        return List.copyOf(urls);
    }

    @Override
    public void open(@NotNull String url) {
        urls.add(url);
    }

    @Override
    public void browse(@NotNull String url, @Nullable WebBrowser browser, @Nullable Project project) {
        urls.add(url);
    }

    @Override
    public void browse(@NotNull Path path) {
        urls.add(path.toUri().toString());
    }

    // Not marked as an override: IntelliJ 2025.3 has it as an abstract method, which 2026.3 no longer has at all
    public void browse(@NotNull File file) {
        urls.add(file.toURI().toString());
    }
}
