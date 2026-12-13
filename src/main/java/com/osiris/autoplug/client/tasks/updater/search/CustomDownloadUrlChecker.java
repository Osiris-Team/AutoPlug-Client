/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.tasks.updater.search;

import com.osiris.autoplug.client.utils.UtilsURL;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;

/**
 * Checks a static custom-download-url for updates by downloading the remote artifact and comparing
 * its SHA-256 hash against the currently installed file (issue #227).
 */
public class CustomDownloadUrlChecker {

    public SearchResult check(String downloadUrl, File installedFile, String currentVersion) {
        Exception exception = null;
        SearchResult.Type type = SearchResult.Type.UP_TO_DATE;
        String cleanedUrl = new UtilsURL().clean(downloadUrl);
        String latestVersion = currentVersion != null && !currentVersion.isEmpty() ? currentVersion : "custom";
        String downloadType = ".jar";
        try {
            if (cleanedUrl == null || cleanedUrl.trim().isEmpty()) {
                throw new IllegalArgumentException("custom-download-url is empty");
            }
            Request request = new Request.Builder()
                    .url(cleanedUrl)
                    .header("User-Agent", "AutoPlug-Client - https://autoplug.one")
                    .build();
            String remoteHash;
            try (Response response = new OkHttpClient().newCall(request).execute()) {
                if (response.code() != 200) {
                    throw new Exception("custom-download-url returned HTTP " + response.code() + " (" + response.message() + ")");
                }
                ResponseBody body = response.body();
                if (body == null) {
                    throw new Exception("custom-download-url returned an empty body");
                }
                if (body.contentType() != null) {
                    String sub = body.contentType().subtype().toLowerCase(java.util.Locale.ROOT);
                    if (sub.equals("zip") || sub.equals("x-zip-compressed")) downloadType = ".zip";
                }
                remoteHash = sha256(body.byteStream());
            }

            String localHash = (installedFile != null && installedFile.isFile())
                    ? sha256File(installedFile)
                    : null;

            if (localHash == null || !localHash.equalsIgnoreCase(remoteHash)) {
                type = SearchResult.Type.UPDATE_AVAILABLE;
                latestVersion = remoteHash.substring(0, 8);
            }
        } catch (Exception e) {
            exception = e;
            type = SearchResult.Type.API_ERROR;
        }
        SearchResult result = new SearchResult(null, type, latestVersion, cleanedUrl, downloadType, null, null, false);
        result.setException(exception);
        return result;
    }

    public static String sha256File(File file) throws Exception {
        try (InputStream in = Files.newInputStream(file.toPath())) {
            return sha256(in);
        }
    }

    public static String sha256(InputStream in) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        int read;
        while ((read = in.read(buf)) != -1) {
            digest.update(buf, 0, read);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : digest.digest()) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }
}
