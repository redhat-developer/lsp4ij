/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.download;

import com.intellij.execution.wsl.WslPath;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.components.BrowserLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.io.HttpRequests;
import com.intellij.util.ui.JBUI;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersionRange;
import com.redhat.devtools.lsp4ij.installation.download.InstalledRuntimes.InstalledRuntime;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.Action;
import javax.swing.JComponent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.intellij.openapi.util.text.StringUtil.escapeXmlEntities;

/**
 * Downloads Node.js for LSP4IJ once the user agrees, with the version, the size and the source in the question (#3017).
 */
@ApiStatus.Internal
public final class NodejsInstallation {

    private static final Logger LOGGER = LoggerFactory.getLogger(NodejsInstallation.class);

    /**
     * The release which the question offers.
     *
     * @param asset its archive.
     * @param size  the size of the archive in bytes, or -1 if the server doesn't say it.
     */
    record Offer(@NotNull AssetFetcher.FoundAsset asset, long size) {

        /**
         * Returns the question, as "Download Node.js 26.15.1 (58 MB) from nodejs.org for LSP4IJ?".
         */
        @NotNull String question() {
            return size > 0
                    ? LanguageServerBundle.message("runtimes.download.question.with.size", asset.release(),
                    StringUtil.formatFileSize(size))
                    : LanguageServerBundle.message("runtimes.download.question", asset.release());
        }
    }

    /**
     * Asks the user, on the EDT, and returns true for a download.
     */
    @FunctionalInterface
    interface Asker {
        boolean ask(@NotNull Offer offer, @Nullable String reason, @Nullable Project project);
    }

    private static final int LOCK_POLL_MILLIS = 200;
    // One question at a time, as two servers can need Node.js at once
    private static final ReentrantLock QUESTION = new ReentrantLock();

    private static final Asker DIALOG = (offer, reason, project) ->
            new QuestionDialog(offer, reason, project).showAndGet();

    private static volatile @NotNull Asker asker = DIALOG;
    private static volatile @NotNull Function<@Nullable String, @NotNull AssetFetcher> fetchers =
            range -> new NodejsFetcher(range, false);

    private NodejsInstallation() {
    }

    /**
     * For the tests: takes the releases of the given fetchers, by their range, and the answer of the given predicate to
     * the question and its reason, until the given parent is disposed.
     */
    @TestOnly
    public static void set(@NotNull Function<@Nullable String, @NotNull AssetFetcher> testFetchers,
                           @NotNull BiPredicate<@NotNull String, @Nullable String> answer,
                           @NotNull Disposable parent) {
        var fetchersBefore = fetchers;
        var askerBefore = asker;
        fetchers = testFetchers;
        asker = (offer, reason, project) -> answer.test(offer.question(), reason);
        Disposer.register(parent, () -> {
            fetchers = fetchersBefore;
            asker = askerBefore;
        });
    }

    /**
     * Returns true if LSP4IJ can offer Node.js for the servers of the given project: there is an archive for this
     * platform, and the servers don't run in WSL, where the one of Windows doesn't help.
     */
    public static boolean isSupported(@Nullable Project project) {
        String directory = project != null ? project.getBasePath() : null;
        return NodejsFetcher.isPlatformSupported()
                && (directory == null || !WslPath.isWslUncPath(directory.replace('/', '\\')));
    }

    /**
     * Looks up the newest LTS release in the given range, asks the user, and installs it, unless one in the range is
     * installed, as once the question of another server is answered, for which this one waits. A failure shows in a
     * notification. Not on the EDT.
     *
     * @param range     the versions which the server supports, as {@code >=22}, or null for any.
     * @param reason    why it is needed, as text, or null.
     * @param project   the project, or null.
     * @param indicator the progress, which can cancel it.
     * @return the installed version, or empty if the user declined or if it failed.
     * @throws ProcessCanceledException if the indicator is cancelled.
     */
    public static @NotNull Optional<InstalledRuntime> askAndInstall(@Nullable String range,
                                                                    @Nullable String reason,
                                                                    @Nullable Project project,
                                                                    @NotNull ProgressIndicator indicator) {
        return askAndInstall(range, reason, project, indicator, failure -> notifyFailure(failure, project));
    }

