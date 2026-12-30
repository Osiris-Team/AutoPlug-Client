/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.tools;

import com.osiris.autoplug.client.configs.UpdaterConfig;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedToolsManager.OperationOutcome;
import com.osiris.autoplug.client.tasks.updater.tools.ManagedToolsManager.ToolSyncResult;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.betterthread.BThread;
import com.osiris.betterthread.BThreadManager;
import com.osiris.jlib.logger.AL;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Keeps self-contained static CLI tools ({@code rg}, {@code fd}, {@code jq}, {@code 7z}, {@code zstd},
 * and optional {@code pwsh}) installed and up to date inside {@code ./autoplug/tools/bin/} so
 * AutoPlug-Web's File Manager and S-Console always have fast, modern, rootless binaries available.
 */
public class TaskToolsUpdater extends BThread {

    /** Optional override for NOTIFY / MANUAL / AUTOMATIC (used by {@code .update tools} / {@code .install tool}). */
    @Nullable
    public String profileOverride;

    /** Optional explicit tool filter (e.g. {@code rg}, {@code pwsh}); bypasses {@code tools-updater.enable} when set. */
    @Nullable
    public String targetToolId;

    /** Optional manager override for testing (defaults to {@code new ManagedToolsManager(GD.WORKING_DIR)}). */
    @Nullable
    public ManagedToolsManager managerOverride;

    private final List<ToolSyncResult> results = new ArrayList<>();

    public TaskToolsUpdater(String name, BThreadManager manager) {
        super(name, manager);
    }

    @NotNull
    public List<ToolSyncResult> getResults() {
        return results;
    }

    @Override
    public void runAtStart() throws Exception {
        super.runAtStart();
        UpdaterConfig updaterConfig = new UpdaterConfig();

        boolean targetedSingle = targetToolId != null && !targetToolId.trim().isEmpty();
        if (!targetedSingle && !updaterConfig.tools_updater.asBoolean()) {
            skip();
            return;
        }

        String profile = (profileOverride != null && !profileOverride.trim().isEmpty())
                ? profileOverride.trim()
                : updaterConfig.tools_updater_profile.asString();
        if (profile == null || profile.trim().isEmpty()) {
            profile = "AUTOMATIC";
        }
        boolean requireSha256 = updaterConfig.tools_updater_require_sha256.asBoolean();

        List<ManagedCliTool> toolsToProcess = resolveTargetTools(updaterConfig);
        if (toolsToProcess.isEmpty()) {
            setStatus("No valid CLI tools configured under tools-updater.tools.");
            skip();
            return;
        }

        File rootDir = GD.WORKING_DIR != null ? GD.WORKING_DIR : new File(System.getProperty("user.dir"));
        ManagedToolsManager toolsManager = managerOverride != null
                ? managerOverride
                : new ManagedToolsManager(rootDir);

        setMax(toolsToProcess.size());
        setNow(0);

        int installedOrUpdated = 0;
        int upToDate = 0;
        int notifyCount = 0;
        int manualCount = 0;
        int skippedOs = 0;
        int failed = 0;

        for (int i = 0; i < toolsToProcess.size(); i++) {
            ManagedCliTool tool = toolsToProcess.get(i);
            final int stepIndex = i + 1;
            setStatus("[" + stepIndex + "/" + toolsToProcess.size() + "] Checking " + tool.displayName + "...");

            ToolSyncResult res = toolsManager.syncTool(tool, profile, requireSha256,
                    msg -> setStatus("[" + stepIndex + "/" + toolsToProcess.size() + "] " + msg));
            results.add(res);

            if (res.outcome == OperationOutcome.INSTALLED || res.outcome == OperationOutcome.UPDATED) {
                installedOrUpdated++;
                safeLogInfo("[ToolsUpdater] " + res.message);
            } else if (res.outcome == OperationOutcome.UP_TO_DATE) {
                upToDate++;
            } else if (res.outcome == OperationOutcome.UPDATE_AVAILABLE_NOTIFY) {
                notifyCount++;
                addInfo(res.message);
            } else if (res.outcome == OperationOutcome.DOWNLOADED_MANUAL) {
                manualCount++;
                safeLogInfo("[ToolsUpdater] " + res.message);
            } else if (res.outcome == OperationOutcome.UNSUPPORTED_PLATFORM) {
                skippedOs++;
                safeLogDebug("[ToolsUpdater] " + res.message);
            } else {
                failed++;
                addWarning(res.message);
            }
            setNow(stepIndex);
        }

        StringBuilder summary = new StringBuilder();
        summary.append("CLI tools (").append(toolsManager.getPlatform().id()).append("): ");
        if (installedOrUpdated > 0) summary.append(installedOrUpdated).append(" installed/updated, ");
        if (upToDate > 0) summary.append(upToDate).append(" up-to-date, ");
        if (notifyCount > 0) summary.append(notifyCount).append(" update(s) available, ");
        if (manualCount > 0) summary.append(manualCount).append(" downloaded, ");
        if (skippedOs > 0) summary.append(skippedOs).append(" n/a on OS, ");
        if (failed > 0) summary.append(failed).append(" failed, ");

        String text = summary.toString();
        if (text.endsWith(", ")) {
            text = text.substring(0, text.length() - 2);
        }
        setStatus(text);
        if (failed > 0 && installedOrUpdated == 0 && upToDate == 0 && notifyCount == 0 && manualCount == 0) {
            finish(false);
        } else {
            finish(true);
        }
    }

    @NotNull
    private List<ManagedCliTool> resolveTargetTools(@NotNull UpdaterConfig updaterConfig) {
        if (targetToolId != null && !targetToolId.trim().isEmpty()) {
            ManagedCliTool single = ManagedCliTool.fromId(targetToolId);
            if (single == null) {
                addWarning("Unknown managed CLI tool '" + targetToolId + "'. Supported: rg, fd, jq, 7z, zstd, pwsh");
                return new ArrayList<>();
            }
            List<ManagedCliTool> one = new ArrayList<>();
            one.add(single);
            return one;
        }

        Set<ManagedCliTool> selected = new LinkedHashSet<>();
        List<String> configured = updaterConfig.tools_updater_list.asStringList();
        if (configured != null) {
            for (String raw : configured) {
                if (raw == null || raw.trim().isEmpty()) continue;
                ManagedCliTool tool = ManagedCliTool.fromId(raw);
                if (tool != null) {
                    selected.add(tool);
                } else {
                    addWarning("Ignoring unknown tool '" + raw + "' in updater.yml -> tools-updater.tools.");
                }
            }
        }
        return new ArrayList<>(selected);
    }

    private void safeLogInfo(@NotNull String msg) {
        try {
            if (AL.isStarted) AL.info(msg);
        } catch (Throwable ignored) {
        }
    }

    private void safeLogDebug(@NotNull String msg) {
        try {
            if (AL.isStarted) AL.debug(this.getClass(), msg);
        } catch (Throwable ignored) {
        }
    }
}
