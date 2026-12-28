/*
 * Copyright (c) 2021-2023 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.plugins;

import com.osiris.autoplug.client.tasks.updater.search.SearchResult;
import com.osiris.autoplug.client.utils.GD;
import com.osiris.autoplug.client.utils.StringComparator;
import com.osiris.autoplug.client.launcher.DownloadProgress;
import com.osiris.betterthread.BThread;
import com.osiris.betterthread.BThreadManager;
import com.osiris.jlib.UtilsFiles;
import com.osiris.jlib.logger.AL;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.io.FileUtils;
import org.rauschig.jarchivelib.ArchiveFormat;
import org.rauschig.jarchivelib.Archiver;
import org.rauschig.jarchivelib.ArchiverFactory;
import org.rauschig.jarchivelib.CompressionType;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;


public class TaskPluginDownload extends BThread {
    private final String plName;
    private final String plLatestVersion;
    private final String url;
    private final boolean ignoreContentType;
    private final String profile;
    private final File finalDest;
    private final File deleteDest;
    private final boolean isPremium;
    public MinecraftPlugin plugin;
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

    public TaskPluginDownload(String name, BThreadManager manager,
                              String plName, String plLatestVersion,
                              String url, String profile, File finalDest) {
        this(name, manager, plName, plLatestVersion, url, false, profile, finalDest, null);
    }

    public TaskPluginDownload(String name, BThreadManager manager,
                              String plName, String plLatestVersion,
                              String url, boolean ignoreContentType,
                              String profile, File finalDest) {
        this(name, manager, plName, plLatestVersion, url, ignoreContentType, profile, finalDest, null);
    }

    /**
     * Performs a plugin installation/download according to the users profile.
     *
     * @param name              this processes name.
     * @param manager           the parent process manager.
     * @param plName            plugin name.
     * @param plLatestVersion   plugins latest version.
     * @param url               the download-url.
     * @param ignoreContentType should the HTTP contenttype headers be ignored?
     * @param profile           the users plugin updater profile. NOTIFY, MANUAL or AUTOMATIC.
     * @param finalDest         the final download destination.
     * @param deleteDest        the file that should be deleted on a successful download. If null nothing gets deleted.
     */
    public TaskPluginDownload(String name, BThreadManager manager,
                              String plName, String plLatestVersion,
                              String url, boolean ignoreContentType, String profile,
                              File finalDest, File deleteDest) {
        this(name, manager, plName, plLatestVersion, url, ignoreContentType, profile, finalDest, deleteDest, false);
    }

    public TaskPluginDownload(String name, BThreadManager manager,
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
            String oldVer = plugin != null ? plugin.getVersion() : null;
            synchronized (snapshotManager) {
                snapshotManager.captureBeforeReplace(snapshotManifest, "PLUGIN", plName, oldVer, plLatestVersion, deleteDest, finalDest);
            }
        }
        AL.debug(this.getClass(), "Installing plugin into " + finalDest.getAbsolutePath());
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
                            && !body.contentType().subtype().equals("zip") // Zip/Tar support
                            && !body.contentType().subtype().equals("x-gtar") // Zip/Tar support
                            && !body.contentType().subtype().equals("octet-stream")
            ))
                throw new Exception("Download of '" + dest.getName() + "' failed because of invalid sub-content type: " + body.contentType().subtype());
            // Zip/Tar support (issues #157, #258)
            boolean isZip = false, isTar = false;
            String subtype = body.contentType().subtype().toLowerCase(java.util.Locale.ROOT);
            String lowerUrl = currentSource.toLowerCase(java.util.Locale.ROOT);
            String resultTypeHint = (searchResult != null && searchResult.downloadType != null)
                    ? searchResult.downloadType.toLowerCase(java.util.Locale.ROOT) : "";
            if (subtype.equals("zip") || subtype.equals("x-zip-compressed")
                    || resultTypeHint.equals(".zip") || lowerUrl.endsWith(".zip")) {
                isZip = true;
                dest = new File(dir + "/" + plName + "-[" + plLatestVersion + "].zip");
                AL.debug(this.getClass(), "Downloading " + dest.getName() + " to '" + dest.getAbsolutePath() + "' from '" + currentSource + "'");
                if (dest.exists()) dest.delete();
                dest.createNewFile();
            } else if (subtype.equals("x-gtar") || subtype.equals("gzip") || subtype.equals("x-gzip")
                    || resultTypeHint.equals(".gz") || lowerUrl.endsWith(".tar.gz") || lowerUrl.endsWith(".tgz")) {
                isTar = true;
                dest = new File(dir + "/" + plName + "-[" + plLatestVersion + "].tar.gz");
                AL.debug(this.getClass(), "Downloading " + dest.getName() + " to '" + dest.getAbsolutePath() + "' from '" + currentSource + "'");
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

            // Zip/Tar support
            if (isTar || isZip) {
                setStatus("Unpacking " + fileName + "...");
                String preferredHint = (plugin != null && plugin.getGithubAssetName() != null && !plugin.getGithubAssetName().isEmpty())
                        ? plugin.getGithubAssetName() : this.plName;
                File folder = new File(dir + "/" + plName + "-[" + plLatestVersion + "]");
                dest = extractBestJarFromArchive(dest, folder, isTar, preferredHint);
                setStatus("Downloaded, unpacked " + fileName + " (" + downloadedFileSize / 1024 + "kb/" + Math.max(1, completeFileSize) / 1024 + "kb)" +
                        " and selected " + dest.getName());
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

    public boolean isDownloadSuccessful() {
        return isDownloadSuccessful;
    }

    public boolean isInstallSuccessful() {
        return isInstallSuccessful;
    }

    /**
     * Extracts a ZIP or TAR.GZ archive into {@code extractDir} and returns the JAR file
     * whose name best matches {@code preferredName} (issues #157, #258).
     */
    public static File extractBestJarFromArchive(File archiveFile, File extractDir, boolean isTar, String preferredName) throws Exception {
        if (extractDir.exists()) new UtilsFiles().forceDeleteDirectory(extractDir);
        extractDir.mkdirs();
        java.nio.file.Path baseDirPath = extractDir.toPath().toAbsolutePath().normalize();
        if (isTar) {
            Archiver archiver = ArchiverFactory.createArchiver(ArchiveFormat.TAR, CompressionType.GZIP);
            archiver.extract(archiveFile, extractDir);
        } else {
            // Safe ZIP extraction with Zip Slip path-traversal protection
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(archiveFile)) {
                java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    java.util.zip.ZipEntry entry = entries.nextElement();
                    java.nio.file.Path resolved = baseDirPath.resolve(entry.getName()).normalize();
                    if (!resolved.startsWith(baseDirPath)) {
                        throw new SecurityException("Blocked Zip Slip path traversal entry: " + entry.getName());
                    }
                    if (entry.isDirectory()) {
                        java.nio.file.Files.createDirectories(resolved);
                    } else {
                        if (resolved.getParent() != null) java.nio.file.Files.createDirectories(resolved.getParent());
                        try (java.io.InputStream in = zip.getInputStream(entry)) {
                            java.nio.file.Files.copy(in, resolved, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                }
            }
        }

        java.util.List<File> jarFiles = new java.util.ArrayList<>();
        collectJarFiles(extractDir, jarFiles);
        if (jarFiles.isEmpty()) {
            throw new Exception("Archive '" + archiveFile.getName() + "' did not contain any .jar files!");
        }
        if (jarFiles.size() == 1) return jarFiles.get(0);

        String cleanTarget = (preferredName == null ? "" : preferredName)
                .replaceAll("[\\-\\+\\_\\/\\\\]", "").replace(" ", "").toLowerCase(java.util.Locale.ROOT);
        File best = jarFiles.get(0);
        double bestScore = -1.0;
        for (File candidate : jarFiles) {
            String raw = candidate.getName().toLowerCase(java.util.Locale.ROOT);
            // Skip sources/javadoc jars if regular jars exist
            if (raw.endsWith("-sources.jar") || raw.endsWith("-javadoc.jar")) continue;
            String name = raw.replaceAll("[0-9]", "");
            if (name.contains(".")) name = name.substring(0, name.lastIndexOf("."));
            name = name.replaceAll("[\\-\\+\\_]", "").replace(" ", "");
            double score = StringComparator.similarity(cleanTarget, name);
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    private static void collectJarFiles(File dir, java.util.List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) {
                collectJarFiles(f, out);
            } else if (f.isFile() && f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
                out.add(f);
            }
        }
    }
}
