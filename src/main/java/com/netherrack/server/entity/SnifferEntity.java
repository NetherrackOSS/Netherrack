package com.netherrack.server.entity;

import com.netherrack.server.block.Block;
import com.netherrack.server.world.World;
import org.cloudburstmc.math.vector.Vector3f;

import java.util.concurrent.ThreadLocalRandom;

/**
 * A sniffer wandering around the world. This is the first mob in Netherrack, so it keeps
 * the behaviour deliberately small: it stands around, occasionally picks a direction, walks
 * a short distance, and obeys gravity and solid blocks. The goal is a real, visible mob that
 * can be spawned and watched, not a full vanilla sniffer simulation.
 * <p>
 * The position is the bottom centre of the mob's box, the same convention used by other
 * entities here. Clients draw the model from that point.
 */
public class SnifferEntity {

    /** Half the width of a sniffer's collision box. */
    static final double HALF_SIZE = 0.45;
    /** Height of a sniffer's collision box. */
    static final double HEIGHT = 1.75;

    private static final double GRAVITY = 0.08;
    private static final double DRAG = 0.02;
    private static final double GROUND_FRICTION = 0.5;
    private static final double WALK_SPEED = 0.05;
    private static final double REST_SPEED = 0.003;
    private static final int MAX_HEALTH = 14;

    private final long entityId;

    private double x;
    private double y;
    private double z;
    private double velocityX;
    private double velocityY;
    private double velocityZ;
    private float yaw;
    private boolean onGround;
    /** Ticks left walking in the current direction; when it runs out the sniffer may idle or turn. */
    private int walkTicks;
    /** Ticks left standing still before choosing a new direction. */
    private int idleTicks;
    private int health = MAX_HEALTH;
    private int hurtTime;
    private int deathTime = -1;

    public SnifferEntity(long entityId, Vector3f position) {
        this.entityId = entityId;
        this.x = position.getX();
        this.y = position.getY();
        this.z = position.getZ();
        this.yaw = ThreadLocalRandom.current().nextFloat() * 360.0f;
        this.idleTicks = 40 + ThreadLocalRandom.current().nextInt(40);
    }

    public long getEntityId() {
        return entityId;
    }

    public Vector3f getPosition() {
        return Vector3f.from(x, y, z);
    }

    public Vector3f getVelocity() {
        return Vector3f.from(velocityX, velocityY, velocityZ);
    }

    public float getYaw() {
        return yaw;
    }

    public int getHealth() {
        return health;
    }

    public boolean isDead() {
        return deathTime >= 0;
    }

    /** Counts down hurt/death timers. Returns true when the death animation has finished. */
    public boolean tickLife() {
        if (hurtTime > 0) {
            hurtTime--;
        }
        if (deathTime >= 0) {
            deathTime++;
            return deathTime >= 20;
        }
        return false;
    }

    /** Applies damage and a small knockback away from the attacker. */
    public void hurt(int damage, Vector3f attackerPosition) {
        if (isDead() || damage <= 0) {
            return;
        }
        health = Math.max(0, health - damage);
        hurtTime = 10;
        double dx = x - attackerPosition.getX();
        double dz = z - attackerPosition.getZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 0.0001) {
            dx = 0.1;
            dz = 0;
            length = 0.1;
        }
        velocityX = (dx / length) * 0.35;
        velocityZ = (dz / length) * 0.35;
        velocityY = 0.25;
        onGround = false;
        if (health <= 0) {
            deathTime = 0;
            walkTicks = 0;
            idleTicks = 0;
            velocityX = 0;
            velocityZ = 0;
        }
    }

    /**
     * Advances the sniffer one tick. Returns whether its position or rotation changed enough
     * that viewers should be updated.
     */
    public boolean tick(World world) {
        if (isDead()) {
            velocityX = 0;
            velocityZ = 0;
        } else {
            chooseMovement();
        }

        boolean resting = onGround && walkTicks <= 0
                && Math.abs(velocityX) < REST_SPEED && Math.abs(velocityZ) < REST_SPEED
                && solid(world, x, y - 0.01, z);
        if (resting) {
            velocityX = 0;
            velocityY = 0;
            velocityZ = 0;
            return false;
        }

        double beforeX = x;
        double beforeY = y;
        double beforeZ = z;
        float beforeYaw = yaw;
        velocityY -= GRAVITY;

        double nextY = y + velocityY;
        if (velocityY < 0 && solid(world, x, nextY, z)) {
            nextY = Math.floor(nextY) + 1;
            velocityY = 0;
            onGround = true;
        } else if (velocityY > 0 && solid(world, x, nextY + HEIGHT, z)) {
            nextY = y;
            velocityY = 0;
        } else {
            onGround = velocityY == 0 && solid(world, x, nextY - 0.01, z);
        }
        y = nextY;

        double movedX = x + velocityX;
        if (solid(world, movedX + Math.signum(velocityX) * HALF_SIZE, y + 0.05, z)
                || solid(world, movedX + Math.signum(velocityX) * HALF_SIZE, y + HEIGHT - 0.05, z)) {
            velocityX = 0;
            walkTicks = 0;
        } else {
            x = movedX;
        }
        double movedZ = z + velocityZ;
        if (solid(world, x, y + 0.05, movedZ + Math.signum(velocityZ) * HALF_SIZE)
                || solid(world, x, y + HEIGHT - 0.05, movedZ + Math.signum(velocityZ) * HALF_SIZE)) {
            velocityZ = 0;
            walkTicks = 0;
        } else {
            z = movedZ;
        }

        velocityX *= 1 - DRAG;
        velocityY *= 1 - DRAG;
        velocityZ *= 1 - DRAG;
        if (onGround) {
            velocityX *= GROUND_FRICTION;
            velocityZ *= GROUND_FRICTION;
        }
        if (Math.abs(velocityX) < REST_SPEED) {
            velocityX = 0;
        }
        if (Math.abs(velocityZ) < REST_SPEED) {
            velocityZ = 0;
        }

        return x != beforeX || y != beforeY || z != beforeZ || yaw != beforeYaw;
    }

    private void chooseMovement() {
        if (walkTicks > 0) {
            walkTicks--;
            // Nudge forward along the current yaw while the walk lasts.
            double radians = Math.toRadians(yaw);
            velocityX += -Math.sin(radians) * WALK_SPEED * 0.2;
            velocityZ += Math.cos(radians) * WALK_SPEED * 0.2;
            double horizontal = Math.sqrt(velocityX * velocityX + velocityZ * velocityZ);
            if (horizontal > WALK_SPEED) {
                double scale = WALK_SPEED / horizontal;
                velocityX *= scale;
                velocityZ *= scale;
            }
            if (walkTicks == 0) {
                idleTicks = 40 + ThreadLocalRandom.current().nextInt(60);
            }
            return;
        }

        if (idleTicks > 0) {
            idleTicks--;
            return;
        }

        ThreadLocalRandom random = ThreadLocalRandom.current();
        // Mostly idle, sometimes wander. This keeps the first mob calm and easy to observe.
        if (random.nextInt(3) == 0) {
            idleTicks = 40 + random.nextInt(60);
            return;
        }
        yaw = random.nextFloat() * 360.0f;
        walkTicks = 20 + random.nextInt(40);
    }

    /** Only a solid block stops the sniffer; air, fluids and plants don't. */
    private static boolean solid(World world, double x, double y, double z) {
        Block block = world.getBlock((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        return block != null && block.isSolid();
    }
}
