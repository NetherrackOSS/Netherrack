package com.netherrack.server.world;

import com.netherrack.server.Netherrack;
import com.netherrack.server.block.Block;
import com.netherrack.server.block.BlockBreaking;
import com.netherrack.server.block.BlockDrops;
import com.netherrack.server.block.BlockID;
import com.netherrack.server.block.Blocks;
import com.netherrack.server.player.Player;
import com.netherrack.server.player.PlayerManager;
import com.netherrack.server.player.PlayerSurvival;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.protocol.bedrock.data.LevelEvent;
import org.cloudburstmc.protocol.bedrock.data.SoundEvent;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * What a primed block of TNT does when its fuse runs out. The shape of the blast follows
 * Cloudburst Nukkit: rays leave the centre on the surface of a 16&times;16&times;16 cube,
 * each with a random strength of 0.7 to 1.3 times the force, and lose both a little power
 * per step and more for every solid block they pass through. What's left at the far end is
 * broken; players nearby take damage and knockback scaled by distance and how much of them
 * the blast can see. A blast that starts in water is gentler: Nukkit's {@code isInsideOfWater}
 * check muffles its damage, and here it spares every block too, since Netherrack has no liquid
 * flow to refill a hole.
 * <p>
 * Netherrack has no blast-resistance table in its block data yet, so the resistances used
 * here are Nukkit's most important ones: bedrock can't be moved, obsidian and netherite hold
 * strongly, stone and its kin hold moderately, and everything else uses Nukkit's default of
 * one. TNT drops at Nukkit's 25% yield, with the few blocks that always drop kept.
 */
public final class Explosion {

    /** Grid resolution and step length Nukkit uses when tracing the blast. */
    private static final int RAYS = 16;
    private static final double STEP = 0.3;
    private static final double POWER_LOSS = STEP * 0.75;

    /** Nukkit's block resistances, for the blocks that matter most. */
    private static final double DEFAULT_RESISTANCE = 1;
    private static final double STONE_RESISTANCE = 30;
    private static final double OBSIDIAN_RESISTANCE = 6000;
    private static final double BEDROCK_RESISTANCE = 18_000_000;

    private static final Set<String> NO_RESISTANCE = Set.of(
            BlockID.AIR, BlockID.TNT, BlockID.UNDERWATER_TNT,
            BlockID.WATER, BlockID.FLOWING_WATER, BlockID.LAVA, BlockID.FLOWING_LAVA,
            BlockID.FIRE, BlockID.SOUL_FIRE);

    /**
     * Nukkit's liquids never drop themselves, and its flowing fluid would refill the space a
     * blast cleared. Netherrack has no liquid simulation yet, so a removed fluid would leave a
     * permanent hole: the blast spends its normal little bit of force crossing them, but leaves
     * water and lava where they are.
     */
    private static final Set<String> LIQUIDS = Set.of(
            BlockID.WATER, BlockID.FLOWING_WATER, BlockID.LAVA, BlockID.FLOWING_LAVA);

    private static final Set<String> UNBREAKABLE = Set.of(
            BlockID.BEDROCK, BlockID.INVISIBLE_BEDROCK, BlockID.BARRIER,
            BlockID.COMMAND_BLOCK, BlockID.CHAIN_COMMAND_BLOCK, BlockID.REPEATING_COMMAND_BLOCK);

    private static final Set<String> VERY_RESISTANT = Set.of(
            BlockID.OBSIDIAN, BlockID.CRYING_OBSIDIAN, BlockID.NETHERITE_BLOCK,
            BlockID.ANCIENT_DEBRIS, BlockID.END_PORTAL_FRAME);

    private static final Set<String> STONE_LIKE = Set.of(
            BlockID.STONE, BlockID.COBBLESTONE, BlockID.DEEPSLATE, BlockID.COBBLED_DEEPSLATE,
            BlockID.BLACKSTONE, BlockID.END_STONE, BlockID.STONE_BRICKS,
            BlockID.DEEPSLATE_BRICKS, BlockID.POLISHED_DEEPSLATE);

