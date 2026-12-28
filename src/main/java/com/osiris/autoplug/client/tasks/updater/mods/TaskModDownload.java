/*
 * Copyright (c) 2021-2023 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.mods;

import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.launcher.DownloadProgress;
import com.osiris.betterthread.BThread;
import com.osiris.betterthread.BThreadManager;
import com.osiris.jlib.logger.AL;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.io.FileUtils;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;


public class TaskModDownload extends BThread implements ModDownloadTask {
    private final String plName;
    private final String plLatestVersion;
    private final String url;
    private final boolean ignoreContentType;
    private final String profile;
    private final File finalDest;
    private final File deleteDest;
    private final boolean isPremium;
    public MinecraftMod mod;
    public SearchResult searchResult;
    /** When true, stops after download + supply-chain verification so StagingManager can test before production install. */
    public boolean deferInstallForStaging;
    /** Optional delta-snapshot manager/manifest for atomic pre-update rollback capture. */
    public com.osiris.autoplug.client.safety.UpdateSnapshotManager snapshotManager;
    public com.osiris.autoplug.client.safety.UpdateSnapshotManager.SnapshotManifest snapshotManifest;
    public boolean isBlockedBySecurity;
    public String securityBlockReason;
    private File dest;
    private boolean isDownloadSuccessful;
    private boolean isInstallSuccessful;

    public TaskModDownload(String name, BThreadManager manager,
                           String plName, String plLatestVersion,
                           String url, String profile, File finalDest) {
        this(name, manager, plName, plLatestVersion, url, false, profile, finalDest, null);
    }

    public TaskModDownload(String name, BThreadManager manager,
                           String plName, String plLatestVersion,
                           String url, boolean ignoreContentType,
                           String profile, File finalDest) {
        this(name, manager, plName, plLatestVersion, url, ignoreContentType, profile, finalDest, null);
    }

    /**
     * Performs a mod installation/download according to the users profile.
     *
     * @param name              this processes name.
     * @param manager           the parent process manager.
     * @param plName            mod name.
     * @param plLatestVersion   mods latest version.
     * @param url               the download-url.
     * @param ignoreContentType should the HTTP contenttype headers be ignored?
     * @param profile           the users mod updater profile. NOTIFY, MANUAL or AUTOMATIC.
     * @param finalDest         the final download destination.
     * @param deleteDest        the file that should be deleted on a successful download. If null nothing gets deleted.
     */
    public TaskModDownload(String name, BThreadManager manager,
                           String plName, String plLatestVersion,
                           String url, boolean ignoreContentType, String profile,
                           File finalDest, File deleteDest) {
        this(name, manager, plName, plLatestVersion, url, ignoreContentType, profile, finalDest, deleteDest, false);
    }

    public TaskModDownload(String name, BThreadManager manager,
                           String plName, String plLatestVersion,
                           String url, boolean ignoreContentType, String profile,
                           File finalDest, File deleteDest,
                           boolean isPremium) {
        super(name, manager);
        this.plName = plName;
        this.plLatestVersion = plLatestVersion;
        this.url = url;
        this.profile = profile;
        this.finalDest = finalDest;
        this.deleteDest = deleteDest;
        this.ignoreContentType = ignoreContentType;
        this.isPremium = isPremium;
    }

    @Override
    public void runAtStart() throws Exception {
        super.runAtStart();

        if (profile.equals("NOTIFY")) {
            setStatus("Your profile doesn't allow downloads! Profile: " + profile);
            finish(false);
        } else if (profile.equals("MANUAL")) {
            download();
            com.osiris.autoplug.client.safety.SupplyChainSecurityGate.GateResult sec =
                    com.osiris.autoplug.client.safety.SupplyChainSecurityGate.inspectFromConfig(dest, plName, searchResult);
            if (!sec.allowed) {
                isBlockedBySecurity = true;
                securityBlockReason = sec.summary;
                addWarning(sec.summary);
                setStatus("Blocked manual download for " + plName + " (quarantined by security gate).");
                finish(false);
                return;
            }
            isDownloadSuccessful = true;
        } else {
            download();
            isDownloadSuccessful = true;
            com.osiris.autoplug.client.safety.SupplyChainSecurityGate.GateResult sec =
                    com.osiris.autoplug.client.safety.SupplyChainSecurityGate.inspectFromConfig(dest, plName, searchResult);
            if (!sec.allowed) {
                isBlockedBySecurity = true;
                securityBlockReason = sec.summary;
                addWarning(sec.summary);
                setStatus("Blocked update for " + plName + " (quarantined by security gate).");
                finish(false);
                return;
            }
            if (deferInstallForStaging) {
                setStatus("Downloaded & verified " + plName + " for staging test.");
                return;
            }
            installStagedFile();
        }
    }

    /**
     * Captures an optional pre-update delta snapshot and atomically installs {@code dest} into {@code finalDest}.
     */
    public void installStagedFile() throws Exception {
        if (snapshotManager != null && snapshotManifest != null) {
            String oldVer = mod != null ? mod.getVersion() : null;
            synchronized (snapshotManager) {
                snapshotManager.captureBeforeReplace(snapshotManifest, "MOD", plName, oldVer, plLatestVersion, deleteDest, finalDest);
            }
        }
        AL.debug(this.getClass(), "Installing mod into " + finalDest.getAbsolutePath());
        if (finalDest.exists()) finalDest.delete();
        finalDest.createNewFile();
        if (deleteDest != null && deleteDest.exists()) deleteDest.delete();
        FileUtils.copyFile(dest, finalDest);
        isInstallSuccessful = true;
        setStatus("Installed update for " + plName + " successfully!");
    }

    public void download() throws Exception {
        GD.WORKING_DIR = new File(System.getProperty("user.dir"));
        File dir = new File(GD.WORKING_DIR + "/autoplug/downloads");
        if (!dir.exists()) dir.mkdirs();

        dest = new File(dir + "/" + plName + "-[" + plLatestVersion + "].jar");
        final String source = DownloadProgress.sourceUrl(url);
        AL.debug(this.getClass(), "Downloading " + dest.getName() + " to '" + dest.getAbsolutePath() + "' from '" + source + "'");
        if (dest.exists()) dest.delete();
        dest.createNewFile();

        final String fileName = dest.getName();
        setStatus("Downloading " + fileName + " from " + source);

        Request.Builder requestBuilder = new Request.Builder().url(url)
                .header("User-Agent", "AutoPlug-Client - https://autoplug.one");
        if (com.osiris.autoplug.client.tasks.updater.search.GithubSearch.isTrustedGithubHost(url)) {
            String token = com.osiris.autoplug.client.tasks.updater.search.GithubSearch.resolveGithubToken();
            if (token != null && !token.isEmpty()) {
                requestBuilder.header("Authorization", "Bearer " + token);
            }
        }
        Request request = requestBuilder.build();

        try (DownloadProgress.Transfer transfer = DownloadProgress.begin("Downloading " + fileName, url);
             Response response = new OkHttpClient().newCall(request).execute()) {
            transfer.redirect(response.request().url().toString());
            final String currentSource = DownloadProgress.sourceUrl(response.request().url().toString());
            if (response.code() != 200)
                throw new Exception("Download error for " + plName + " code: " + response.code() + " message: " + response.message() + " url: " + currentSource);

            ResponseBody body = response.body();
            if (body == null)
                throw new Exception("Download of '" + dest.getName() + "' failed because of null response body!");
            else if (body.contentType() == null)
                throw new Exception("Download of '" + dest.getName() + "' failed because of null content type!");
            else if (!body.contentType().type().equals("application"))
                throw new Exception("Download of '" + dest.getName() + "' failed because of invalid content type: " + body.contentType().type());
            else if (!ignoreContentType && (
                    !body.contentType().subtype().equals("java-archive")
                            && !body.contentType().subtype().equals("jar")
                            && !body.contentType().subtype().equals("zip")
                            && !body.contentType().subtype().equals("x-gtar")
                            && !body.contentType().subtype().equals("octet-stream")
            ))
                throw new Exception("Download of '" + dest.getName() + "' failed because of invalid sub-content type: " + body.contentType().subtype());

            boolean isZip = false, isTar = false;
            String subtype = body.contentType().subtype().toLowerCase(java.util.Locale.ROOT);
            String lowerUrl = currentSource.toLowerCase(java.util.Locale.ROOT);
            String resultTypeHint = (searchResult != null && searchResult.downloadType != null)
                    ? searchResult.downloadType.toLowerCase(java.util.Locale.ROOT) : "";
            if (subtype.equals("zip") || subtype.equals("x-zip-compressed")
                    || resultTypeHint.equals(".zip") || lowerUrl.endsWith(".zip")) {
                isZip = true;
                dest = new File(dir + "/" + plName + "-[" + plLatestVersion + "].zip");
                if (dest.exists()) dest.delete();
                dest.createNewFile();
            } else if (subtype.equals("x-gtar") || subtype.equals("gzip") || subtype.equals("x-gzip")
                    || resultTypeHint.equals(".gz") || lowerUrl.endsWith(".tar.gz") || lowerUrl.endsWith(".tgz")) {
                isTar = true;
                dest = new File(dir + "/" + plName + "-[" + plLatestVersion + "].tar.gz");
                if (dest.exists()) dest.delete();
                dest.createNewFile();
            }

            long completeFileSize = body.contentLength();
            setMax(Math.max(1, completeFileSize));

            long downloadedFileSize = 0;
            try (BufferedInputStream in = new BufferedInputStream(body.byteStream());
                 BufferedOutputStream bout = new BufferedOutputStream(new FileOutputStream(dest), 1024)) {
                byte[] data = new byte[1024];
                int x;
                while ((x = in.read(data)) != -1) {
                    if (Thread.currentThread().isInterrupted())
                        throw new java.io.InterruptedIOException("Download interrupted");
                    downloadedFileSize += x;
                    setStatus("Downloading " + fileName + " from " + currentSource
                            + " (" + downloadedFileSize + "/" + (completeFileSize < 0 ? "?" : completeFileSize) + " bytes)");
                    if (completeFileSize > 0) setNow(downloadedFileSize);
                    transfer.update(downloadedFileSize, completeFileSize);
                    bout.write(data, 0, x);
                }
            }

            setStatus("Downloaded " + fileName + " (" + downloadedFileSize + " bytes) from " + currentSource);
            transfer.complete(downloadedFileSize, completeFileSize);

            if (isTar || isZip) {
                setStatus("Unpacking " + fileName + "...");
                String preferredHint = (mod != null && mod.githubAssetName != null && !mod.githubAssetName.isEmpty())
                        ? mod.githubAssetName : this.plName;
                File folder = new File(dir + "/" + plName + "-[" + plLatestVersion + "]");
                dest = com.osiris.autoplug.client.tasks.updater.plugins.TaskPluginDownload
                        .extractBestJarFromArchive(dest, folder, isTar, preferredHint);
                setStatus("Downloaded, unpacked " + fileName + " and selected " + dest.getName());
            }
        }
    }

    public String getPlName() {
        return plName;
    }

    public String getPlLatestVersion() {
        return plLatestVersion;
    }

    public String getUrl() {
        return url;
    }

    public String getProfile() {
        return profile;
    }

    public File getFinalDest() {
        return finalDest;
    }

    public File getDeleteDest() {
        return deleteDest;
    }

    public File getDownloadDest() {
        return dest;
    }

    public SearchResult getSearchResult() {
        return searchResult;
    }

    public boolean isDownloadSuccessful() {
        return isDownloadSuccessful;
    }

    public boolean isInstallSuccessful() {
        return isInstallSuccessful;
    }
}
