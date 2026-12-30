/*******************************************************************************
 * Copyright (c) 2023 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal;

import com.intellij.icons.AllIcons;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.util.ConcurrencyUtil;
import com.intellij.util.ExceptionUtil;
import com.redhat.devtools.lsp4ij.LSP4IJWebsiteUrlConstants;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EditServerAction;
import com.redhat.devtools.lsp4ij.installation.ServerNotInstalledException;
import com.redhat.devtools.lsp4ij.installation.StartCheckFailedException;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.settings.ErrorReportingKind;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.actions.DisableLanguageServerErrorAction;
import com.redhat.devtools.lsp4ij.settings.actions.EnableAndStartLanguageServerAction;
import com.redhat.devtools.lsp4ij.settings.actions.OpenUrlAction;
import com.redhat.devtools.lsp4ij.settings.actions.ReportErrorInLogAction;
import com.redhat.devtools.lsp4ij.settings.actions.ShowErrorLogAction;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;
import org.eclipse.lsp4j.jsonrpc.MessageIssueException;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.function.BiFunction;

import static com.intellij.openapi.progress.util.ProgressIndicatorUtils.checkCancelledEvenWithPCEDisabled;
import static com.redhat.devtools.lsp4ij.internal.CancellationUtil.isContentModified;
import static com.redhat.devtools.lsp4ij.internal.CancellationUtil.isRequestCancelled;
import static java.util.concurrent.TimeUnit.MILLISECONDS;

/**
 * LSP cancellation support hosts the list of LSP requests to cancel when a
 * process is canceled (ex: when completion is re-triggered, when hover is give
 * up, etc.)
 *
 * @see <a href=
 * "https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#cancelRequest">https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#cancelRequest</a>
 */
public class CancellationSupport implements CancelChecker {

    private static final Logger LOGGER = LoggerFactory.getLogger(CancellationSupport.class);

    private static final int MAX_REJECTED_EXECUTIONS_BEFORE_CANCELLATION = 16;

    private final List<CompletableFuture<?>> futuresToCancel;

    // cancel() and execute() can run on different threads.
    private volatile boolean cancelled;

    public CancellationSupport() {
        this.futuresToCancel = new CopyOnWriteArrayList<>();
        this.cancelled = false;
    }

    /**
     * Add the given future to the list of the futures to cancel (when CancellationSupport.cancel() is called)
     *
     * @param future the future to cancel when CancellationSupport.cancel() is called
     * @param <T>    the response type of the future.
     * @return the future to execute.
     */
    public <T> CompletableFuture<T> execute(@NotNull CompletableFuture<T> future) {
        return execute(future, (LanguageServerItem) null, null);
    }

    /**
     * Add the given future to the list of the futures to cancel (when CancellationSupport.cancel() is called)
     *
     * @param future         the future to cancel when CancellationSupport.cancel() is called.
     * @param languageServer the language server which have created the LSP future and null otherwise.
     * @param featureName    the LSP feature name (ex: textDocument/completion) and null otherwise.
     * @param <T>            the response type of the future.
     * @return the future to execute.
     */
    public <T> CompletableFuture<T> execute(@NotNull CompletableFuture<T> future,
                                            @Nullable LanguageServerItem languageServer,
                                            @Nullable String featureName) {
        return execute(future, languageServer, featureName, true);
    }

