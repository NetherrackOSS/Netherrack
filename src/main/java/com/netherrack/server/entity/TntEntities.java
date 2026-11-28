package com.netherrack.server.entity;

import com.netherrack.server.Netherrack;
import com.netherrack.server.block.Block;
import com.netherrack.server.block.BlockID;
import com.netherrack.server.block.Blocks;
import com.netherrack.server.player.Player;
import com.netherrack.server.player.PlayerManager;
import com.netherrack.server.world.Explosion;
import com.netherrack.server.world.World;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.protocol.bedrock.data.LevelEvent;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityFlag;
import org.cloudburstmc.protocol.bedrock.packet.AddEntityPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket;
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetEntityDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetEntityMotionPacket;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Every lit TNT block in the world. Like dropped items, TNT is spawned from a player's
 * network thread and ticked on the server thread, and each client only sees the TNT in the
 * chunks it has. Everything here is synchronized for the same reason item entities are.
 * <p>
 * The entity itself is in-memory only: a restart loses a fuse that was still burning, just
 * as it loses dropped items. The block the TNT came from is a world change, so it is saved
 * by the chunk's normal autosave.
 */
public class TntEntities {

    /** Nukkit's standard fuse, and the shorter one another explosion gives a neighbouring block. */
    private static final int FUSE = 80;
    private static final int CHAIN_FUSE_MIN = 10;
    private static final int CHAIN_FUSE_MAX = 30;

    /** Primed TNT's legacy entity id, used alongside its namespaced identifier. */
    private static final int LEGACY_ENTITY_TYPE = 65;

    /** TNT this far below the world is gone. */
    private static final int VOID_Y = -128;

    private final Netherrack server;
    private final World world;
    private final PlayerManager players;
    private final Map<Long, TntEntity> entities = new LinkedHashMap<>();
    private long tick;

    public TntEntities(Netherrack server, World world, PlayerManager players) {
        this.server = server;
        this.world = world;
        this.players = players;
    }

    /**
     * Turns a placed TNT block into a lit entity with Nukkit's four-second fuse, attributing
     * the blast to the player who lit it. Returns false if there was no TNT there.
     */
    public synchronized boolean prime(Vector3i block, Player source) {
        return prime(block, FUSE, source);
    }

    /** The same with an explicit fuse, for chain reactions. */
    public synchronized boolean prime(Vector3i block, int fuse, Player source) {
        Block blockAt = world.getBlock(block.getX(), block.getY(), block.getZ());
        if (blockAt == null || !BlockID.TNT.equals(blockAt.getIdentifier())) {
            return false;
        }
        world.setBlock(block.getX(), block.getY(), block.getZ(), null);
        players.broadcastBlock(block, Blocks.AIR);
        spawnAt(Vector3f.from(block.getX() + 0.5, block.getY(), block.getZ() + 0.5), fuse, source);
        return true;
    }

