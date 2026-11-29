package com.netherrack.server.world;

import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtMapBuilder;

import java.util.EnumMap;
import java.util.Map;

/**
 * A world's game rules. Nukkit stores Bedrock rules as flat lowercase tags in {@code level.dat},
 * so these do too; a world without a rule keeps its Bedrock default. Only rules Netherrack can
 * act on are loaded into memory, which leaves any tags another tool put in the file untouched.
 */
public final class GameRules {

    private final Map<GameRule, Boolean> values = new EnumMap<>(GameRule.class);

    private GameRules() {
        for (GameRule rule : GameRule.values()) {
            values.put(rule, rule.getDefaultValue());
        }
    }

    /** Reads the rules Netherrack knows from a level.dat root compound. */
    public static GameRules from(NbtMap level) {
        GameRules rules = new GameRules();
        for (GameRule rule : GameRule.values()) {
            if (level.containsKey(rule.getKey())) {
                rules.values.put(rule, level.getBoolean(rule.getKey(), rule.getDefaultValue()));
            } else if (level.containsKey(rule.getName())) {
                rules.values.put(rule, level.getBoolean(rule.getName(), rule.getDefaultValue()));
            }
        }
        return rules;
    }

    public boolean getBoolean(GameRule rule) {
        return values.getOrDefault(rule, rule.getDefaultValue());
    }

    /** Sets a rule and reports whether it changed, so callers know whether to save the world. */
    public boolean setBoolean(GameRule rule, boolean value) {
        if (getBoolean(rule) == value) {
            return false;
        }
        values.put(rule, value);
        return true;
    }

    /** Writes known rules back into the level.dat root without disturbing other fields. */
    public void writeTo(NbtMapBuilder level) {
        for (GameRule rule : GameRule.values()) {
            level.putByte(rule.getKey(), (byte) (getBoolean(rule) ? 1 : 0));
        }
    }
}