    /**
     * Add the given future to the list of the futures to cancel (when CancellationSupport.cancel() is called)
     *
     * @param future                    the future to cancel when CancellationSupport.cancel() is called.
     * @param languageServer            the language server which have created the LSP future and null otherwise.
     * @param featureName               the LSP feature name (ex: textDocument/completion) and null otherwise.
     * @param handleLanguageServerError true if the error coming from language server are caught and displayed as notification, log, ignore and false otherwise.
     * @param <T>                       the response type of the future.
     * @return the future to execute.
     */
    public <T> CompletableFuture<T> execute(@NotNull CompletableFuture<T> future,
                                            @Nullable LanguageServerItem languageServer,
                                            @Nullable String featureName,
                                            boolean handleLanguageServerError) {
        if (cancelled) {
            CancellationSupport.cancel(future);
            throw new ProcessCanceledException();
        } else {
            // Add the future to the list of the futures to cancel (when CancellationSupport.cancel() is called)
            this.futuresToCancel.add(future);
            if (languageServer != null) {
                // It is an LSP request (ex : textDocument/completion)
                // Handle the LSP request response to show LSP error (ResponseErrorException) in an IJ notification
                // In this error case, the future will return null as response instead of throwing the ResponseErrorException error
                // to avoid breaking the LSP request response of another language server (when file is associated to several language servers)
                future = future.handle(handleLSPFeatureResult(languageServer, featureName, handleLanguageServerError));
                // Navigation consumers resolve PSI synchronously. Fetch server-owned URIs
                // before they enter read actions, without changing ordinary query results.
                future = future.thenCompose(result -> languageServer.getClientFeatures()
                        .prepareDocumentContent(result, languageServer.getServer()));
                this.futuresToCancel.add(future);
                if (cancelled) {
                    CancellationSupport.cancel(future);
                }
            }
        }
        return future;
    }

    @NotNull
    private static <T> BiFunction<T, Throwable, T> handleLSPFeatureResult(@NotNull LanguageServerItem languageServer,
                                                                          @Nullable String featureName,
                                                                          boolean handleLanguageServerError) {
        return (result, error) -> {
            if (error instanceof ResponseErrorException responseError) {
                if (isRequestCancelled(responseError)) {
                    // Don't show cancelled error
                    return null;
                }
                if (isContentModified(responseError)) {
                    // Ignore the content modified error
                    return null;
                }
                if (handleLanguageServerError) {
                    handleLanguageServerError(languageServer, featureName, responseError);
                    // return null as response instead of throwing the ResponseErrorException error
                    // to avoid breaking the LSP request response of another language server (when file is associated to several language servers)
                    return null;
                }
            }
            if (error != null) {
                if (error instanceof CancellationException) {
                    // This case occurs when an LSP request is cancelled and call https://github.com/eclipse-lsp4j/lsp4j/blob/783b6e788c1e374b6de63f69804c7d0f96be4da2/org.eclipse.lsp4j.jsonrpc/src/main/java/org/eclipse/lsp4j/jsonrpc/RemoteEndpoint.java#L161
                    // if CancellationException is rethrown, the call of super.cancel(...) throws again CancellationException
                    // and logs strange error like
                    // - https://github.com/redhat-developer/lsp4ij/issues/1204
                    // - Caused by: java.util.concurrent.CancellationException
                    //	at java.base/java.util.concurrent.CompletableFuture.cancel(CompletableFuture.java:2478)
                    // To fix those issues, we ignore CancellationException in this case.
                    // Note: ProcessCanceledException extends CancellationException, so it's also caught here
                    return null;
                }
                // Check if the error is a CompletionException wrapping a CancellationException (including ProcessCanceledException)
                if (error instanceof CompletionException && error.getCause() instanceof CancellationException) {
                    // Same as above, but for wrapped cancellation exceptions
                    return null;
                }
                if (error instanceof MessageIssueException) {
                    return null;
                }
                // Check if the error is a CompletionException wrapping a MessageIssueException
                if (error instanceof CompletionException && error.getCause() instanceof MessageIssueException) {
                    return null;
                }
                if (error instanceof RuntimeException) {
                    throw (RuntimeException) error;
                }
                // Rethrow the error
                throw new CompletionException(error);
            }
            // Return the response
            return result;
        };
    }

    /**
     * Reports the given error of a language server as the errors of its requests are reported, as its client features
     * say: in a notification by default. A cancelled request, or one whose content changed, isn't reported.
     *
     * @param languageServer the language server which answered with the error.
     * @param featureName    the LSP request (ex: workspace/willRenameFiles).
     * @param error          the error.
     */
    public static void reportLanguageServerError(@NotNull LanguageServerItem languageServer,
                                                 @Nullable String featureName,
                                                 @NotNull ResponseErrorException error) {
        if (!isRequestCancelled(error) && !isContentModified(error)) {
            handleLanguageServerError(languageServer, featureName, error);
        }
    }

