package io.github.projectunified.mcserverupdater.updater;

import io.github.projectunified.mcserverupdater.api.GithubReleaseUpdater;
import io.github.projectunified.mcserverupdater.util.VersionQuery;
import org.json.JSONObject;

import java.util.regex.Pattern;

/**
 * Auto-updater for PocketMine-MP server builds from GitHub releases (pmmp/PocketMine-MP).
 */
public class PocketMineUpdater extends GithubReleaseUpdater {
    public PocketMineUpdater(VersionQuery versionQuery) {
        super(versionQuery, "pmmp/PocketMine-MP");
    }

    @Override
    public Pattern getArtifactPattern() {
        return Pattern.compile("PocketMine-MP\\.phar");
    }

    @Override
    public String getDefaultVersion() {
        return "latest";
    }

    @Override
    public JSONObject getReleaseObject() {
        if ("latest".equalsIgnoreCase(version)) {
            return getLatestRelease();
        }
        return getReleaseByTagMatch(tag -> tag.equals(version) || tag.equals("v" + version));
    }
}