    /**
     * As {@link #askAndInstall(String, String, Project, ProgressIndicator)}, with the given consumer for the text of a
     * failure, as for a dialog, in front of which no notification shows.
     */
    public static @NotNull Optional<InstalledRuntime> askAndInstall(@Nullable String range,
                                                                    @Nullable String reason,
                                                                    @Nullable Project project,
                                                                    @NotNull ProgressIndicator indicator,
                                                                    @NotNull Consumer<@NotNull String> onFailure) {
        try {
            do {
                indicator.checkCanceled();
            } while (!QUESTION.tryLock(LOCK_POLL_MILLIS, TimeUnit.MILLISECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProcessCanceledException(e);
        }
        try {
            var versions = range != null ? RuntimeVersionRange.parse(range) : null;
            var installed = range != null && versions == null ? Optional.<InstalledRuntime>empty()
                    : InstalledRuntimes.getInstance().find(versions);
            return installed.isPresent() ? installed : ask(range, reason, project, indicator, onFailure);
        } finally {
            QUESTION.unlock();
        }
    }

    private static @NotNull Optional<InstalledRuntime> ask(@Nullable String range,
                                                           @Nullable String reason,
                                                           @Nullable Project project,
                                                           @NotNull ProgressIndicator indicator,
                                                           @NotNull Consumer<@NotNull String> onFailure) {
        if (asker == DIALOG && ApplicationManager.getApplication().isHeadlessEnvironment()) {
            // Without a user there is nobody to agree, so nothing is looked up either
            return Optional.empty();
        }
        indicator.setIndeterminate(true);
        indicator.setText(LanguageServerBundle.message("runtimes.download.looking.up"));
        List<String> failures = new ArrayList<>();
        var asset = fetchers.apply(range).findAsset(release -> true, file -> true, new Reporter() {
            @Override
            public void setText(@NotNull String text) {
                indicator.setText2(text);
            }

            @Override
            public void setText(@NotNull String text, @NotNull Exception e) {
                indicator.setText2(text);
            }

            @Override
            public void addFailureReason(@NotNull String failure) {
                failures.add(failure);
            }

            @Override
            public void checkCanceled() {
                indicator.checkCanceled();
            }
        });
        indicator.checkCanceled();
        if (asset == null) {
            onFailure.accept(String.join("\n", failures));
            return Optional.empty();
        }
        var offer = new Offer(asset, getSize(asset.downloadUrl()));
        indicator.checkCanceled();
        var agreed = new AtomicBoolean();
        // Any modality: the settings may be open, and the question changes nothing of the project
        ApplicationManager.getApplication().invokeAndWait(
                () -> agreed.set(!indicator.isCanceled() && (project == null || !project.isDisposed())
                        && asker.ask(offer, reason, project)), ModalityState.any());
        indicator.checkCanceled();
        if (!agreed.get()) {
            return Optional.empty();
        }
        indicator.setText(LanguageServerBundle.message("runtimes.download.installing", asset.release()));
        indicator.setText2("");
        try {
            return Optional.of(InstalledRuntimes.getInstance().install(asset, indicator));
        } catch (IOException e) {
            LOGGER.warn("Cannot install Node.js {}", asset.release(), e);
            onFailure.accept(Objects.requireNonNullElse(e.getMessage(), e.toString()));
            return Optional.empty();
        }
    }

    private static long getSize(@NotNull String url) {
        try {
            return HttpRequests.head(url).connect(request -> request.getConnection().getContentLengthLong());
        } catch (IOException e) {
            // The question then has no size, and the download says what fails
            LOGGER.debug("Cannot read the size of {}", url, e);
            return -1;
        }
    }

    private static void notifyFailure(@NotNull String reason, @Nullable Project project) {
        Notifications.Bus.notify(new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                LanguageServerBundle.message("runtimes.download.failed.title"),
                escapeXmlEntities(reason).replace("\n", "<br>"), NotificationType.ERROR), project);
    }

    private static final class QuestionDialog extends DialogWrapper {

        private final @NotNull Offer offer;
        private final @Nullable String reason;

        QuestionDialog(@NotNull Offer offer, @Nullable String reason, @Nullable Project project) {
            super(project, false);
            this.offer = offer;
            this.reason = reason;
            setTitle(LanguageServerBundle.message("runtimes.download.title"));
            setOKButtonText(LanguageServerBundle.message("runtimes.download.ok"));
            setCancelButtonText(LanguageServerBundle.message("runtimes.download.not.now"));
            setResizable(false);
            init();
        }

        @Override
        protected @NotNull JComponent createCenterPanel() {
            String text = "<html><body style='width: " + JBUI.scale(380) + "px'>"
                    + (reason != null ? "<p>" + escapeXmlEntities(reason) + "</p><br>" : "")
                    + "<p><b>" + escapeXmlEntities(offer.question()) + "</b></p><br><p>"
                    + escapeXmlEntities(LanguageServerBundle.message("runtimes.download.explanation",
                    InstalledRuntimes.getInstance().getDirectory())) + "</p></body></html>";
            return JBUI.Panels.simplePanel(0, JBUI.scale(8))
                    .addToCenter(new JBLabel(text))
                    .addToBottom(JBUI.Panels.simplePanel().addToLeft(new BrowserLink(
                            LanguageServerBundle.message("runtimes.download.license"),
                            "https://github.com/nodejs/node/blob/v" + offer.asset().release() + "/LICENSE")));
        }

        @Override
        protected Action @NotNull [] createActions() {
            return new Action[]{getOKAction(), getCancelAction()};
        }
    }
}