    private static void handleLanguageServerError(@NotNull LanguageServerItem languageServer,
                                                  @Nullable String featureName,
                                                  @NotNull ResponseErrorException error) {
        ErrorReportingKind errorReportingKind = getReportErrorKind(languageServer);
        switch (errorReportingKind) {
            case as_notification -> // Show LSP error (ResponseErrorException) in an IJ notification
                    showNotificationError(languageServer.getServerWrapper(), featureName, error);
            case in_log -> {
                // Show LSP error in the log, as a warning: IntelliJ shows an error in the log as an IDE error
                String languageServerName = languageServer.getServerDefinition().getDisplayName();
                LOGGER.warn("Error while consuming '" + featureName + "' with language server '" + languageServerName + "'", error);
            }
            default -> {
                // Do nothing
            }
        }
    }

    /**
     * Returns the content of the notification which shows the given error of a start of a language server: its
     * message, or what the installer checks before the start says (#2502), without its links, which are actions of the
     * notification (#2655), so that a start which fails again with the same error doesn't show it anew.
     *
     * @param error the error of the start.
     * @return the content of the notification.
     */
    @ApiStatus.Internal
    public static @Nullable String getNotificationContent(@NotNull Throwable error) {
        return error instanceof StartCheckFailedException failed
                ? NotificationLinks.extract(failed.getFailure().toHtml()).html()
                : error.getMessage();
    }

    @ApiStatus.Internal
    public static Notification showNotificationError(@NotNull LanguageServerWrapper languageServer,
                                                     @Nullable String subtitle,
                                                     @NotNull Exception error) {
        return showNotificationError(languageServer, subtitle, error,
                ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, true);
    }

    /**
     * Reports an error of a language server's start, or of its unexpected stop, as its error reporting says, as an error
     * of a request is (#2616): with a notification in the group of start errors, in the log, or not at all. An error
     * whose notification offers what fixes the start, as one which says that the language server isn't installed and
     * how to install it, or what the installer checks before the start, is always shown, without the actions which
     * change the error reporting.
     *
     * @param languageServer the language server which couldn't start, or which stopped unexpectedly.
     * @param subtitle       the notification subtitle.
     * @param error          the error of the start, or of the unexpected stop.
     * @return the shown notification, or null when the error reporting of the language server shows none.
     */
    @ApiStatus.Internal
    public static @Nullable Notification showNotificationStartError(@NotNull LanguageServerWrapper languageServer,
                                                                    @Nullable String subtitle,
                                                                    @NotNull Exception error) {
        boolean offersItsFix = error instanceof ServerNotInstalledException || error instanceof StartCheckFailedException;
        if (!offersItsFix) {
            switch (getReportErrorKind(languageServer.getProject(), languageServer.getServerDefinition().getId())) {
                case none -> {
                    return null;
                }
                case in_log -> {
                    // As a warning: IntelliJ shows an error in the log as an IDE error
                    String label = languageServer.getInstanceLabel();
                    LOGGER.warn("Cannot start language server '" + languageServer.getServerDefinition().getDisplayName()
                            + (label != null ? " (" + label + ")" : "") + "'", error);
                    return null;
                }
                default -> {
                    // Shown as a notification
                }
            }
        }
        return showNotificationError(languageServer, subtitle, error,
                LSPNotificationConstants.LANGUAGE_SERVER_START_ERRORS_ID, !offersItsFix);
    }

    private static Notification showNotificationError(@NotNull LanguageServerWrapper languageServer,
                                                      @Nullable String subtitle,
                                                      @NotNull Exception error,
                                                      @NotNull String groupId,
                                                      boolean withErrorReportingActions) {
        var languageServerDefinition = languageServer.getServerDefinition();
        var project = languageServer.getProject();
        Notification notification = new Notification(groupId,
                getLanguageServerName(languageServer),
                Objects.requireNonNullElse(getNotificationContent(error), ""),
                NotificationType.ERROR);
        notification.setSubtitle(subtitle);
        addStartCheckActions(notification, error);
        notification.addAction(new ShowErrorLogAction(languageServer));
        if (error instanceof ServerNotInstalledException) {
            // As the question whether to install it, which the user answered with Not now (#2924)
            var editServer = new EditServerAction(languageServerDefinition);
            // A link, as the other actions, which have no icon
            editServer.getTemplatePresentation().setIcon(null);
            notification.addAction(editServer);
        }
        if (withErrorReportingActions) {
            notification.addAction(new DisableLanguageServerErrorAction(notification, languageServerDefinition, project));
            notification.addAction(new ReportErrorInLogAction(notification, languageServerDefinition, project));
        }
        notification.addAction(new OpenUrlAction(LSP4IJWebsiteUrlConstants.FEEDBACK_URL));
        notification.setIcon(AllIcons.General.Error);
        Notifications.Bus.notify(notification, project);
        return notification;
    }