    private static final Set<String> ALWAYS_DROPS = Set.of(
            BlockID.DRAGON_EGG, BlockID.BEACON, BlockID.CONDUIT);

    private final Netherrack server;
    private final World world;
    private final PlayerManager players;
    private final Vector3f source;
    private final double size;
    private final Player igniter;
    private final Set<Vector3i> affected = new LinkedHashSet<>();

    public Explosion(Netherrack server, Vector3f source, double size, Player igniter) {
        this.server = server;
        this.world = server.getWorld();
        this.players = server.getPlayerManager();
        this.source = source;
        this.size = Math.max(0, size);
        this.igniter = igniter;
    }

    /** Runs the blast: block damage, drops and chain reactions first, then players and effects. */
    public void explode() {
        if (inWater()) {
            // Nukkit's Explosion.explodeA() checks whether an EntityExplosive is in water and
            // clears doesDamage. Netherrack extends that same water check to the block-breaking
            // phase: there's no liquid simulation here to pour a cleared space back in, so a
            // soaked blast only gets its sound and particles.
            showEffects();
            return;
        }
        collectBlocks();
        breakBlocks();
        damagePlayers();
        showEffects();
    }

    /** Whether the explosive sat in water, which muffles the whole blast. */
    private boolean inWater() {
        Block at = world.getBlock(source.getFloorX(), source.getFloorY(), source.getFloorZ());
        return at != null && (BlockID.WATER.equals(at.getIdentifier())
                || BlockID.FLOWING_WATER.equals(at.getIdentifier()));
    }

