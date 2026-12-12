package com.osiris.autoplug.client.ui;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight, off-EDT Minecraft player head avatar cache.
 * Renders a crisp deterministic Steve/monogram avatar immediately with zero UI blocking,
 * and lazily upgrades Microsoft accounts to their live 3D/2D Minecraft skin head from mc-heads.net.
 */
final class PlayerAvatarCache {
    private static final long CACHE_TTL_MS = 24L * 60 * 60 * 1000;
    private static final Map<String, BufferedImage> IMAGE_CACHE = new ConcurrentHashMap<>();
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();
    private static final ExecutorService FETCHER = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "AutoPlug-Avatar");
        t.setDaemon(true);
        return t;
    });

    private PlayerAvatarCache() {}

    /**
     * Returns an icon immediately (cached skin head or deterministic monogram head).
     * When {@code allowNetwork} is true and the account has a real Microsoft UUID, triggers
     * an async background fetch and invokes {@code onReady} on the Swing EDT once loaded.
     */
    static Icon iconFor(String username, String uuid, boolean offline, int size, Path cacheRoot,
                        boolean allowNetwork, Runnable onReady) {
        String cleanUuid = uuid == null ? "" : uuid.replace("-", "").trim();
        if (!offline && cleanUuid.matches("[a-fA-F0-9]{32}")) {
            BufferedImage cached = IMAGE_CACHE.get(cleanUuid);
            if (cached != null) return new ImageIcon(renderRoundedHead(cached, size));
            if (allowNetwork && !GraphicsEnvironment.isHeadless() && IN_FLIGHT.add(cleanUuid)) {
                FETCHER.submit(() -> {
                    try {
                        BufferedImage img = loadOrFetch(cleanUuid, cacheRoot);
                        if (img != null) {
                            IMAGE_CACHE.put(cleanUuid, img);
                            if (onReady != null) SwingUtilities.invokeLater(onReady);
                        }
                    } finally {
                        IN_FLIGHT.remove(cleanUuid);
                    }
                });
            }
        }
        return new ImageIcon(renderFallbackAvatar(username, cleanUuid, offline, size));
    }

    static BufferedImage renderFallbackAvatar(String username, String uuid, boolean offline, int size) {
        int s = Math.max(16, size);
        BufferedImage img = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        int hash = Math.abs((uuid != null && !uuid.isEmpty() ? uuid : (username == null ? "?" : username)).hashCode());
        Color bg = offline
                ? new Color(0x4E5766)
                : Color.getHSBColor((hash % 360) / 360f, 0.52f, 0.62f);
        float arc = Math.max(4f, s * 0.24f);
        g.setClip(new RoundRectangle2D.Float(0, 0, s, s, arc, arc));
        g.setColor(bg);
        g.fillRect(0, 0, s, s);

        // Subtle pixel-block highlight at top mimicking Minecraft head proportions
        g.setColor(new Color(255, 255, 255, 28));
        g.fillRect(0, 0, s, Math.max(3, s / 4));

        // Monogram
        String letter = (username == null || username.trim().isEmpty())
                ? "?"
                : username.trim().substring(0, 1).toUpperCase();
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(10, (int) (s * 0.52))));
        FontMetrics fm = g.getFontMetrics();
        int tx = (s - fm.stringWidth(letter)) / 2;
        int ty = (s - fm.getHeight()) / 2 + fm.getAscent();
        g.setColor(Color.WHITE);
        g.drawString(letter, tx, ty);
        g.dispose();
        return img;
    }

    static BufferedImage renderRoundedHead(BufferedImage source, int size) {
        int s = Math.max(16, size);
        BufferedImage out = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        float arc = Math.max(4f, s * 0.22f);
        g.setClip(new RoundRectangle2D.Float(0, 0, s, s, arc, arc));
        g.drawImage(source, 0, 0, s, s, null);
        g.dispose();
        return out;
    }

    private static BufferedImage loadOrFetch(String cleanUuid, Path cacheRoot) {
        Path diskFile = cacheRoot == null ? null : cacheRoot.resolve("cache").resolve("avatars").resolve(cleanUuid + ".png");
        try {
            if (diskFile != null && Files.isRegularFile(diskFile)) {
                long age = System.currentTimeMillis() - Files.getLastModifiedTime(diskFile).toMillis();
                if (age < CACHE_TTL_MS) {
                    BufferedImage loaded = ImageIO.read(diskFile.toFile());
                    if (loaded != null) return loaded;
                }
            }
        } catch (Exception ignored) { }

        HttpURLConnection conn = null;
        try {
            URL url = new URL("https://mc-heads.net/avatar/" + cleanUuid + "/32");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(2500);
            conn.setRequestProperty("User-Agent", "AutoPlug-Client/1.0");
            if (conn.getResponseCode() == 200) {
                try (InputStream in = conn.getInputStream()) {
                    BufferedImage fetched = ImageIO.read(in);
                    if (fetched != null) {
                        if (diskFile != null) {
                            try {
                                Files.createDirectories(diskFile.getParent());
                                ImageIO.write(fetched, "png", diskFile.toFile());
                            } catch (Exception ignored) { }
                        }
                        return fetched;
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }
}