    /**
     * Shows that too many failed starts disabled the given language server, with the error of the last one, and an
     * action which enables and starts it again: otherwise, only the Language Servers view would say so.
     *
     * @param languageServer the disabled language server.
     * @param error          the error of its last start.
     * @param failedStarts   how many starts failed.
     * @return the shown notification.
     */
    @ApiStatus.Internal
    public static Notification showNotificationDisabled(@NotNull LanguageServerWrapper languageServer,
                                                        @NotNull Exception error,
                                                        int failedStarts) {
        Notification notification = new Notification(LSPNotificationConstants.LANGUAGE_SERVER_START_ERRORS_ID,
                getLanguageServerName(languageServer),
                Objects.requireNonNullElse(getNotificationContent(error), ""),
                NotificationType.ERROR);
        notification.setSubtitle(LanguageServerBundle.message("language.server.disabled.after.failed.starts", failedStarts));
        // The action which fixes what the installer checks before the start, as setting a version of the runtime,
        // comes before the one which starts the language server again
        addStartCheckActions(notification, error);
        notification.addAction(new EnableAndStartLanguageServerAction(languageServer));
        notification.addAction(new ShowErrorLogAction(languageServer));
        notification.setIcon(AllIcons.General.Error);
        Notifications.Bus.notify(notification, languageServer.getProject());
        return notification;
    }

    /**
     * Gives the given notification of the given error of a start the actions of what the installer checks before the
     * start, which fix it, as one which sets a version of the runtime for the project (#2502), and then those which
     * open the links of its message (#2655).
     */
    private static void addStartCheckActions(@NotNull Notification notification, @NotNull Exception error) {
        if (error instanceof StartCheckFailedException failed) {
            failed.getFailure().actions().forEach(notification::addAction);
            notification.addActions(NotificationLinks.extract(failed.getFailure().toHtml()).actions());
        }
    }

    /**
     * Returns the name of the given language server, with the label of its instance, which says which one it is, and
     * that it is a language server, unless its name says so (#2974).
     */
    private static @NotNull String getLanguageServerName(@NotNull LanguageServerWrapper languageServer) {
        return ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER.describe(
                languageServer.getServerDefinition().getDisplayName(), languageServer.getInstanceLabel());
    }

    /**
     * Returns the error reporting kind for the given language server.
     *
     * @param languageServer the language server.
     * @return the error reporting kind for the given language server.
     */
    @NotNull
    private static ErrorReportingKind getReportErrorKind(@NotNull LanguageServerItem languageServer) {
        return getReportErrorKind(languageServer.getProject(), languageServer.getServerDefinition().getId());
    }

    @NotNull
    private static ErrorReportingKind getReportErrorKind(@NotNull Project project, @NotNull String languageServerId) {
        ErrorReportingKind errorReportingKind = null;
        ProjectLanguageServerSettings.LanguageServerDefinitionSettings settings = ProjectLanguageServerSettings.getInstance(project)
                .getLanguageServerSettings(languageServerId);
        if (settings != null) {
            errorReportingKind = settings.getErrorReportingKind();
        }
        return errorReportingKind != null ? errorReportingKind : ErrorReportingKind.getDefaultValue();
    }

    /**
     * Cancel all LSP requests.
     */
    public void cancel() {
        if (cancelled) {
            return;
        }
        this.cancelled = true;
        for (CompletableFuture<?> futureToCancel : futuresToCancel) {
            CancellationSupport.cancel(futureToCancel);
        }
        futuresToCancel.clear();
    }