    /** Traces the surface rays and remembers the blocks that still have force when they end. */
    private void collectBlocks() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int i = 0; i < RAYS; i++) {
            for (int j = 0; j < RAYS; j++) {
                for (int k = 0; k < RAYS; k++) {
                    if (i != 0 && i != RAYS - 1 && j != 0 && j != RAYS - 1
                            && k != 0 && k != RAYS - 1) {
                        continue; // only the shell of the cube, as Nukkit does
                    }
                    double dx = i * 2d / (RAYS - 1) - 1;
                    double dy = j * 2d / (RAYS - 1) - 1;
                    double dz = k * 2d / (RAYS - 1) - 1;
                    double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (length == 0) {
                        continue;
                    }
                    dx = dx / length * STEP;
                    dy = dy / length * STEP;
                    dz = dz / length * STEP;

                    double px = source.getX();
                    double py = source.getY();
                    double pz = source.getZ();
                    double force = size * (random.nextInt(700, 1301) / 1000d);
                    while (force > 0) {
                        px += dx;
                        py += dy;
                        pz += dz;
                        int x = (int) Math.floor(px);
                        int y = (int) Math.floor(py);
                        int z = (int) Math.floor(pz);
                        if (y < Chunk.MIN_Y || y > Chunk.MAX_Y
                                || !world.isChunkLoaded(x >> 4, z >> 4)) {
                            break; // don't generate a new world just to explode into it
                        }
                        force -= POWER_LOSS;
                        Block block = world.getBlock(x, y, z);
                        if (block == null) {
                            continue; // air doesn't slow the blast or get broken by it
                        }
                        // Even blocks that don't resist at all, like TNT, stay in the path:
                        // Nukkit still breaks them, it just doesn't spend force doing so.
                        force -= (resistance(block) / 5 + 0.3) * STEP;
                        if (LIQUIDS.contains(block.getIdentifier())) {
                            continue; // no liquid item, and no way for Netherrack to refill it
                        }
                        if (force > 0) {
                            affected.add(Vector3i.from(x, y, z));
                        }
                    }
                }
            }
        }
    }

    /** Nukkit's blast resistance value for a block, using the closest known equivalent. */
    private static double resistance(Block block) {
        String id = block.getIdentifier();
        if (NO_RESISTANCE.contains(id)) {
            return 0;
        }
        if (UNBREAKABLE.contains(id)) {
            return BEDROCK_RESISTANCE;
        }
        if (VERY_RESISTANT.contains(id)) {
            return OBSIDIAN_RESISTANCE;
        }
        if (STONE_LIKE.contains(id)) {
            return STONE_RESISTANCE;
        }
        return DEFAULT_RESISTANCE;
    }

    /**
     * Removes the blocks the rays reached, dropping some of them, and lets other explosions
     * catch any TNT among them. A block that goes because what held it up went gets the same
     * treatment, as it does when a player breaks a block by hand.
     */
    private void breakBlocks() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        List<Vector3i> toBreak = new ArrayList<>();
        for (Vector3i at : affected) {
            Block block = world.getBlock(at.getX(), at.getY(), at.getZ());
            if (block == null) {
                continue;
            }
            if (BlockID.TNT.equals(block.getIdentifier())
                    || BlockID.UNDERWATER_TNT.equals(block.getIdentifier())) {
                world.setBlock(at.getX(), at.getY(), at.getZ(), null);
                players.broadcastBlock(at, Blocks.AIR);
                server.getTntEntities().primeFromExplosion(at, igniter);
            } else {
                toBreak.add(at);
            }
        }

        Map<Vector3i, BlockBreaking.Broken> broken = new LinkedHashMap<>();
        Set<Vector3i> changed = new LinkedHashSet<>(toBreak);
        List<BlockBreaking.Sound> sounds = new ArrayList<>();
        List<Vector3i> later = new ArrayList<>();
        for (Vector3i at : toBreak) {
            if (world.getBlock(at.getX(), at.getY(), at.getZ()) == null) {
                continue; // another blast or a support break already took it
            }
            BlockBreaking.Changes changes = BlockBreaking.breakBlock(world, at);
            for (BlockBreaking.Broken block : changes.broken()) {
                broken.putIfAbsent(block.position(), block);
                changed.add(block.position());
            }
            for (Vector3i reshaped : changes.reshaped()) {
                changed.add(reshaped);
            }
            sounds.addAll(changes.sounds());
            later.addAll(changes.later());
        }
        for (Vector3i at : changed) {
            players.broadcastBlock(at, blockAt(at));
        }
        for (BlockBreaking.Sound sound : sounds) {
            players.broadcastSound(sound.event(), center(sound.position()), sound.block());
        }
        for (BlockBreaking.Broken block : broken.values()) {
            drop(block, random);
        }
        updateLater(later);
    }

    /** Rolls Nukkit's 100 / force drop chance for a block the blast broke. */
    private void drop(BlockBreaking.Broken broken, ThreadLocalRandom random) {
        Block block = broken.block();
        Vector3i at = broken.position();
        if (BlockID.TNT.equals(block.getIdentifier())
                || BlockID.UNDERWATER_TNT.equals(block.getIdentifier())) {
            server.getTntEntities().primeFromExplosion(at, igniter);
            return;
        }
        boolean always = ALWAYS_DROPS.contains(block.getIdentifier())
                || block.getIdentifier().endsWith("_shulker_box")
                || block.getIdentifier().endsWith("_skull")
                || block.getIdentifier().endsWith("_head");
        double yield = 100 / size;
        if (!always && random.nextDouble() * 100 >= yield) {
            return;
        }
        for (ItemData item : BlockDrops.of(block, broken.blockEntity(), null, false)) {
            server.getItemEntities().dropFromBlock(at, item);
        }
    }

    /** A block that waited a tick to settle, such as scaffolding, gets the same broadcast and drops. */
    private void updateLater(List<Vector3i> later) {
        if (later.isEmpty()) {
            return;
        }
        server.getScheduler().schedule(1, () -> {
            BlockBreaking.Changes changes = BlockBreaking.updateLater(world, later);
            for (BlockBreaking.Broken broken : changes.broken()) {
                players.broadcastBlock(broken.position(), Blocks.AIR);
                drop(broken, ThreadLocalRandom.current());
            }
            for (Vector3i reshaped : changes.reshaped()) {
                players.broadcastBlock(reshaped, blockAt(reshaped));
            }
            for (BlockBreaking.Sound sound : changes.sounds()) {
                players.broadcastSound(sound.event(), center(sound.position()), sound.block());
            }
            updateLater(changes.later());
        });
    }

    /**
     * Hurts players within twice the force of the blast. Nukkit's damage grows with the
     * square of the impact and the amount of the player the blast can see, reaching 65 at a
     * direct hit from TNT's force of 4; knockback uses the same direction and impact.
     */
    private void damagePlayers() {
        double radius = size * 2;
        for (Player player : players.getPlayers()) {
            if (player.isDead()) {
                continue;
            }
            PlayerSurvival survival = player.getSurvival();
            if (survival == null) {
                continue;
            }
            Vector3f feet = player.getFeetPosition();
            Vector3f target = feet.add(0, 0.9, 0);
            double dx = target.getX() - source.getX();
            double dy = target.getY() - source.getY();
            double dz = target.getZ() - source.getZ();
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (distance > radius) {
                continue;
            }
            double exposure = exposure(target);
            double impact = (1 - distance / radius) * exposure;
            if (impact <= 0) {
                continue;
            }
            int damage = (int) (((impact * impact + impact) / 2) * 16 * size + 1);
            if (survival.damage(damage, PlayerSurvival.DamageCause.EXPLOSION)) {
                double length = Math.max(distance, 0.0001);
                Vector3f direction = Vector3f.from(
                        (float) (dx / length),
                        (float) (dy / length),
                        (float) (dz / length));
                survival.knockback(direction, (float) impact);
            }
        }
    }

    /** The unobstructed fraction of a player's box, sampled on Nukkit's 3&times;3&times;3 grid. */
    private double exposure(Vector3f target) {
        Block at = world.getBlock(target.getFloorX(), target.getFloorY(), target.getFloorZ());
        if (at != null && at.isSolid()) {
            return 1; // inside a block: there's nothing between the blast and the player
        }
        int clear = 0;
        for (int x = -1; x <= 1; x++) {
            for (int y = -1; y <= 1; y++) {
                for (int z = -1; z <= 1; z++) {
                    Vector3f point = target.add(x * 0.3, y * 0.6, z * 0.3);
                    if (!rayBlocked(source, point)) {
                        clear++;
                    }
                }
            }
        }
        return clear / 27d;
    }

    /** Whether a solid block stands between two points, stepped finely enough for walls. */
    private boolean rayBlocked(Vector3f from, Vector3f to) {
        double dx = to.getX() - from.getX();
        double dy = to.getY() - from.getY();
        double dz = to.getZ() - from.getZ();
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        int steps = Math.max(1, (int) Math.ceil(distance / 0.25));
        for (int step = 1; step < steps; step++) {
            double t = step / (double) steps;
            int x = (int) Math.floor(from.getX() + dx * t);
            int y = (int) Math.floor(from.getY() + dy * t);
            int z = (int) Math.floor(from.getZ() + dz * t);
            if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                continue;
            }
            Block block = world.getBlock(x, y, z);
            if (block != null && block.isSolid()) {
                return true;
            }
        }
        return false;
    }

    /** The explosion's flash and sound, shown to everyone who has the chunk it happened in. */
    private void showEffects() {
        players.broadcastLevelEvent(LevelEvent.PARTICLE_EXPLOSION, source, 0);
        players.broadcastSound(SoundEvent.EXPLODE, source, null);
    }

    private Block blockAt(Vector3i position) {
        Block block = world.getBlock(position.getX(), position.getY(), position.getZ());
        return block != null ? block : Blocks.AIR;
    }

    private static Vector3f center(Vector3i position) {
        return Vector3f.from(position.getX() + 0.5, position.getY() + 0.5, position.getZ() + 0.5);
    }
}