    /**
     * Spawns lit TNT at a position rather than out of a block, which is how chain reactions
     * work after the explosion has already taken the block out of the world.
     */
    public synchronized void spawnAt(Vector3f position, int fuse, Player source) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        double angle = random.nextDouble() * Math.PI * 2;
        Vector3f motion = Vector3f.from(
                (float) (-Math.sin(angle) * 0.02),
                0.2f,
                (float) (-Math.cos(angle) * 0.02));
        TntEntity entity = new TntEntity(EntityIds.next(), position, motion, Math.max(1, fuse), source);
        entities.put(entity.getEntityId(), entity);
        players.broadcastLevelEvent(LevelEvent.SOUND_FUSE, shownAt(entity), 0);
        updateVisibility(entity);
    }

    /**
     * One server tick: moves, shows and hides lit TNT, re-sends its fuse every five ticks,
     * and detonates whatever ran out. Blasts happen after the map walk so chain reactions can
     * add new TNT without changing a collection that's being iterated.
     */
    public void tick() {
        tick++;
        List<TntEntity> detonating = new ArrayList<>();
        synchronized (this) {
            Iterator<TntEntity> iterator = entities.values().iterator();
            while (iterator.hasNext()) {
                TntEntity tnt = iterator.next();
                Vector3f position = tnt.getPosition();
                if (position.getY() < VOID_Y) {
                    iterator.remove();
                    hideFromEveryone(tnt);
                    continue;
                }
                // TNT where no player is near waits, like dropped items, instead of loading
                // its chunk back just to run a fuse nobody can see.
                if (!world.isChunkLoaded(position.getFloorX() >> 4, position.getFloorZ() >> 4)) {
                    continue;
                }
                if (tnt.step(world)) {
                    sendToShowing(tnt, movePacket(tnt));
                    sendToShowing(tnt, motionPacket(tnt));
                }
                if (tnt.getFuse() % 5 == 0) {
                    sendToShowing(tnt, fusePacket(tnt));
                }
                tnt.tickFuse();
                if (tnt.getFuse() <= 0) {
                    iterator.remove();
                    hideFromEveryone(tnt);
                    detonating.add(tnt);
                }
            }
            for (TntEntity tnt : entities.values()) {
                updateVisibility(tnt);
            }
        }
        for (TntEntity tnt : detonating) {
            detonate(tnt);
        }
    }

    /** A TNT block caught in another blast gets a Nukkit-style 0.5 to 1.5 second fuse. */
    public void primeFromExplosion(Vector3i position, Player source) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        spawnAt(Vector3f.from(position.getX() + 0.5, position.getY(), position.getZ() + 0.5),
                random.nextInt(CHAIN_FUSE_MIN, CHAIN_FUSE_MAX + 1), source);
    }

    private void detonate(TntEntity tnt) {
        // Nukkit explodes from the entity's feet, not the offset used to draw its model.
        new Explosion(server, tnt.getPosition(), 4, tnt.getSource()).explode();
    }

    /** Shows TNT to the players whose clients have its chunk, and hides it as they leave. */
    private void updateVisibility(TntEntity tnt) {
        for (Player player : players.getPlayers()) {
            boolean visible = player.canSee(tnt.getPosition());
            if (visible && player.startShowing(tnt.getEntityId())) {
                player.getSession().sendPacket(addPacket(tnt));
            } else if (!visible && player.stopShowing(tnt.getEntityId())) {
                player.getSession().sendPacket(removePacket(tnt));
            }
        }
    }

    /** Takes TNT that's gone off every client showing it. */
    private void hideFromEveryone(TntEntity tnt) {
        for (Player player : players.getPlayers()) {
            if (player.stopShowing(tnt.getEntityId())) {
                player.getSession().sendPacket(removePacket(tnt));
            }
        }
    }

    /** Sends something about a piece of TNT to the clients showing it. */
    private void sendToShowing(TntEntity tnt, BedrockPacket packet) {
        for (Player player : players.getPlayers()) {
            if (player.isShowing(tnt.getEntityId())) {
                player.getSession().sendPacket(packet);
            }
        }
    }

    private static Vector3f shownAt(TntEntity tnt) {
        return tnt.getPosition().add(0, TntEntity.HALF_SIZE, 0);
    }

    private static AddEntityPacket addPacket(TntEntity tnt) {
        EntityDataMap metadata = new EntityDataMap();
        metadata.setFlag(EntityFlag.HAS_GRAVITY, true);
        metadata.setFlag(EntityFlag.HAS_COLLISION, true);
        metadata.setFlag(EntityFlag.IGNITED, true);
        metadata.setFlag(EntityFlag.NO_AI, true);
        metadata.put(EntityDataTypes.WIDTH, (float) (TntEntity.HALF_SIZE * 2));
        metadata.put(EntityDataTypes.HEIGHT, (float) TntEntity.HEIGHT);
        metadata.put(EntityDataTypes.FUSE_TIME, tnt.getFuse());

        AddEntityPacket packet = new AddEntityPacket();
        packet.setUniqueEntityId(tnt.getEntityId());
        packet.setRuntimeEntityId(tnt.getEntityId());
        packet.setIdentifier("minecraft:tnt");
        packet.setEntityType(LEGACY_ENTITY_TYPE);
        packet.setPosition(shownAt(tnt));
        packet.setMotion(tnt.getVelocity());
        packet.setRotation(Vector2f.ZERO);
        packet.setHeadRotation(0);
        packet.setBodyRotation(0);
        packet.setMetadata(metadata);
        return packet;
    }

    private static MoveEntityAbsolutePacket movePacket(TntEntity tnt) {
        MoveEntityAbsolutePacket packet = new MoveEntityAbsolutePacket();
        packet.setRuntimeEntityId(tnt.getEntityId());
        packet.setPosition(shownAt(tnt));
        packet.setRotation(Vector3f.ZERO);
        packet.setOnGround(false);
        return packet;
    }

    private SetEntityMotionPacket motionPacket(TntEntity tnt) {
        SetEntityMotionPacket packet = new SetEntityMotionPacket();
        packet.setRuntimeEntityId(tnt.getEntityId());
        packet.setMotion(tnt.getVelocity());
        packet.setTick(tick);
        return packet;
    }

    /** Re-sends the fuse every five ticks, as Nukkit does, so the client's flashing matches ours. */
    private SetEntityDataPacket fusePacket(TntEntity tnt) {
        EntityDataMap metadata = new EntityDataMap();
        metadata.put(EntityDataTypes.FUSE_TIME, tnt.getFuse());
        SetEntityDataPacket packet = new SetEntityDataPacket();
        packet.setRuntimeEntityId(tnt.getEntityId());
        packet.setMetadata(metadata);
        packet.setTick(tick);
        return packet;
    }

    private static RemoveEntityPacket removePacket(TntEntity tnt) {
        RemoveEntityPacket packet = new RemoveEntityPacket();
        packet.setUniqueEntityId(tnt.getEntityId());
        return packet;
    }
}
