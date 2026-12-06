package com.netherrack.server.entity;

import com.netherrack.server.block.Block;
import com.netherrack.server.world.World;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtMapBuilder;

import java.util.concurrent.ThreadLocalRandom;

/**
 * A small living mob with basic wandering, gravity, collision, health and hurt cooldown.
 * This keeps the first mobs deliberately simple: enough to exist in the world, take hits
 * and be saved, without a full vanilla AI.
 */
public abstract class LivingMob {

    private static final double GRAVITY = 0.08;
    private static final double DRAG = 0.02;
    private static final double GROUND_FRICTION = 0.5;
    private static final double REST_SPEED = 0.003;
    private static final int HURT_COOLDOWN_TICKS = 10;

    private final long entityId;
    private final String identifier;
    private final double halfSize;
    private final double height;
    private final double walkSpeed;
    private final int maxHealth;

    private double x;
    private double y;
    private double z;
    private double velocityX;
    private double velocityY;
    private double velocityZ;
    private float yaw;
    private boolean onGround;
    private int walkTicks;
    private int idleTicks;
    private int health;
    private int hurtTime;
    private int hurtCooldown;
    private int lastDamage;
    private int deathTime = -1;

    protected LivingMob(long entityId, String identifier, Vector3f position, double halfSize, double height,
                        double walkSpeed, int maxHealth) {
        this(entityId, identifier, position.getX(), position.getY(), position.getZ(),
                ThreadLocalRandom.current().nextFloat() * 360.0f, halfSize, height, walkSpeed, maxHealth, maxHealth, false);
        this.idleTicks = 40 + ThreadLocalRandom.current().nextInt(40);
    }

    protected LivingMob(long entityId, String identifier, double x, double y, double z, float yaw,
                        double halfSize, double height, double walkSpeed, int maxHealth, int health, boolean dead) {
        this.entityId = entityId;
        this.identifier = identifier;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.halfSize = halfSize;
        this.height = height;
        this.walkSpeed = walkSpeed;
        this.maxHealth = maxHealth;
        this.health = Math.max(0, Math.min(maxHealth, health));
        this.idleTicks = 40 + ThreadLocalRandom.current().nextInt(40);
        if (dead || this.health <= 0) {
            this.health = 0;
            this.deathTime = 20;
        }
    }

    public long getEntityId() {
        return entityId;
    }

    public String getIdentifier() {
        return identifier;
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

    public double getHeight() {
        return height;
    }

    public double getWidth() {
        return halfSize * 2;
    }

    public int getHealth() {
        return health;
    }

    public boolean isDead() {
        return deathTime >= 0;
    }

    /** Saves this mob's persistent state. Dead/dying mobs are not saved. */
    public NbtMap toNbt() {
        NbtMapBuilder builder = NbtMap.builder();
        builder.putString("identifier", identifier);
        builder.putFloat("PosX", (float) x);
        builder.putFloat("PosY", (float) y);
        builder.putFloat("PosZ", (float) z);
        builder.putFloat("Yaw", yaw);
        builder.putInt("Health", health);
        return builder.build();
    }

    /** Counts down hurt/death timers. Returns true when the death animation has finished. */
    public boolean tickLife() {
        if (hurtTime > 0) {
            hurtTime--;
        }
        if (hurtCooldown > 0 && --hurtCooldown == 0) {
            lastDamage = 0;
        }
        if (deathTime >= 0) {
            deathTime++;
            return deathTime >= 20;
        }
        return false;
    }

    /**
     * Applies damage and a small knockback away from the attacker. Returns whether the hit
     * actually landed; hits during the same short immunity window as player PvP are ignored
     * unless they deal more than the previous hit.
     */
    public boolean hurt(int damage, Vector3f attackerPosition) {
        if (isDead() || damage <= 0) {
            return false;
        }
        int applied = damage;
        if (hurtCooldown > 0) {
            if (damage <= lastDamage) {
                return false;
            }
            applied = damage - lastDamage;
        }
        health = Math.max(0, health - applied);
        lastDamage = damage;
        hurtCooldown = HURT_COOLDOWN_TICKS;
        hurtTime = HURT_COOLDOWN_TICKS;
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
        return true;
    }

    /**
     * Advances the mob one tick. Returns whether its position or rotation changed enough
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
        } else if (velocityY > 0 && solid(world, x, nextY + height, z)) {
            nextY = y;
            velocityY = 0;
        } else {
            onGround = velocityY == 0 && solid(world, x, nextY - 0.01, z);
        }
        y = nextY;

        double movedX = x + velocityX;
        if (solid(world, movedX + Math.signum(velocityX) * halfSize, y + 0.05, z)
                || solid(world, movedX + Math.signum(velocityX) * halfSize, y + height - 0.05, z)) {
            velocityX = 0;
            walkTicks = 0;
        } else {
            x = movedX;
        }
        double movedZ = z + velocityZ;
        if (solid(world, x, y + 0.05, movedZ + Math.signum(velocityZ) * halfSize)
                || solid(world, x, y + height - 0.05, movedZ + Math.signum(velocityZ) * halfSize)) {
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
            double radians = Math.toRadians(yaw);
            velocityX += -Math.sin(radians) * walkSpeed * 0.2;
            velocityZ += Math.cos(radians) * walkSpeed * 0.2;
            double horizontal = Math.sqrt(velocityX * velocityX + velocityZ * velocityZ);
            if (horizontal > walkSpeed) {
                double scale = walkSpeed / horizontal;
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
        if (random.nextInt(3) == 0) {
            idleTicks = 40 + random.nextInt(60);
            return;
        }
        yaw = random.nextFloat() * 360.0f;
        walkTicks = 20 + random.nextInt(40);
    }

    /** Only a solid block stops the mob; air, fluids and plants don't. */
    private static boolean solid(World world, double x, double y, double z) {
        Block block = world.getBlock((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        return block != null && block.isSolid();
    }
}
