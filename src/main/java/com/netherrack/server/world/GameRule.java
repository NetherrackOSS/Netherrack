package com.netherrack.server.world;

import java.util.Locale;

/**
 * The rules a world can set, named the way Bedrock names them in {@code level.dat} and in
 * {@code /gamerule}. Nukkit keeps a much larger table; Netherrack starts with the one that
 * changes a gameplay path it already has, and new rules can be added here without changing
 * the command or the save format.
 */
public enum GameRule {

    /** Whether players keep everything they carry when they die. Bedrock's default is false. */
    KEEP_INVENTORY("keepInventory", false);

    private final String name;
    private final String key;
    private final boolean defaultValue;

    GameRule(String name, boolean defaultValue) {
        this.name = name;
        this.key = name.toLowerCase(Locale.ROOT);
        this.defaultValue = defaultValue;
    }

    /** The camelCase name shown in chat and suggested by the client. */
    public String getName() {
        return name;
    }

    /** The lowercase key Nukkit writes for Bedrock-style worlds in level.dat. */
    public String getKey() {
        return key;
    }

    public boolean getDefaultValue() {
        return defaultValue;
    }

    /** Finds a rule by name without caring about case, as Nukkit's parser does. */
    public static GameRule parse(String value) {
        if (value == null) {
            return null;
        }
        for (GameRule rule : values()) {
            if (rule.name.equalsIgnoreCase(value)) {
                return rule;
            }
        }
        return null;
    }
}
