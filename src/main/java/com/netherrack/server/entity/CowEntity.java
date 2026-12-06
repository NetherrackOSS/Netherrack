package com.netherrack.server.entity;

import org.cloudburstmc.math.vector.Vector3f;

/**
 * A cow. Like the sniffer, this is intentionally simple for now: it wanders, can be hit,
 * and persists in the world.
 */
public class CowEntity extends LivingMob {

    public static final String IDENTIFIER = "minecraft:cow";
    static final double HALF_SIZE = 0.45;
    static final double HEIGHT = 1.4;
    private static final double WALK_SPEED = 0.05;
    private static final int MAX_HEALTH = 10;

    public CowEntity(long entityId, Vector3f position) {
        super(entityId, IDENTIFIER, position, HALF_SIZE, HEIGHT, WALK_SPEED, MAX_HEALTH);
    }

    public CowEntity(long entityId, double x, double y, double z, float yaw, int health) {
        super(entityId, IDENTIFIER, x, y, z, yaw, HALF_SIZE, HEIGHT, WALK_SPEED, MAX_HEALTH, health, false);
    }
}
