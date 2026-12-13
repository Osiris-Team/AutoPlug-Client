package io.github.projectunified.mcserverupdater.updater;

import io.github.projectunified.mcserverupdater.UpdateBuilder;
import io.github.projectunified.mcserverupdater.util.Utils;
import io.github.projectunified.mcserverupdater.util.VersionQuery;
import io.github.projectunified.mcserverupdater.util.WebUtils;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Forge server installer, see {@link ForgeLikeUpdater} for how the server is generated.
 */
public class ForgeUpdater extends ForgeLikeUpdater {
    private static final String PROMOTIONS_URL = "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json";
    private static final String MAVEN_URL = "https://maven.minecraftforge.net/net/minecraftforge/forge/%1$s/forge-%1$s-installer.jar";

    public ForgeUpdater(VersionQuery versionQuery) {
        this(versionQuery, resolve(versionQuery));
    }

    private ForgeUpdater(VersionQuery versionQuery, Installer installer) {
        super(versionQuery.updateBuilder, installer, "forge");
    }

    private static JSONObject getPromotions(UpdateBuilder updateBuilder) {
        URLConnection connection = WebUtils.openConnectionOrNull(PROMOTIONS_URL, updateBuilder);
        if (connection == null) {
            throw new IllegalStateException("Cannot get the Forge promotions");
        }
        try (InputStream inputStream = connection.getInputStream()) {
            return new JSONObject(new JSONTokener(inputStream)).getJSONObject("promos");
        } catch (Exception e) {
            updateBuilder.debugConsumer().consume("Failed to get the Forge promotions", e);
            throw new IllegalStateException("Cannot get the Forge promotions", e);
        }
    }

    private static String getLatestMinecraftVersion(JSONObject promos) {
        List<String> versions = new ArrayList<>();
        for (String key : promos.keySet()) {
            int index = key.lastIndexOf('-');
            if (index > 0) {
                versions.add(key.substring(0, index));
            }
        }
        if (versions.isEmpty()) {
            return null;
        }
        return Collections.max(versions, Utils.getVersionComparator());
    }

    private static String getPromotedForgeVersion(JSONObject promos, String minecraftVersion, String type) {
        String version = promos.optString(minecraftVersion + "-" + type);
        if (version.isEmpty()) {
            version = promos.optString(minecraftVersion + "-latest");
        }
        if (version.isEmpty()) {
            version = promos.optString(minecraftVersion + "-recommended");
        }
        return version.isEmpty() ? null : version;
    }

    private static Installer resolve(VersionQuery versionQuery) {
        UpdateBuilder updateBuilder = versionQuery.updateBuilder;
        String minecraftVersion;
        String forgeVersion;
        if (versionQuery.isDefault) {
            JSONObject promos = getPromotions(updateBuilder);
            minecraftVersion = getLatestMinecraftVersion(promos);
            forgeVersion = getPromotedForgeVersion(promos, minecraftVersion, "latest");
        } else {
            String version = versionQuery.version;
            int index = version.lastIndexOf('-');
            if (index > 0) {
                // full version, e.g. 1.20.1-47.4.29 or 1.20.1-latest
                minecraftVersion = version.substring(0, index);
                String forge = version.substring(index + 1);
                if ("latest".equalsIgnoreCase(forge) || "recommended".equalsIgnoreCase(forge)) {
                    forgeVersion = getPromotedForgeVersion(getPromotions(updateBuilder), minecraftVersion, forge);
                } else {
                    forgeVersion = forge;
                }
            } else {
                // minecraft version only, e.g. 1.20.1
                minecraftVersion = version;
                forgeVersion = getPromotedForgeVersion(getPromotions(updateBuilder), minecraftVersion, "latest");
            }
        }
        if (minecraftVersion == null || forgeVersion == null) {
            throw new IllegalStateException("Cannot resolve the Forge version " + versionQuery.version);
        }

        // Forge changed the version qualifier of the maven artifact a few times, e.g. 1.20.1-47.4.29,
        // 1.7.10-10.13.4.1614-1.7.10, 1.9-12.16.1.1938-1.9.0 and 1.7.2-10.12.2.1161-mc172
        String base = minecraftVersion + "-" + forgeVersion;
        String[] candidates = {base, base + "-" + minecraftVersion, base + "-" + minecraftVersion + ".0", base + "-mc172"};
        for (String candidate : candidates) {
            if (isInstallerAvailable(updateBuilder, candidate)) {
                return new Installer(candidate, String.format(MAVEN_URL, candidate));
            }
        }
        throw new IllegalStateException("No installer for Minecraft " + minecraftVersion + " Forge " + forgeVersion);
    }

    private static boolean isInstallerAvailable(UpdateBuilder updateBuilder, String version) {
        String url = String.format(MAVEN_URL, version);
        try {
            HttpURLConnection connection = (HttpURLConnection) WebUtils.openConnection(url, updateBuilder);
            connection.setRequestMethod("HEAD");
            boolean available = connection.getResponseCode() == HttpURLConnection.HTTP_OK;
            connection.disconnect();
            return available;
        } catch (Exception e) {
            updateBuilder.debugConsumer().consume("Failed to check " + url, e);
            return false;
        }
    }
}
