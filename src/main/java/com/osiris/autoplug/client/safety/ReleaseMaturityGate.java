/*
 * Copyright (c) 2021-2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.safety;

import com.osiris.autoplug.client.configs.SafetyConfig;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.OffsetDateTime;

/**
 * Release Maturity Delay ("Soak Time") gate.
 * <p>
 * When enabled in {@code safety.yml}, defers automatic installation of freshly published releases
 * until they are at least {@code min-release-age-hours} old (default: 168h = 7 days).
 */
public final class ReleaseMaturityGate {

    public static final int DEFAULT_MIN_AGE_HOURS = 168; // 7 days

    public static final class Decision {
        public final boolean allowed;
        public final long ageHours;
        public final int requiredHours;
        public final String reason;

        public Decision(boolean allowed, long ageHours, int requiredHours, String reason) {
            this.allowed = allowed;
            this.ageHours = ageHours;
            this.requiredHours = requiredHours;
            this.reason = reason;
        }
    }

    private ReleaseMaturityGate() {
    }

    /**
     * Evaluates whether a release published at {@code releaseTimestampMs} satisfies the configured maturity policy.
     */
    @NotNull
    public static Decision evaluate(@Nullable String resourceName,
                                    @Nullable String version,
                                    long releaseTimestampMs,
                                    boolean enabled,
                                    int minAgeHours,
                                    boolean allowUnknownDate,
                                    long nowMs) {
        String label = (resourceName != null ? resourceName : "resource")
                + (version != null && !version.isEmpty() ? " (" + version + ")" : "");
        if (!enabled || minAgeHours <= 0) {
            return new Decision(true, -1L, minAgeHours, "Release maturity gate disabled.");
        }
        if (releaseTimestampMs <= 0L) {
            if (allowUnknownDate) {
                return new Decision(true, -1L, minAgeHours,
                        "Allowed " + label + ": upstream provider did not expose publish timestamp.");
            }
            return new Decision(false, -1L, minAgeHours,
                    "Deferred " + label + ": publish timestamp unknown and allow-unknown-publish-date=false.");
        }

        long ageMs = Math.max(0L, nowMs - releaseTimestampMs);
        long requiredMs = minAgeHours * 3600_000L;
        long ageHours = ageMs / 3600_000L;
        if (ageMs < requiredMs) {
            long remainingHours = Math.max(1L, (requiredMs - ageMs + 3599_999L) / 3600_000L);
            return new Decision(false, ageHours, minAgeHours,
                    "Deferred " + label + " by release-maturity gate: release is " + ageHours
                            + "h old (minimum " + minAgeHours + "h; ~" + remainingHours + "h remaining).");
        }
        return new Decision(true, ageHours, minAgeHours,
                "Approved " + label + ": release age " + ageHours + "h >= " + minAgeHours + "h.");
    }

    /**
     * Convenience wrapper that reads active settings from {@link SafetyConfig}.
     * Always fails open if {@code safety.yml} cannot be read or feature is disabled.
     */
    @NotNull
    public static Decision evaluateFromConfig(@Nullable String resourceName,
                                              @Nullable String version,
                                              long releaseTimestampMs) {
        try {
            SafetyConfig cfg = new SafetyConfig();
            return evaluate(
                    resourceName,
                    version,
                    releaseTimestampMs,
                    cfg.release_maturity_enable.asBoolean(),
                    cfg.release_maturity_min_age_hours.asInt(),
                    cfg.release_maturity_allow_unknown_date.asBoolean(),
                    System.currentTimeMillis()
            );
        } catch (Exception ignored) {
            return new Decision(true, -1L, DEFAULT_MIN_AGE_HOURS, "Release maturity config unavailable.");
        }
    }

    /**
     * Parses ISO-8601 timestamps (e.g. {@code 2026-01-15T10:20:30Z} or with offset) or epoch seconds/millis.
     * Returns {@code -1L} when parsing fails.
     */
    public static long parseTimestampMs(@Nullable String raw) {
        if (raw == null) return -1L;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return -1L;
        try {
            return Instant.parse(trimmed).toEpochMilli();
        } catch (Exception ignored) {
        }
        try {
            return OffsetDateTime.parse(trimmed).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        try {
            long num = Long.parseLong(trimmed);
            if (num <= 0L) return -1L;
            // Distinguish epoch seconds (10 digits) vs epoch milliseconds (13+ digits)
            return num < 10_000_000_000L ? num * 1000L : num;
        } catch (Exception ignored) {
            return -1L;
        }
    }
}
