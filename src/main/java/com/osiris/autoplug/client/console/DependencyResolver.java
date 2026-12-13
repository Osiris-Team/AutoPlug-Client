/*
 * Copyright (c) 2026 Osiris-Team.
 * All rights reserved.
 *
 * This software is copyrighted work, licensed under the terms
 * of the MIT-License. Consult the "LICENSE" file for details.
 */

package com.osiris.autoplug.client.console;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.osiris.dyml.Yaml;
import com.osiris.dyml.YamlSection;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Extracts required plugin and mod dependency names/IDs from installed JAR metadata
 * ({@code plugin.yml}, {@code bungee.yml}, {@code velocity-plugin.json}, {@code fabric.mod.json},
 * {@code mods.toml}) to support automatic dependency installation (issue #245).
 */
public final class DependencyResolver {

    private static final Set<String> BUILTIN_MOD_IDS = new HashSet<>(Arrays.asList(
            "minecraft", "java", "fabricloader", "quilt_loader", "forge", "neoforge", "fml", "mixinextras"
    ));

    private DependencyResolver() {
    }

    /**
     * Reads required plugin dependencies from {@code plugin.yml}, {@code bungee.yml}, or {@code velocity-plugin.json}.
     */
    public static List<String> getRequiredPluginDependencies(File pluginJar) {
        LinkedHashSet<String> deps = new LinkedHashSet<>();
        if (pluginJar == null || !pluginJar.isFile()) return new ArrayList<>();
        try (ZipFile zipFile = new ZipFile(pluginJar)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name.equals("plugin.yml") || name.endsWith("/plugin.yml")
                        || name.equals("bungee.yml") || name.endsWith("/bungee.yml")) {
                    Yaml yml = new Yaml(zipFile.getInputStream(entry), null);
                    yml.load();
                    collectYamlDeps(yml.get("depend"), deps);
                    collectYamlDeps(yml.get("depends"), deps);
                    break;
                } else if (name.equals("velocity-plugin.json") || name.endsWith("/velocity-plugin.json")) {
                    try (InputStreamReader reader = new InputStreamReader(zipFile.getInputStream(entry), StandardCharsets.UTF_8)) {
                        JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                        if (json.has("dependencies") && json.get("dependencies").isJsonArray()) {
                            for (JsonElement el : json.getAsJsonArray("dependencies")) {
                                if (!el.isJsonObject()) continue;
                                JsonObject dep = el.getAsJsonObject();
                                boolean optional = dep.has("optional") && !dep.get("optional").isJsonNull()
                                        && dep.get("optional").getAsBoolean();
                                if (!optional && dep.has("id") && !dep.get("id").isJsonNull()) {
                                    String id = dep.get("id").getAsString().trim();
                                    if (!id.isEmpty()) deps.add(id);
                                }
                            }
                        }
                    }
                    break;
                }
            }
        } catch (Exception ignored) {
        }
        return new ArrayList<>(deps);
    }

    /**
     * Reads required mod dependencies from {@code fabric.mod.json} or {@code META-INF/mods.toml} / {@code META-INF/neoforge.mods.toml}.
     */
    public static List<String> getRequiredModDependencies(File modJar) {
        LinkedHashSet<String> deps = new LinkedHashSet<>();
        if (modJar == null || !modJar.isFile()) return new ArrayList<>();
        try (ZipFile zipFile = new ZipFile(modJar)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name.equals("fabric.mod.json") || name.endsWith("/fabric.mod.json")) {
                    try (InputStreamReader reader = new InputStreamReader(zipFile.getInputStream(entry), StandardCharsets.UTF_8)) {
                        JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                        if (json.has("depends") && json.get("depends").isJsonObject()) {
                            for (Map.Entry<String, JsonElement> e : json.getAsJsonObject("depends").entrySet()) {
                                String depId = e.getKey().trim();
                                if (!depId.isEmpty() && !BUILTIN_MOD_IDS.contains(depId.toLowerCase(Locale.ROOT))) {
                                    deps.add(depId);
                                }
                            }
                        }
                    }
                    break;
                } else if (name.endsWith("mods.toml")) {
                    TomlParseResult result = Toml.parse(zipFile.getInputStream(entry));
                    TomlTable depsRoot = result.getTable("dependencies");
                    if (depsRoot != null) {
                        for (String modKey : depsRoot.keySet()) {
                            TomlArray depArray = depsRoot.getArray(modKey);
                            if (depArray == null) continue;
                            for (int i = 0; i < depArray.size(); i++) {
                                TomlTable depTable = depArray.getTable(i);
                                if (depTable == null) continue;
                                Boolean mandatory = depTable.getBoolean("mandatory");
                                String type = depTable.getString("type");
                                boolean isRequired = (mandatory != null && mandatory) || "required".equalsIgnoreCase(type);
                                String modId = depTable.getString("modId");
                                if (isRequired && modId != null && !modId.trim().isEmpty()
                                        && !BUILTIN_MOD_IDS.contains(modId.trim().toLowerCase(Locale.ROOT))) {
                                    deps.add(modId.trim());
                                }
                            }
                        }
                    }
                    break;
                }
            }
        } catch (Exception ignored) {
        }
        return new ArrayList<>(deps);
    }

    private static void collectYamlDeps(YamlSection section, Set<String> out) {
        if (section == null) return;
        for (String raw : section.asStringList()) {
            if (raw == null) continue;
            // Handle inline YAML array syntax like "[Vault, ProtocolLib]"
            String cleaned = raw.replace("[", "").replace("]", "");
            for (String part : cleaned.split(",")) {
                String dep = part.trim().replace("\"", "").replace("'", "");
                if (!dep.isEmpty()) out.add(dep);
            }
        }
    }
}
