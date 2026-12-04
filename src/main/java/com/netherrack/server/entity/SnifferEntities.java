package com.netherrack.server.entity;

import com.netherrack.server.Netherrack;
import com.netherrack.server.player.Player;
import com.netherrack.server.player.PlayerManager;
import com.netherrack.server.world.World;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityEventType;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityFlag;
import org.cloudburstmc.protocol.bedrock.packet.AddEntityPacket;
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket;
import org.cloudburstmc.protocol.bedrock.packet.EntityEventPacket;
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket;
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket;
import org.cloudburstmc.protocol.bedrock.packet.SetEntityMotionPacket;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Every sniffer in the world. Sniffers are spawned explicitly for now (there is no natural
 * mob spawning yet) and then ticked on the server thread. Each client only sees the sniffers
 * in the chunks it has, the same visibility rule used for players and other entities.
 * <p>
 * The mob is in-memory only: a restart loses it, like primed TNT and dropped items. Keeping
 * the first mob ephemeral makes the initial implementation small and avoids inventing a mob
 * persistence format before the entity system settles.
 */
public class SnifferEntities {

    /** Sniffers this far below the world are gone. */
    private static final int VOID_Y = -128;

    private final Netherrack server;
    private final World world;
    private final PlayerManager players;
    private final Map<Long, SnifferEntity> entities = new LinkedHashMap<>();
    private long tick;

    public SnifferEntities(Netherrack server, World world, PlayerManager players) {
        this.server = server;
        this.world = world;
        this.players = players;
    }

    /** Spawns a sniffer at the given position and shows it to nearby players. */
    public synchronized SnifferEntity spawn(Vector3f position) {
        SnifferEntity entity = new SnifferEntity(EntityIds.next(), position);
        entities.put(entity.getEntityId(), entity);
        updateVisibility(entity);
        return entity;
    }

    /**
     * One server tick: moves sniffers, sends updates to viewers, and removes any that fell
     * out of the world. Movement is skipped when no player has the sniffer's chunk loaded,
     * so an unloaded mob doesn't keep its area alive.
     */
    public void tick() {
        tick++;
        synchronized (this) {
            Iterator<SnifferEntity> iterator = entities.values().iterator();
            while (iterator.hasNext()) {
                SnifferEntity sniffer = iterator.next();
                Vector3f position = sniffer.getPosition();
                if (position.getY() < VOID_Y) {
                    iterator.remove();
                    hideFromEveryone(sniffer);
                    continue;
                }
                if (sniffer.tickLife()) {
                    iterator.remove();
                    hideFromEveryone(sniffer);
                    continue;
                }
                if (!world.isChunkLoaded(position.getFloorX() >> 4, position.getFloorZ() >> 4)) {
                    continue;
                }
                if (sniffer.tick(world)) {
                    sendToShowing(sniffer, movePacket(sniffer));
                    sendToShowing(sniffer, motionPacket(sniffer));
                }
            }
            for (SnifferEntity sniffer : entities.values()) {
                updateVisibility(sniffer);
            }
        }
    }

    public synchronized SnifferEntity byEntityId(long entityId) {
        return entities.get(entityId);
    }

    /** Applies a melee hit to a sniffer and returns true if it was a live sniffer. */
    public synchronized boolean attack(long entityId, int damage, Vector3f attackerPosition) {
        SnifferEntity sniffer = entities.get(entityId);
        if (sniffer == null || sniffer.isDead()) {
            return false;
        }
        sniffer.hurt(damage, attackerPosition);
        sendToShowing(sniffer, entityEvent(sniffer, EntityEventType.HURT));
        sendToShowing(sniffer, motionPacket(sniffer));
        if (sniffer.isDead()) {
            sendToShowing(sniffer, entityEvent(sniffer, EntityEventType.DEATH));
        }
        return true;
    }

    /** Shows the sniffer to players whose clients have its chunk, and hides it as they leave. */
    private void updateVisibility(SnifferEntity sniffer) {
        for (Player player : players.getPlayers()) {
            boolean visible = player.canSee(sniffer.getPosition());
            if (visible && player.startShowing(sniffer.getEntityId())) {
                player.getSession().sendPacket(addPacket(sniffer));
            } else if (!visible && player.stopShowing(sniffer.getEntityId())) {
                player.getSession().sendPacket(removePacket(sniffer));
            }
        }
    }

    private void hideFromEveryone(SnifferEntity sniffer) {
        for (Player player : players.getPlayers()) {
            if (player.stopShowing(sniffer.getEntityId())) {
                player.getSession().sendPacket(removePacket(sniffer));
            }
        }
    }

    private void sendToShowing(SnifferEntity sniffer, BedrockPacket packet) {
        for (Player player : players.getPlayers()) {
            if (player.isShowing(sniffer.getEntityId())) {
                player.getSession().sendPacket(packet);
            }
        }
    }

    private static AddEntityPacket addPacket(SnifferEntity sniffer) {
        EntityDataMap metadata = new EntityDataMap();
        metadata.setFlag(EntityFlag.HAS_GRAVITY, true);
        metadata.setFlag(EntityFlag.HAS_COLLISION, true);
        metadata.put(EntityDataTypes.HEIGHT, (float) SnifferEntity.HEIGHT);
        metadata.put(EntityDataTypes.WIDTH, (float) (SnifferEntity.HALF_SIZE * 2));
        metadata.put(EntityDataTypes.SCALE, 1.0f);

        AddEntityPacket packet = new AddEntityPacket();
        packet.setUniqueEntityId(sniffer.getEntityId());
        packet.setRuntimeEntityId(sniffer.getEntityId());
        packet.setIdentifier("minecraft:sniffer");
        packet.setEntityType(0);
        packet.setPosition(sniffer.getPosition());
        packet.setMotion(sniffer.getVelocity());
        packet.setRotation(Vector2f.from(0, sniffer.getYaw()));
        packet.setHeadRotation(sniffer.getYaw());
        packet.setBodyRotation(sniffer.getYaw());
        packet.setMetadata(metadata);
        return packet;
    }

    private static MoveEntityAbsolutePacket movePacket(SnifferEntity sniffer) {
        MoveEntityAbsolutePacket packet = new MoveEntityAbsolutePacket();
        packet.setRuntimeEntityId(sniffer.getEntityId());
        packet.setPosition(sniffer.getPosition());
        packet.setRotation(Vector3f.from(0, sniffer.getYaw(), sniffer.getYaw()));
        packet.setOnGround(false);
        return packet;
    }

    private SetEntityMotionPacket motionPacket(SnifferEntity sniffer) {
        SetEntityMotionPacket packet = new SetEntityMotionPacket();
        packet.setRuntimeEntityId(sniffer.getEntityId());
        packet.setMotion(sniffer.getVelocity());
        packet.setTick(tick);
        return packet;
    }

    private static EntityEventPacket entityEvent(SnifferEntity sniffer, EntityEventType type) {
        EntityEventPacket packet = new EntityEventPacket();
        packet.setRuntimeEntityId(sniffer.getEntityId());
        packet.setType(type);
        packet.setData(0);
        return packet;
    }

    private static RemoveEntityPacket removePacket(SnifferEntity sniffer) {
        RemoveEntityPacket packet = new RemoveEntityPacket();
        packet.setUniqueEntityId(sniffer.getEntityId());
        return packet;
    }
}