    @Override
    public void checkCanceled() {
        // When LSP requests are called (ex : 'textDocument/completion') the LSP
        // response
        // items are used to compose some UI item (ex : LSP CompletionItem are translate
        // to IJ LookupElement fo).
        // If the cancel occurs after the call of those LSP requests, the component
        // which uses the LSP responses
        // can call checkCanceled to stop the UI creation.
        if (cancelled) {
            throw new CancellationException();
        }
    }

    public static void forwardCancellation(CompletableFuture<?> from, CompletableFuture<?>... to) {
        from.exceptionally(t -> {
            if (t instanceof CancellationException) {
                if (to != null) {
                    for (var f : to) {
                        cancel(f);
                    }
                }
            }
            return null;
        });
    }

    /**
     * Cancel the given future with any error.
     *
     * @param future the future to cancel.
     */
    public static void cancel(@Nullable Future<?> future) {
        if (future != null && !future.isDone()) {
            try {
                future.cancel(true);
            } catch (Throwable e) {
                // Ignore any error while cancelling the future.
                LOGGER.warn("Unexpected error while cancelling future", e);
            }
        }
    }

    /**
     * Wait for the done of the given future and stop the wait if {@link ProcessCanceledException} is thrown.
     *
     * @param future the future to wait.
     * @param <T>    the response type of the future.
     * @return the result of the future, or null if the future failed.
     * @throws ProcessCanceledException if the future is cancelled, or the progress is canceled.
     */
    public static <T> T awaitWithCheckCanceled(@NotNull Future<T> future) {
        ProgressIndicator indicator = ProgressManager.getInstance().getProgressIndicator();
        return awaitWithCheckCanceled(future, indicator);
    }

    public static <T> T awaitWithCheckCanceled(@NotNull Future<T> future, @Nullable ProgressIndicator indicator) {
        int rejectedExecutions = 0;
        while (true) {
            checkCancelledEvenWithPCEDisabled(indicator);
            try {
                return future.get(ConcurrencyUtil.DEFAULT_TIMEOUT_MS, MILLISECONDS);
            }
            catch (TimeoutException ignore) {
            }
            //TODO RC: in a non-cancellable section we could still (re-)throw a (P)CE if the _awaited_ code gets cancelled
            //         (nowadays it is mistakenly considered an error) -- [Daniil et all, private conversation]
            catch (CancellationException e) {
                // In LSP4IJ context, the future can be cancelled, we need to catch this exception
                // to avoid logging CancellationException as an error
                // See https://github.com/JetBrains/intellij-community/blob/b764e70363e0c967a536256d0e057ea1f9053ff7/platform/ide-core-impl/src/com/intellij/openapi/progress/util/ProgressIndicatorUtils.java#L373
                throw new ProcessCanceledException(e);
            }
            catch (RejectedExecutionException ree) {
                //EA-225412: FJP throws REE (which propagates through futures) e.g. when FJP reaches max
                // threads while compensating for too many managedBlockers -- or when it is shutdown.

                //This branch creates a risk of infinite loop -- i.e. if the current thread itself is somehow
                // responsible for FJP resource exhaustion, hence can't release anything, each consequent
                // future.get() will throw the same REE again and again. So let's limit retries:
                rejectedExecutions++;
                if (rejectedExecutions > MAX_REJECTED_EXECUTIONS_BEFORE_CANCELLATION) {
                    //RC: It would be clearer to rethrow ree itself -- but I doubt many callers are ready for it,
                    //    while all callers are ready for PCE, hence...
                    throw new ProcessCanceledException(ree);
                }
            }
            catch (InterruptedException e) {
                throw new ProcessCanceledException(e);
            }
            catch (Throwable e) {
                Throwable cause = e.getCause();
                if (cause instanceof ProcessCanceledException) {
                    throw (ProcessCanceledException)cause;
                }
                if (cause instanceof CancellationException) {
                    throw new ProcessCanceledException(cause);
                }
                if (e instanceof ExecutionException failure) {
                    // The future failed: return no result, as CompletableFutures.awaitWithCheckCanceled does
                    CompletableFutures.logFailure(failure);
                    return null;
                }
                ExceptionUtil.rethrow(e);
            }
        }

    }
}
