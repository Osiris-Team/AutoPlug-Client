package io.github.projectunified.mcserverupdater.updater;

import io.github.projectunified.mcserverupdater.UpdateBuilder;
import io.github.projectunified.mcserverupdater.util.Utils;
import io.github.projectunified.mcserverupdater.util.VersionQuery;
import io.github.projectunified.mcserverupdater.util.WebUtils;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.InputStream;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * NeoForge server installer, see {@link ForgeLikeUpdater} for how the server is generated.
 * <p>
 * NeoForge uses the {@code net.neoforged:forge} artifact for Minecraft 1.20.1 and the
 * {@code net.neoforged:neoforge} artifact for everything newer. The version of the latter
 * is based on the Minecraft version, e.g. 21.1.268 for Minecraft 1.21.1 and 26.3.0.119 for 26.3.
 */
public class NeoForgeUpdater extends ForgeLikeUpdater {
    private static final String VERSIONS_URL = "https://maven.neoforged.net/api/maven/versions/releases/net/neoforged/%s";
    private static final String MAVEN_URL = "https://maven.neoforged.net/releases/net/neoforged/%s/%s/%s-%s-installer.jar";
    private static final String NEOFORGE = "neoforge";
    private static final String FORGE = "forge";

    public NeoForgeUpdater(VersionQuery versionQuery) {
        this(versionQuery, resolve(versionQuery));
    }

    private NeoForgeUpdater(VersionQuery versionQuery, Installer installer) {
        super(versionQuery.updateBuilder, installer, NEOFORGE);
    }

    private static List<String> getVersions(UpdateBuilder updateBuilder, String artifact) {
        String url = String.format(VERSIONS_URL, artifact);
        updateBuilder.debug("Getting the " + artifact + " versions from " + url);
        URLConnection connection = WebUtils.openConnectionOrNull(url, updateBuilder);
        if (connection == null) {
            throw new IllegalStateException("Cannot get the NeoForge versions");
        }
        try (InputStream inputStream = connection.getInputStream()) {
            JSONArray jsonArray = new JSONObject(new JSONTokener(inputStream)).getJSONArray("versions");
            List<String> versions = new ArrayList<>();
            for (int i = 0; i < jsonArray.length(); i++) {
                String version = jsonArray.getString(i);
                // the neoforge artifact also has betas and snapshots of unreleased Minecraft versions
                if (NEOFORGE.equals(artifact) && (version.contains("-") || version.contains("+"))) {
                    continue;
                }
                versions.add(version);
            }
            return versions;
        } catch (Exception e) {
            updateBuilder.debugConsumer().consume("Failed to get the NeoForge versions", e);
            throw new IllegalStateException("Cannot get the NeoForge versions", e);
        }
    }

    private static String getMinecraftVersionPrefix(String minecraftVersion) {
        if (minecraftVersion.startsWith("1.")) {
            String[] split = minecraftVersion.split("\\.");
            // 1.21.1 -> 21.1, 1.21 -> 21.0
            String minor = split[1];
            String patch = split.length > 2 ? split[2] : "0";
            return minor + "." + patch + ".";
        }
        // 26.3 -> 26.3, 26.1.2 -> 26.1.2
        return minecraftVersion + ".";
    }

    private static Installer resolve(VersionQuery versionQuery) {
        UpdateBuilder updateBuilder = versionQuery.updateBuilder;
        String requested = versionQuery.isDefault ? null : versionQuery.version;
        List<String> neoforgeVersions = getVersions(updateBuilder, NEOFORGE);
        if (requested == null) {
            return createInstaller(NEOFORGE, getLatest(neoforgeVersions));
        }
        if (neoforgeVersions.contains(requested)) {
            return createInstaller(NEOFORGE, requested);
        }

        List<String> forgeVersions = getVersions(updateBuilder, FORGE);
        if (forgeVersions.contains(requested)) {
            return createInstaller(FORGE, requested);
        }

        // the requested version is a Minecraft version
        String neoforgePrefix = getMinecraftVersionPrefix(requested);
        String neoforgeVersion = getLatestWithPrefix(neoforgeVersions, neoforgePrefix);
        if (neoforgeVersion != null) {
            return createInstaller(NEOFORGE, neoforgeVersion);
        }
        String forgeVersion = getLatestWithPrefix(forgeVersions, requested + "-");
        if (forgeVersion != null) {
            return createInstaller(FORGE, forgeVersion);
        }
        throw new IllegalStateException("Cannot resolve the NeoForge version " + requested);
    }

    private static Installer createInstaller(String artifact, String version) {
        return new Installer(version, String.format(MAVEN_URL, artifact, version, artifact, version));
    }

    private static String getLatest(List<String> versions) {
        if (versions.isEmpty()) {
            return null;
        }
        return Collections.max(versions, Utils.getVersionComparator());
    }

    private static String getLatestWithPrefix(List<String> versions, String prefix) {
        List<String> candidates = new ArrayList<>();
        for (String version : versions) {
            if (version.startsWith(prefix)) {
                candidates.add(version);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        return prefix + Collections.max(
                Arrays.asList(candidates.stream().map(version -> version.substring(prefix.length())).toArray(String[]::new)),
                Utils.getVersionComparator()
        );
    }
}
