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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.util.system.CpuArch;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryBase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Discovers bundled LSP and DAP {@code installer.json} descriptors and resolves their
 * {@code download} configurations across all applicable OS and architecture combinations
 * using {@link InstallerTaskFactoryBase#getStringFromOs}.
 */
public final class InstallerDescriptorInventory {

    public enum ServerKind {
        LSP("lsp"),
        DAP("dap");

        private final @NotNull String folder;

        ServerKind(@NotNull String folder) {
            this.folder = folder;
        }

        public @NotNull String getFolder() {
            return folder;
        }
    }

    public record PlatformTarget(@NotNull String os,
                                 @NotNull String archLabel,
                                 @NotNull CpuArch cpuArch,
                                 @NotNull String osArch) {
        public @NotNull String id() {
            return "all".equals(os) ? "all" : os + "/" + archLabel;
        }
    }

    public record GitHubConfig(@NotNull String owner,
                               @NotNull String repository,
                               boolean prerelease,
                               @Nullable JsonObject githubJson) {
    }

    public record MavenConfig(@NotNull String groupId,
                              @NotNull String artifactId) {
    }

    public record DownloadSpec(@NotNull String installerId,
                               @NotNull String installerName,
                               @NotNull ServerKind kind,
                               @NotNull Path descriptorPath,
                               @Nullable GitHubConfig github,
                               @Nullable MavenConfig maven,
                               @Nullable String descriptorError,
                               boolean hasFallbackUrl,
                               @NotNull JsonObject downloadJson,
                               @NotNull List<PlatformTarget> targets) {
    }

    public record Inventory(@NotNull List<DownloadSpec> downloadSpecs,
                            int totalDescriptors,
                            int lspDescriptors,
                            int dapDescriptors) {
    }

    private static final List<String> SUPPORTED_OS = List.of("windows", "unix", "mac");

    private static final List<PlatformTarget> STANDARD_PLATFORMS = List.of(
            new PlatformTarget("windows", "x86_64", CpuArch.X86_64, "amd64"),
            new PlatformTarget("windows", "arm64", CpuArch.ARM64, "aarch64"),
            new PlatformTarget("unix", "x86_64", CpuArch.X86_64, "amd64"),
            new PlatformTarget("unix", "arm64", CpuArch.ARM64, "aarch64"),
            new PlatformTarget("mac", "x86_64", CpuArch.X86_64, "x86_64"),
            new PlatformTarget("mac", "arm64", CpuArch.ARM64, "aarch64")
    );

    private static final PlatformTarget ALL_PLATFORMS =
            new PlatformTarget("all", "all", CpuArch.X86_64, "amd64");

    private InstallerDescriptorInventory() {
    }

    /**
     * Discovers all {@code installer.json} descriptors under {@code templatesRoot/{lsp,dap}/.../installer.json}.
     */
    public static @NotNull Inventory discover(@NotNull Path templatesRoot) throws IOException {
        if (!Files.isDirectory(templatesRoot)) {
            throw new IllegalArgumentException("Templates root does not exist or is not a directory: " + templatesRoot);
        }

        List<DownloadSpec> specs = new ArrayList<>();
        int lspCount = 0;
        int dapCount = 0;

        for (ServerKind kind : ServerKind.values()) {
            Path kindDir = templatesRoot.resolve(kind.getFolder());
            if (!Files.isDirectory(kindDir)) {
                continue;
            }
            List<Path> installerFiles;
            try (Stream<Path> dirs = Files.list(kindDir)) {
                installerFiles = dirs
                        .filter(Files::isDirectory)
                        .map(dir -> dir.resolve("installer.json"))
                        .filter(Files::isRegularFile)
                        .sorted(Comparator.comparing(p -> p.getParent().getFileName().toString()))
                        .toList();
            }
            for (Path installerFile : installerFiles) {
                if (kind == ServerKind.LSP) {
                    lspCount++;
                } else {
                    dapCount++;
                }
                String installerId = installerFile.getParent().getFileName().toString();
                String content = Files.readString(installerFile, StandardCharsets.UTF_8);
                JsonObject root = JsonParser.parseString(content).getAsJsonObject();
                String name = JSONUtils.getString(root, "name");
                if (name == null || name.isBlank()) {
                    name = installerId;
                }
                List<JsonObject> downloadObjects = new ArrayList<>();
                collectDownloadTasks(root, downloadObjects);
                for (JsonObject downloadJson : downloadObjects) {
                    specs.add(parseDownloadSpec(installerId, name, kind, installerFile, downloadJson));
                }
            }
        }

        int totalDescriptors = lspCount + dapCount;
        if (totalDescriptors == 0) {
            throw new IllegalStateException("No installer.json descriptors found under: " + templatesRoot);
        }
        if (specs.isEmpty()) {
            throw new IllegalStateException("No download-backed installer descriptors found under: " + templatesRoot);
        }
        return new Inventory(List.copyOf(specs), totalDescriptors, lspCount, dapCount);
    }

    private static void collectDownloadTasks(@NotNull JsonElement element,
                                             @NotNull List<JsonObject> out) {
        if (!element.isJsonObject()) {
            return;
        }
        JsonObject obj = element.getAsJsonObject();
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            if (("download".equals(entry.getKey()) || "textMateBundle".equals(entry.getKey()))
                    && entry.getValue().isJsonObject()) {
                out.add(entry.getValue().getAsJsonObject());
            }
            collectDownloadTasks(entry.getValue(), out);
        }
    }

    private static @NotNull DownloadSpec parseDownloadSpec(@NotNull String installerId,
                                                           @NotNull String installerName,
                                                           @NotNull ServerKind kind,
                                                           @NotNull Path descriptorPath,
                                                           @NotNull JsonObject downloadJson) {
        List<String> errors = new ArrayList<>();
        GitHubConfig github = parseGitHubConfig(downloadJson, errors);
        MavenConfig maven = parseMavenConfig(downloadJson, errors);
        String descriptorError = errors.isEmpty() ? null : String.join("; ", errors);
        boolean hasFallbackUrl = downloadJson.has("url") && !downloadJson.get("url").isJsonNull();
        List<PlatformTarget> targets = resolveTargets(downloadJson, github);
        return new DownloadSpec(installerId, installerName, kind, descriptorPath, github, maven,
                descriptorError, hasFallbackUrl, downloadJson, targets);
    }

    private static @Nullable GitHubConfig parseGitHubConfig(@NotNull JsonObject downloadJson,
                                                            @NotNull List<String> errors) {
        if (!downloadJson.has("github") || downloadJson.get("github").isJsonNull()) {
            return null;
        }
        JsonElement githubElem = downloadJson.get("github");
        if (!githubElem.isJsonObject()) {
            errors.add("Invalid 'github' block: expected JSON object");
            return null;
        }
        JsonObject githubObj = githubElem.getAsJsonObject();
        String owner = JSONUtils.getString(githubObj, "owner");
        String repository = JSONUtils.getString(githubObj, "repository");
        if (owner == null || owner.isBlank() || repository == null || repository.isBlank()) {
            errors.add("Incomplete 'github' block: 'owner' and 'repository' are required");
            return null;
        }
        boolean prerelease = JSONUtils.getBoolean(githubObj, "prerelease");
        return new GitHubConfig(owner, repository, prerelease, githubObj);
    }

    private static @Nullable MavenConfig parseMavenConfig(@NotNull JsonObject downloadJson,
                                                          @NotNull List<String> errors) {
        if (!downloadJson.has("maven") || downloadJson.get("maven").isJsonNull()) {
            return null;
        }
        JsonElement mavenElem = downloadJson.get("maven");
        if (!mavenElem.isJsonObject()) {
            errors.add("Invalid 'maven' block: expected JSON object");
            return null;
        }
        JsonObject mavenObj = mavenElem.getAsJsonObject();
        String groupId = JSONUtils.getString(mavenObj, "groupId");
        String artifactId = JSONUtils.getString(mavenObj, "artifactId");
        if (groupId == null || groupId.isBlank() || artifactId == null || artifactId.isBlank()) {
            errors.add("Incomplete 'maven' block: 'groupId' and 'artifactId' are required");
            return null;
        }
        return new MavenConfig(groupId, artifactId);
    }

    private static @NotNull List<PlatformTarget> resolveTargets(@NotNull JsonObject downloadJson,
                                                                @Nullable GitHubConfig github) {
        boolean urlIsMap = isObjectProperty(downloadJson, "url");
        boolean assetIsMap = github != null && github.githubJson() != null
                && isObjectProperty(github.githubJson(), "asset");

        if (!urlIsMap && !assetIsMap) {
            return List.of(ALL_PLATFORMS);
        }

        Map<String, PlatformTarget> candidates = new LinkedHashMap<>();
        for (PlatformTarget target : STANDARD_PLATFORMS) {
            candidates.put(target.id(), target);
        }
        // Include any additional explicit OS/arch keys declared in url or github.asset (e.g. unix/riscv64 or default/riscv64)
        collectExplicitTargets(downloadJson.get("url"), candidates);
        if (github != null && github.githubJson() != null) {
            collectExplicitTargets(github.githubJson().get("asset"), candidates);
        }

        List<PlatformTarget> active = new ArrayList<>();
        for (PlatformTarget target : candidates.values()) {
            String assetPattern = (github != null && github.githubJson() != null)
                    ? InstallerTaskFactoryBase.getStringFromOs(github.githubJson(), "asset",
                    target.os(), target.cpuArch(), target.osArch())
                    : null;
            String fallbackUrl = InstallerTaskFactoryBase.getStringFromOs(downloadJson, "url",
                    target.os(), target.cpuArch(), target.osArch());
            if (assetPattern != null || fallbackUrl != null) {
                active.add(target);
            }
        }
        return active.isEmpty() ? List.of(ALL_PLATFORMS) : List.copyOf(active);
    }

    private static boolean isObjectProperty(@NotNull JsonObject obj, @NotNull String property) {
        return obj.has(property) && obj.get(property).isJsonObject();
    }

    private static void collectExplicitTargets(@Nullable JsonElement element,
                                               @NotNull Map<String, PlatformTarget> candidates) {
        if (element == null || !element.isJsonObject()) {
            return;
        }
        JsonObject osObj = element.getAsJsonObject();
        for (Map.Entry<String, JsonElement> osEntry : osObj.entrySet()) {
            String os = osEntry.getKey();
            if (!osEntry.getValue().isJsonObject()) {
                continue;
            }
            JsonObject archObj = osEntry.getValue().getAsJsonObject();
            List<String> targetOsList = "default".equals(os) ? SUPPORTED_OS : List.of(os);
            for (String archKey : archObj.keySet()) {
                if ("default".equals(archKey)) {
                    continue;
                }
                for (String targetOs : targetOsList) {
                    PlatformTarget target = toPlatformTarget(targetOs, archKey);
                    candidates.putIfAbsent(target.id(), target);
                }
            }
        }
    }

    private static @NotNull PlatformTarget toPlatformTarget(@NotNull String os, @NotNull String archKey) {
        return switch (archKey) {
            case "x86_64", "amd64" -> new PlatformTarget(os, "x86_64", CpuArch.X86_64, "amd64");
            case "arm64", "aarch64" -> new PlatformTarget(os, "arm64", CpuArch.ARM64, "aarch64");
            case "x86" -> new PlatformTarget(os, "x86", CpuArch.X86, "x86");
            case "arm", "arm32" -> new PlatformTarget(os, "arm32", CpuArch.ARM32, "arm");
            default -> new PlatformTarget(os, archKey, CpuArch.OTHER, archKey);
        };
    }
}
