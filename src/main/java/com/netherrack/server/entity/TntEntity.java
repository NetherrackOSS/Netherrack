package com.netherrack.server.entity;

import com.netherrack.server.block.Block;
import com.netherrack.server.player.Player;
import com.netherrack.server.world.World;
import org.cloudburstmc.math.vector.Vector3f;

/**
 * A lit block of TNT rolling around the world before it blows up. Nukkit gives primed TNT
 * an eighty-tick fuse, a little upward pop, gravity 0.04, drag 0.02 and a half-strength
 * bounce when it lands; this follows those numbers so the fuse and the walk feel familiar.
 * <p>
 * The position is the bottom centre of the block's box. Clients draw the model half a block
 * higher, which is why {@link TntEntities} adds half the height when it sends a position.
 */
public class TntEntity {

    /** Half the width, and the height, of primed TNT's box in Nukkit. */
    static final double HALF_SIZE = 0.49;
    static final double HEIGHT = 0.98;

    private static final double GRAVITY = 0.04;
    private static final double DRAG = 0.02;
    /** Nukkit damps horizontal motion to 70% and reverses half the vertical on landing. */
    private static final double GROUND_FRICTION = 0.7;
    private static final double BOUNCE = 0.5;
    private static final double REST_SPEED = 0.001;

    private final long entityId;
    private final Player source;

    private double x;
    private double y;
    private double z;
    private double velocityX;
    private double velocityY;
    private double velocityZ;
    private boolean onGround;
    private int fuse;

    TntEntity(long entityId, Vector3f position, Vector3f velocity, int fuse, Player source) {
        this.entityId = entityId;
        this.source = source;
        this.x = position.getX();
        this.y = position.getY();
        this.z = position.getZ();
        this.velocityX = velocity.getX();
        this.velocityY = velocity.getY();
        this.velocityZ = velocity.getZ();
        this.fuse = fuse;
    }

    public long getEntityId() {
        return entityId;
    }

    /** The player who lit this TNT, or null when a chain reaction or the world lit it. */
    public Player getSource() {
        return source;
    }

    public Vector3f getPosition() {
        return Vector3f.from(x, y, z);
    }

    public Vector3f getVelocity() {
        return Vector3f.from(velocityX, velocityY, velocityZ);
    }

    int getFuse() {
        return fuse;
    }

    /** Counts this tick off the fuse, which is sent to clients in groups of five. */
    void tickFuse() {
        fuse--;
    }

    /**
     * Moves the TNT one tick: pull down, movement stopped by solid blocks one axis at a time,
     * then Nukkit's drag and ground bounce. Returns whether its position changed.
     */
    boolean step(World world) {
        boolean resting = onGround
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
        velocityY -= GRAVITY;

        // Vertical first, so TNT lands before it slides.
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

        // Then each sideways axis, checking the leading edge of the box.
        double movedX = x + velocityX;
        if (solid(world, movedX + Math.signum(velocityX) * HALF_SIZE, y + 0.05, z)) {
            velocityX = 0;
        } else {
            x = movedX;
        }
        double movedZ = z + velocityZ;
        if (solid(world, x, y + 0.05, movedZ + Math.signum(velocityZ) * HALF_SIZE)) {
            velocityZ = 0;
        } else {
            z = movedZ;
        }

        velocityX *= 1 - DRAG;
        velocityY *= 1 - DRAG;
        velocityZ *= 1 - DRAG;
        if (onGround) {
            velocityY *= -BOUNCE;
            velocityX *= GROUND_FRICTION;
            velocityZ *= GROUND_FRICTION;
        }
        return x != beforeX || y != beforeY || z != beforeZ;
    }

    /** Only a solid block stops TNT; air, fluids and things like flowers don't. */
    private static boolean solid(World world, double x, double y, double z) {
        Block block = world.getBlock((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        return block != null && block.isSolid();
    }
}
