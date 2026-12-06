package com.netherrack.server.entity;

import com.netherrack.server.Netherrack;
import com.netherrack.server.player.Player;
import com.netherrack.server.player.PlayerManager;
import com.netherrack.server.world.World;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.nbt.NbtMap;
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

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * All simple living mobs in the world. Mobs are spawned explicitly (no natural spawning yet)
 * and ticked on the server thread. Each client only sees mobs in chunks it has loaded.
 * <p>
 * Mobs are persisted in world storage by their identifier, so all supported mob types come
 * back after a restart.
 */
public class MobEntities {

    /** Mobs this far below the world are gone. */
    private static final int VOID_Y = -128;

    private final Netherrack server;
    private final World world;
    private final PlayerManager players;
    private final Map<Long, LivingMob> entities = new LinkedHashMap<>();
    private long tick;

    public MobEntities(Netherrack server, World world, PlayerManager players) {
        this.server = server;
        this.world = world;
        this.players = players;
    }

    /** Spawns a supported mob by identifier and shows it to nearby players. */
    public synchronized LivingMob spawn(String identifier, Vector3f position) {
        LivingMob entity = create(identifier, position);
        if (entity == null) {
            return null;
        }
        entities.put(entity.getEntityId(), entity);
        updateVisibility(entity);
        return entity;
    }

    /** Spawns a sniffer (compatibility helper). */
    public synchronized SnifferEntity spawnSniffer(Vector3f position) {
        LivingMob mob = spawn(SnifferEntity.IDENTIFIER, position);
        return mob instanceof SnifferEntity sniffer ? sniffer : null;
    }

    /** Spawns a cow. */
    public synchronized CowEntity spawnCow(Vector3f position) {
        LivingMob mob = spawn(CowEntity.IDENTIFIER, position);
        return mob instanceof CowEntity cow ? cow : null;
    }

    /** Loads persisted mobs from the world. Call before players join. */
    public synchronized void load() {
        entities.clear();
        for (NbtMap data : world.loadMobs()) {
            LivingMob entity = fromNbt(data);
            if (entity == null || entity.isDead()) {
                continue;
            }
            entities.put(entity.getEntityId(), entity);
        }
    }

    /** Saves live mobs to the world so they come back after a restart. */
    public synchronized void save() {
        List<NbtMap> data = new ArrayList<>(entities.size());
        for (LivingMob entity : entities.values()) {
            if (!entity.isDead()) {
                data.add(entity.toNbt());
            }
        }
        world.saveMobs(data);
    }

    public void tick() {
        tick++;
        synchronized (this) {
            Iterator<LivingMob> iterator = entities.values().iterator();
            while (iterator.hasNext()) {
                LivingMob mob = iterator.next();
                Vector3f position = mob.getPosition();
                if (position.getY() < VOID_Y) {
                    iterator.remove();
                    hideFromEveryone(mob);
                    continue;
                }
                if (mob.tickLife()) {
                    iterator.remove();
                    hideFromEveryone(mob);
                    continue;
                }
                if (!world.isChunkLoaded(position.getFloorX() >> 4, position.getFloorZ() >> 4)) {
                    continue;
                }
                if (mob.tick(world)) {
                    sendToShowing(mob, movePacket(mob));
                    sendToShowing(mob, motionPacket(mob));
                }
            }
            for (LivingMob mob : entities.values()) {
                updateVisibility(mob);
            }
        }
    }

    public synchronized LivingMob byEntityId(long entityId) {
        return entities.get(entityId);
    }

    /** Applies a melee hit to a mob and returns true if the hit actually landed. */
    public synchronized boolean attack(long entityId, int damage, Vector3f attackerPosition) {
        LivingMob mob = entities.get(entityId);
        if (mob == null || mob.isDead()) {
            return false;
        }
        if (!mob.hurt(damage, attackerPosition)) {
            return false;
        }
        sendToShowing(mob, entityEvent(mob, EntityEventType.HURT));
        sendToShowing(mob, motionPacket(mob));
        if (mob.isDead()) {
            sendToShowing(mob, entityEvent(mob, EntityEventType.DEATH));
        }
        return true;
    }

    public static String normalizeIdentifier(String id) {
        if (id == null) {
            return null;
        }
        String normalized = id.toLowerCase(Locale.ROOT).trim();
        if (normalized.isEmpty()) {
            return null;
        }
        if (!normalized.contains(":")) {
            normalized = "minecraft:" + normalized;
        }
        return normalized;
    }

    public static boolean isSupported(String identifier) {
        return SnifferEntity.IDENTIFIER.equals(identifier) || CowEntity.IDENTIFIER.equals(identifier);
    }

