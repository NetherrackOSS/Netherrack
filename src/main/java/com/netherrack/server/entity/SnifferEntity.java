package com.netherrack.server.entity;

import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.nbt.NbtMap;

/**
 * A sniffer wandering around the world. This is the first mob in Netherrack, so it keeps
 * the behaviour deliberately small: it stands around, occasionally picks a direction, walks
 * a short distance, and obeys gravity and solid blocks.
 */
public class SnifferEntity extends LivingMob {

    public static final String IDENTIFIER = "minecraft:sniffer";
    static final double HALF_SIZE = 0.45;
    static final double HEIGHT = 1.75;
    private static final double WALK_SPEED = 0.05;
    private static final int MAX_HEALTH = 14;

    public SnifferEntity(long entityId, Vector3f position) {
        super(entityId, IDENTIFIER, position, HALF_SIZE, HEIGHT, WALK_SPEED, MAX_HEALTH);
    }

    public SnifferEntity(long entityId, double x, double y, double z, float yaw, int health) {
        super(entityId, IDENTIFIER, x, y, z, yaw, HALF_SIZE, HEIGHT, WALK_SPEED, MAX_HEALTH, health, false);
    }

    public static SnifferEntity fromNbt(long entityId, NbtMap data) {
        if (data == null || !IDENTIFIER.equals(data.getString("identifier", IDENTIFIER))) {
            return null;
        }
        float x = data.getFloat("PosX", Float.NaN);
        float y = data.getFloat("PosY", Float.NaN);
        float z = data.getFloat("PosZ", Float.NaN);
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
            return null;
        }
        return new SnifferEntity(entityId, x, y, z, data.getFloat("Yaw", 0.0f), data.getInt("Health", MAX_HEALTH));
    }
}
