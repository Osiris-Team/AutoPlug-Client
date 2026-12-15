package com.osiris.autoplug.client.launcher;

import java.time.Instant;

/**
 * A verified Minecraft: Java Edition launch identity. Instances are only produced by
 * {@link MicrosoftAccountService} after Microsoft sign-in and a successful entitlement
 * (game ownership) check; there is intentionally no offline or local-username identity.
 * Credentials are deliberately excluded from diagnostic output.
 */
public final class MinecraftAccount {
    public final String username;
    public final String uuid;
    public final String accessToken;
    public final String refreshToken;
    public final String clientId;
    public final String xuid;
    public final Instant expiresAt;

    public MinecraftAccount(String username, String uuid, String accessToken, String refreshToken,
                            String clientId, String xuid, Instant expiresAt) {
        if (username == null || !username.matches("[A-Za-z0-9_]{1,16}"))
            throw new IllegalArgumentException("Minecraft names must contain 1-16 letters, digits or underscores.");
        if (uuid == null || !uuid.replace("-", "").matches("[a-fA-F0-9]{32}"))
            throw new IllegalArgumentException("Invalid Minecraft account UUID.");
        if (accessToken == null || accessToken.isEmpty())
            throw new IllegalArgumentException("A Microsoft account requires a Minecraft access token.");
        this.username = username;
        this.uuid = uuid.replace("-", "");
        this.accessToken = accessToken;
        this.refreshToken = refreshToken == null ? "" : refreshToken;
        this.clientId = clientId == null ? "" : clientId;
        this.xuid = xuid == null ? "" : xuid;
        this.expiresAt = expiresAt == null ? Instant.EPOCH : expiresAt;
    }

    public boolean needsRefresh() { return expiresAt.isBefore(Instant.now().plusSeconds(60)); }
    public String getUsername() { return username; }
    public String getUuid() { return uuid; }
    @Override public String toString() { return username + " (Microsoft)"; }
}
