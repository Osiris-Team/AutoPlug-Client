package com.osiris.autoplug.client.profiles;

public enum ProfileType {
    MODS, PLUGINS, MODS_SERVER, MIXED;

    public String collectionDirectory() { return this == PLUGINS ? "plugins" : "mods"; }
    public boolean isClient() { return this == MODS; }
    public boolean supportsPlugins() { return this == PLUGINS || this == MIXED; }
    public boolean supportsMods() { return this != PLUGINS; }
}
