/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.net.URLEncoder;
import java.util.Locale;

/**
 * Fetches dev/branch builds from GitHub Actions workflow artifacts (issue #258).
 * Note: Downloading GitHub Actions artifacts requires a GitHub Personal Access Token configured in
 * {@code updater.yml -> github-token} (or {@code GITHUB_TOKEN} environment variable).
 */
public class GithubActionsSearch {
    private final String apiBaseUrl;
    private final String tokenOverride;

    public GithubActionsSearch() {
        this("https://api.github.com", null);
    }

    public GithubActionsSearch(String apiBaseUrl, String tokenOverride) {
        this.apiBaseUrl = apiBaseUrl.endsWith("/") ? apiBaseUrl.substring(0, apiBaseUrl.length() - 1) : apiBaseUrl;
        this.tokenOverride = tokenOverride;
    }

    /**
     * Searches GitHub Actions for the latest successful workflow run's matching artifact.
     *
     * @param repoName          {@code owner/repo}
     * @param workflowNameOrId  optional workflow filename/id (e.g. {@code build.yml}) to disambiguate multiple workflows
     * @param branch            optional branch filter (e.g. {@code main} or {@code master})
     * @param artifactName      optional substring match for artifact name
     * @param currentArtifactId last installed artifact ID (0 if never installed)
     */
    public SearchResult search(String repoName, String workflowNameOrId, String branch,
                               String artifactName, long currentArtifactId) {
        Exception exception = null;
        SearchResult.Type resultType = SearchResult.Type.UP_TO_DATE;
        String latestVersion = null;
        String downloadUrl = null;
        String fileName = null;
        long latestArtifactId = 0;

        try {
            if (repoName == null || !repoName.contains("/")) {
                throw new IllegalArgumentException("GitHub Actions repo-name must be in format <owner>/<repo>");
            }
            String token = tokenOverride != null ? tokenOverride : GithubSearch.resolveGithubToken();
            if (token == null || token.trim().isEmpty()) {
                throw new Exception("GitHub Actions artifact downloads require a GitHub token. Set 'github-token' in /autoplug/updater.yml (or GITHUB_TOKEN env var).");
            }

            StringBuilder runsUrl = new StringBuilder(apiBaseUrl).append("/repos/").append(repoName.trim());
            if (workflowNameOrId != null && !workflowNameOrId.trim().isEmpty()) {
                runsUrl.append("/actions/workflows/")
                        .append(URLEncoder.encode(workflowNameOrId.trim(), "UTF-8"))
                        .append("/runs");
            } else {
                runsUrl.append("/actions/runs");
            }
            runsUrl.append("?status=success&per_page=10");
            if (branch != null && !branch.trim().isEmpty()) {
                runsUrl.append("&branch=").append(URLEncoder.encode(branch.trim(), "UTF-8"));
            }

            JsonObject runsResponse = GithubSearch.getGithubJson(runsUrl.toString(), token).getAsJsonObject();
            JsonArray runs = runsResponse.has("workflow_runs") && runsResponse.get("workflow_runs").isJsonArray()
                    ? runsResponse.getAsJsonArray("workflow_runs")
                    : new JsonArray();

            JsonObject matchedArtifact = null;
            for (JsonElement runEl : runs) {
                JsonObject run = runEl.getAsJsonObject();
                long runId = run.get("id").getAsLong();
                String artifactsUrl = apiBaseUrl + "/repos/" + repoName.trim() + "/actions/runs/" + runId + "/artifacts";
                JsonObject artResponse = GithubSearch.getGithubJson(artifactsUrl, token).getAsJsonObject();
                JsonArray artifacts = artResponse.has("artifacts") && artResponse.get("artifacts").isJsonArray()
                        ? artResponse.getAsJsonArray("artifacts")
                        : new JsonArray();
                matchedArtifact = pickMatchingArtifact(artifacts, artifactName);
                if (matchedArtifact != null) break;
            }

            if (matchedArtifact == null) {
                throw new Exception("No non-expired GitHub Actions artifact matching '" + artifactName + "' found in " + repoName);
            }

            latestArtifactId = matchedArtifact.get("id").getAsLong();
            latestVersion = String.valueOf(latestArtifactId);
            fileName = matchedArtifact.get("name").getAsString() + ".zip";
            downloadUrl = matchedArtifact.get("archive_download_url").getAsString();

            if (latestArtifactId > currentArtifactId) {
                resultType = SearchResult.Type.UPDATE_AVAILABLE;
            }
        } catch (Exception e) {
            exception = e;
            resultType = SearchResult.Type.API_ERROR;
        }

        SearchResult rs = new SearchResult(null, resultType, latestVersion, downloadUrl, ".zip", null, null, false);
        rs.setException(exception);
        rs.fileName = fileName;
        rs.githubActionsArtifactId = latestArtifactId;
        return rs;
    }

    private static JsonObject pickMatchingArtifact(JsonArray artifacts, String artifactName) {
        JsonObject fallback = null;
        String lowerQuery = artifactName == null ? "" : artifactName.trim().toLowerCase(Locale.ROOT);
        for (JsonElement el : artifacts) {
            JsonObject art = el.getAsJsonObject();
            if (art.has("expired") && art.get("expired").getAsBoolean()) continue;
            String name = art.get("name").getAsString();
            if (lowerQuery.isEmpty()) return art;
            if (name.contains(artifactName.trim())) return art;
            if (fallback == null && name.toLowerCase(Locale.ROOT).contains(lowerQuery)) fallback = art;
        }
        return fallback;
    }
}
