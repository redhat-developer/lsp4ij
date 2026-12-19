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
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Discovers bundled LSP and DAP {@code installer.json} descriptors and resolves their
 * {@code download} configurations across all applicable OS and architecture combinations
 * using {@link InstallerTaskFactoryBase#getStringFromOs}.
 */
@ApiStatus.Internal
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
                               boolean hasFallbackUrl,
                               @NotNull JsonObject downloadJson,
                               @NotNull List<PlatformTarget> targets) {
    }

    public record Inventory(@NotNull List<DownloadSpec> downloadSpecs,
                            int totalDescriptors,
                            int lspDescriptors,
                            int dapDescriptors) {
    }

    private static final List<PlatformTarget> STANDARD_PLATFORMS = List.of(
            new PlatformTarget("windows", "x86_64", CpuArch.X86_64, "amd64"),
            new PlatformTarget("windows", "x86", CpuArch.X86, "x86"),
            new PlatformTarget("windows", "arm64", CpuArch.ARM64, "aarch64"),
            new PlatformTarget("unix", "x86_64", CpuArch.X86_64, "amd64"),
            new PlatformTarget("unix", "x86", CpuArch.X86, "x86"),
            new PlatformTarget("unix", "arm64", CpuArch.ARM64, "aarch64"),
            new PlatformTarget("unix", "arm32", CpuArch.ARM32, "arm"),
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
        return new Inventory(List.copyOf(specs), lspCount + dapCount, lspCount, dapCount);
    }

    private static void collectDownloadTasks(@NotNull JsonElement element,
                                             @NotNull List<JsonObject> out) {
        if (!element.isJsonObject()) {
            return;
        }
        JsonObject obj = element.getAsJsonObject();
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            if ("download".equals(entry.getKey()) && entry.getValue().isJsonObject()) {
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
        GitHubConfig github = parseGitHubConfig(downloadJson);
        MavenConfig maven = parseMavenConfig(downloadJson);
        boolean hasFallbackUrl = downloadJson.has("url") && !downloadJson.get("url").isJsonNull();
        List<PlatformTarget> targets = resolveTargets(downloadJson, github);
        return new DownloadSpec(installerId, installerName, kind, descriptorPath, github, maven,
                hasFallbackUrl, downloadJson, targets);
    }

    private static @Nullable GitHubConfig parseGitHubConfig(@NotNull JsonObject downloadJson) {
        JsonObject githubObj = JSONUtils.getJsonObject(downloadJson, "github");
        if (githubObj == null) {
            return null;
        }
        String owner = JSONUtils.getString(githubObj, "owner");
        String repository = JSONUtils.getString(githubObj, "repository");
        if (owner == null || repository == null) {
            return null;
        }
        boolean prerelease = JSONUtils.getBoolean(githubObj, "prerelease");
        return new GitHubConfig(owner, repository, prerelease, githubObj);
    }

    private static @Nullable MavenConfig parseMavenConfig(@NotNull JsonObject downloadJson) {
        JsonObject mavenObj = JSONUtils.getJsonObject(downloadJson, "maven");
        if (mavenObj == null) {
            return null;
        }
        String groupId = JSONUtils.getString(mavenObj, "groupId");
        String artifactId = JSONUtils.getString(mavenObj, "artifactId");
        if (groupId == null || artifactId == null) {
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
        // Include any additional explicit OS/arch keys declared in url or github.asset (e.g. unix/riscv64)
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
            if ("default".equals(os) || !osEntry.getValue().isJsonObject()) {
                continue;
            }
            JsonObject archObj = osEntry.getValue().getAsJsonObject();
            for (String archKey : archObj.keySet()) {
                if ("default".equals(archKey)) {
                    continue;
                }
                PlatformTarget target = toPlatformTarget(os, archKey);
                candidates.putIfAbsent(target.id(), target);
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