    private static LivingMob create(String identifier, Vector3f position) {
        String id = normalizeIdentifier(identifier);
        if (SnifferEntity.IDENTIFIER.equals(id)) {
            return new SnifferEntity(EntityIds.next(), position);
        }
        if (CowEntity.IDENTIFIER.equals(id)) {
            return new CowEntity(EntityIds.next(), position);
        }
        return null;
    }

    private static LivingMob fromNbt(NbtMap data) {
        if (data == null) {
            return null;
        }
        String id = normalizeIdentifier(data.getString("identifier", ""));
        if (SnifferEntity.IDENTIFIER.equals(id)) {
            return SnifferEntity.fromNbt(EntityIds.next(), data);
        }
        if (CowEntity.IDENTIFIER.equals(id)) {
            float x = data.getFloat("PosX", Float.NaN);
            float y = data.getFloat("PosY", Float.NaN);
            float z = data.getFloat("PosZ", Float.NaN);
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                return null;
            }
            return new CowEntity(EntityIds.next(), x, y, z, data.getFloat("Yaw", 0.0f), data.getInt("Health", 10));
        }
        return null;
    }

    /** Shows the mob to players whose clients have its chunk, and hides it as they leave. */
    private void updateVisibility(LivingMob mob) {
        for (Player player : players.getPlayers()) {
            boolean visible = player.canSee(mob.getPosition());
            if (visible && player.startShowing(mob.getEntityId())) {
                player.getSession().sendPacket(addPacket(mob));
            } else if (!visible && player.stopShowing(mob.getEntityId())) {
                player.getSession().sendPacket(removePacket(mob));
            }
        }
    }

    private void hideFromEveryone(LivingMob mob) {
        for (Player player : players.getPlayers()) {
            if (player.stopShowing(mob.getEntityId())) {
                player.getSession().sendPacket(removePacket(mob));
            }
        }
    }

    private void sendToShowing(LivingMob mob, BedrockPacket packet) {
        for (Player player : players.getPlayers()) {
            if (player.isShowing(mob.getEntityId())) {
                player.getSession().sendPacket(packet);
            }
        }
    }

    private static AddEntityPacket addPacket(LivingMob mob) {
        EntityDataMap metadata = new EntityDataMap();
        metadata.setFlag(EntityFlag.HAS_GRAVITY, true);
        metadata.setFlag(EntityFlag.HAS_COLLISION, true);
        metadata.put(EntityDataTypes.HEIGHT, (float) mob.getHeight());
        metadata.put(EntityDataTypes.WIDTH, (float) mob.getWidth());
        metadata.put(EntityDataTypes.SCALE, 1.0f);

        AddEntityPacket packet = new AddEntityPacket();
        packet.setUniqueEntityId(mob.getEntityId());
        packet.setRuntimeEntityId(mob.getEntityId());
        packet.setIdentifier(mob.getIdentifier());
        packet.setEntityType(0);
        packet.setPosition(mob.getPosition());
        packet.setMotion(mob.getVelocity());
        packet.setRotation(Vector2f.from(0, mob.getYaw()));
        packet.setHeadRotation(mob.getYaw());
        packet.setBodyRotation(mob.getYaw());
        packet.setMetadata(metadata);
        return packet;
    }

    private static MoveEntityAbsolutePacket movePacket(LivingMob mob) {
        MoveEntityAbsolutePacket packet = new MoveEntityAbsolutePacket();
        packet.setRuntimeEntityId(mob.getEntityId());
        packet.setPosition(mob.getPosition());
        packet.setRotation(Vector3f.from(0, mob.getYaw(), mob.getYaw()));
        packet.setOnGround(false);
        return packet;
    }

    private SetEntityMotionPacket motionPacket(LivingMob mob) {
        SetEntityMotionPacket packet = new SetEntityMotionPacket();
        packet.setRuntimeEntityId(mob.getEntityId());
        packet.setMotion(mob.getVelocity());
        packet.setTick(tick);
        return packet;
    }

    private static EntityEventPacket entityEvent(LivingMob mob, EntityEventType type) {
        EntityEventPacket packet = new EntityEventPacket();
        packet.setRuntimeEntityId(mob.getEntityId());
        packet.setType(type);
        packet.setData(0);
        return packet;
    }

    private static RemoveEntityPacket removePacket(LivingMob mob) {
        RemoveEntityPacket packet = new RemoveEntityPacket();
        packet.setUniqueEntityId(mob.getEntityId());
        return packet;
    }
}
