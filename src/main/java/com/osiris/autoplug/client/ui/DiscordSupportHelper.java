package com.osiris.autoplug.client.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Lightweight Discord support helper: copies a secret-redacted diagnostic snippet
 * to the clipboard and opens the official AutoPlug Discord community.
 */
final class DiscordSupportHelper {
    static final String DISCORD_INVITE_URL = "https://discord.gg/GGNmtCC";

    private static final Pattern ACCESS_TOKEN_FLAG = Pattern.compile("(--accessToken\\s+)(\\S+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern BEARER_TOKEN = Pattern.compile("(Bearer\\s+)([A-Za-z0-9._~+/=-]{8,})", Pattern.CASE_INSENSITIVE);
    private static final Pattern JWT_TOKEN = Pattern.compile("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\b");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern IPV4_PATTERN = Pattern.compile("\\b(?!127\\.0\\.0\\.1\\b)(?!0\\.0\\.0\\.0\\b)(?:\\d{1,3}\\.){3}\\d{1,3}\\b");

    private DiscordSupportHelper() {}

    static String redact(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String out = raw;
        String userHome = System.getProperty("user.home", "");
        if (!userHome.isEmpty()) {
            out = out.replace(userHome, "<USER_HOME>");
            out = out.replace(userHome.replace('\\', '/'), "<USER_HOME>");
        }
        out = ACCESS_TOKEN_FLAG.matcher(out).replaceAll("$1<REDACTED>");
        out = BEARER_TOKEN.matcher(out).replaceAll("$1<REDACTED>");
        out = JWT_TOKEN.matcher(out).replaceAll("<REDACTED_JWT>");
        out = EMAIL_PATTERN.matcher(out).replaceAll("<REDACTED_EMAIL>");
        out = IPV4_PATTERN.matcher(out).replaceAll("<REDACTED_IP>");
        return out;
    }

    static String buildRedactedSummary(String contextTitle, String errorOrLogText) {
        StringBuilder sb = new StringBuilder();
        sb.append("**AutoPlug Support Summary**\n");
        sb.append("- Context: ").append(contextTitle == null || contextTitle.trim().isEmpty() ? "General" : contextTitle.trim()).append('\n');
        sb.append("- OS: ").append(System.getProperty("os.name", "unknown"))
                .append(" (").append(System.getProperty("os.arch", "unknown")).append(")\n");
        sb.append("- Java: ").append(System.getProperty("java.version", "unknown")).append('\n');
        if (errorOrLogText != null && !errorOrLogText.trim().isEmpty()) {
            String clean = redact(errorOrLogText).trim();
            String[] lines = clean.split("\\r?\\n");
            List<String> tail = new ArrayList<>();
            int start = Math.max(0, lines.length - 15);
            for (int i = start; i < lines.length; i++) {
                String line = lines[i].trim();
                if (!line.isEmpty()) tail.add(line.length() > 200 ? line.substring(0, 197) + "..." : line);
            }
            if (!tail.isEmpty()) {
                sb.append("```text\n");
                for (String l : tail) sb.append(l).append('\n');
                sb.append("```");
            }
        }
        return sb.toString();
    }

    static boolean copySummaryAndOpenDiscord(Component parent, String contextTitle, String errorOrLogText) {
        String summary = buildRedactedSummary(contextTitle, errorOrLogText);
        boolean copied = copyToClipboard(summary);
        openDiscord();
        if (parent != null && !GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(parent,
                    (copied ? "A privacy-redacted crash summary was copied to your clipboard.\n" : "")
                            + "Opening AutoPlug Discord (" + DISCORD_INVITE_URL + ") — just paste (Ctrl+V) in a help channel!",
                    "Get help on AutoPlug Discord", JOptionPane.INFORMATION_MESSAGE);
        }
        return copied;
    }

    private static boolean copyToClipboard(String text) {
        try {
            if (GraphicsEnvironment.isHeadless()) return false;
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    static void openDiscord() {
        try {
            if (GraphicsEnvironment.isHeadless()) return;
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(DISCORD_INVITE_URL));
            }
        } catch (Exception ignored) { }
    }
}
