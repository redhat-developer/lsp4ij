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
package com.redhat.devtools.lsp4ij.installation.audit;

import com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAudit.AuditReport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * CLI entry point for running the bundled installer download audit from Gradle or CI.
 */
@ApiStatus.Internal
public final class InstallerDownloadAuditMain {

    private InstallerDownloadAuditMain() {
    }

    public static void main(String[] args) throws IOException {
        Path templatesDir = Path.of("src/main/resources/templates");
        Path jsonReport = null;
        Path markdownReport = null;
        boolean failOnOutdated = false;
        int timeoutMs = 15_000;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--templates-dir" -> templatesDir = Path.of(requireArg(args, ++i, "--templates-dir"));
                case "--json-report" -> jsonReport = Path.of(requireArg(args, ++i, "--json-report"));
                case "--markdown-report" -> markdownReport = Path.of(requireArg(args, ++i, "--markdown-report"));
                case "--fail-on-outdated" -> failOnOutdated = true;
                case "--timeout-ms" -> timeoutMs = Integer.parseInt(requireArg(args, ++i, "--timeout-ms"));
                default -> throw new IllegalArgumentException("Unknown argument: " + args[i]);
            }
        }

        InstallerDownloadAudit audit = new InstallerDownloadAudit(
                "https://api.github.com",
                "https://search.maven.org",
                "https://repo1.maven.org/maven2",
                System::getenv,
                timeoutMs
        );
        AuditReport report = audit.run(templatesDir);

        String markdown = report.toMarkdown();
        System.out.println(markdown);

        if (jsonReport != null) {
            writeFile(jsonReport, report.toJson());
        }
        if (markdownReport != null) {
            writeFile(markdownReport, markdown);
        }

        int exitCode = report.exitCode(failOnOutdated);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    private static @NotNull String requireArg(String[] args, int index, @NotNull String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index];
    }

    private static void writeFile(@NotNull Path path, @NotNull String content) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }
}
