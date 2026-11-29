package com.netherrack.server.world;

import com.netherrack.server.block.Block;
import com.netherrack.server.block.BlockID;
import com.netherrack.server.block.BlockShapes;
import com.netherrack.server.block.Blocks;
import com.netherrack.server.player.PlayerManager;
import org.cloudburstmc.math.vector.Vector3i;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Water and lava finding their way back into holes. Cloudburst Nukkit treats a liquid block as
 * a level from 0 (a source) to 7 (nearly spent), with the 8 bit marking liquid that is falling.
 * Sources keep spreading at a fixed tick rate; flowing liquid rechecks its neighbours, creeps
 * sideways with a rising level, drops with a fresh falling level, and dries up when nothing
 * feeds it. That is enough for a bucket, a broken block, or a lit TNT block to leave space which
 * the neighbouring fluid can refill before an eighty-tick fuse runs out.
 * <p>
 * Nukkit schedules one delayed update per position and coalesces neighbour notifications, so
 * this keeps a small due map instead of a chain of tasks. The delays are Nukkit's own: five
 * ticks for water, thirty for lava in the overworld. Hardening, fire spreading and currents
 * are not modelled yet; only the block states that players can actually see moving are.
 */
public final class LiquidFlow {

    private static final int HORIZONTAL_STEPS = 8;
    private static final int FALLING_BIT = 8;
    private static final int WATER_TICK_RATE = 5;
    private static final int LAVA_TICK_RATE = 30;

    private static final int[][] AROUND = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};

    private enum Kind {
        WATER, LAVA
    }

    /** A block read while no lock on the flow schedule is held, so chunk reads can't deadlock it. */
    private record Sample(Vector3i position, Block block) {
    }

    private final World world;
    private final PlayerManager players;
    private final Map<Vector3i, Long> due = new LinkedHashMap<>();
    private long tick;

    public LiquidFlow(World world, PlayerManager players) {
        this.world = world;
        this.players = players;
    }

    /**
     * Hears about a block change from the world. Nukkit's {@code updateAround} queues the six
     * neighbours when a block is rewritten; here only the ones that are already liquid need a
     * delayed tick. The changed position is queued too, so newly flowing liquid settles itself.
     */
    public void onBlockChanged(Vector3i position) {
        if (!loaded(position)) {
            return;
        }
        List<Sample> neighbours = new ArrayList<>(6);
        neighbours.add(new Sample(position, blockAt(position)));
        neighbours.add(new Sample(position.add(0, -1, 0), blockAt(position.add(0, -1, 0))));
        neighbours.add(new Sample(position.add(0, 1, 0), blockAt(position.add(0, 1, 0))));
        for (int[] direction : AROUND) {
            Vector3i neighbour = position.add(direction[0], 0, direction[1]);
            neighbours.add(new Sample(neighbour, blockAt(neighbour)));
        }
        synchronized (this) {
            for (Sample sample : neighbours) {
                schedule(sample.position(), sample.block());
            }
        }
    }

    /**
     * Resumes fluids that came back from disk. A saved source has no live block change to wake
     * it up, so without this a world restarted with water in it would show that water standing
     * still until something nearby changed. Nukkit restores liquid updates with its scheduled
     * ticks; here the loaded chunk's own blocks are enough to queue the same five- and
     * thirty-tick updates.
     */
    public void onChunkLoaded(Chunk chunk) {
        List<Sample> liquids = new ArrayList<>();
        synchronized (chunk) {
            for (int section = 0; section < Chunk.SUB_CHUNK_COUNT; section++) {
                SubChunk subChunk = chunk.getSubChunk(section);
                if (subChunk == null) {
                    continue;
                }
                BlockLayer layer = subChunk.getBlocks();
                for (int i = 0; i < BlockLayer.SIZE; i++) {
                    Block block = layer.get(i);
                    if (kindOf(block) == null) {
                        continue;
                    }
                    int x = (chunk.getChunkX() << 4) | (i >> 8);
                    int z = (chunk.getChunkZ() << 4) | ((i >> 4) & 15);
                    int y = ((section + Chunk.MIN_SUB_CHUNK_Y) << 4) + (i & 15);
                    liquids.add(new Sample(Vector3i.from(x, y, z), block));
                }
            }
        }
        synchronized (this) {
            for (Sample liquid : liquids) {
                schedule(liquid.position(), liquid.block());
            }
        }
    }

    /** Runs the liquid updates whose delay has elapsed. */
    public void tick() {
        List<Vector3i> ready = new ArrayList<>();
        synchronized (this) {
            tick++;
            Iterator<Map.Entry<Vector3i, Long>> iterator = due.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<Vector3i, Long> entry = iterator.next();
                if (entry.getValue() <= tick) {
                    ready.add(entry.getKey());
                    iterator.remove();
                }
            }
        }
        for (Vector3i position : ready) {
            if (!loaded(position)) {
                continue;
            }
            Block block = blockAt(position);
            if (kindOf(block) != null) {
                flow(position, block);
            }
        }
    }

    /** Queues one update per position, as Nukkit's block update scheduler does. */
    private synchronized void schedule(Vector3i position, Block block) {
        Kind kind = kindOf(block);
        if (kind == null || !loaded(position)) {
            return;
        }
        long when = tick + (kind == Kind.WATER ? WATER_TICK_RATE : LAVA_TICK_RATE);
        due.merge(position, Math.max(when, tick + 1), Math::min);
    }

    /**
     * One Nukkit-style liquid tick. Recalculate a flowing block's level from its neighbours first,
     * then let whatever is left fall and spread into the flowable space around it.
     */
    private void flow(Vector3i position, Block block) {
        Kind kind = kindOf(block);
        int depth = depthOf(block);

        if (depth > 0) {
            int smallest = -1;
            int sources = 0;
            for (int[] direction : AROUND) {
                Block neighbour = blockAt(position.add(direction[0], 0, direction[1]));
                if (kindOf(neighbour) != kind) {
                    continue;
                }
                int level = depthOf(neighbour);
                if (level == 0) {
                    sources++;
                } else if (level >= FALLING_BIT) {
                    level = 0;
                }
                if (smallest < 0 || level < smallest) {
                    smallest = level;
                }
            }
            int step = kind == Kind.WATER ? 1 : 2;
            int next = smallest < 0 ? -1 : smallest + step;
            if (next >= HORIZONTAL_STEPS) {
                next = -1;
            }
            Block above = blockAt(position.add(0, 1, 0));
            if (kindOf(above) == kind) {
                next = depthOf(above) | FALLING_BIT;
            }
            // Nukkit promotes flowing water back to a source when two sources and a floor
            // support it. Lava doesn't get that rule, which keeps its reach shorter.
            if (kind == Kind.WATER && sources >= 2 && next != 0) {
                Block below = blockAt(position.add(0, -1, 0));
                if (below != null && (below.isSolid() || below.getIdentifier().equals(BlockID.WATER)
                        && depthOf(below) == 0)) {
                    next = 0;
                }
            }
            if (next != depth) {
                if (next < 0) {
                    setState(position, null);
                    return;
                }
                setState(position, state(kind, next));
                depth = next;
            }
        }

        Vector3i below = position.add(0, -1, 0);
        if (canFlowInto(below, kind)) {
            setState(below, state(kind, depth | FALLING_BIT));
        }
        if (depth == 0 || !canFlowInto(below, kind)) {
            int sideways = depth >= FALLING_BIT ? 1 : depth + (kind == Kind.WATER ? 1 : 2);
            if (sideways < HORIZONTAL_STEPS) {
                Block flowing = state(kind, sideways);
                for (int[] direction : AROUND) {
                    Vector3i neighbour = position.add(direction[0], 0, direction[1]);
                    if (canFlowInto(neighbour, kind)) {
                        setState(neighbour, flowing);
                    }
                }
            }
        }
    }

    /** Air and replaceable decorations make room; solids and either kind of liquid do not. */
    private boolean canFlowInto(Vector3i position, Kind incoming) {
        if (!loaded(position)) {
            return false;
        }
        Block block = blockAt(position);
        if (block == null || block == Blocks.AIR) {
            return true;
        }
        if (kindOf(block) != null) {
            return false;
        }
        return BlockShapes.isReplaceable(block);
    }

    private void setState(Vector3i position, Block block) {
        if (!loaded(position)) {
            return;
        }
        world.setBlock(position.getX(), position.getY(), position.getZ(), block);
        players.broadcastBlock(position, block == null ? Blocks.AIR : block);
    }

    private boolean loaded(Vector3i position) {
        return world.isChunkLoaded(position.getX() >> 4, position.getZ() >> 4);
    }

    /** Reads a neighbour without accidentally generating a chunk just to tick a liquid. */
    private Block blockAt(Vector3i position) {
        return loaded(position)
                ? world.getBlock(position.getX(), position.getY(), position.getZ()) : null;
    }

    private static Kind kindOf(Block block) {
        if (block == null) {
            return null;
        }
        String identifier = block.getIdentifier();
        if (BlockID.WATER.equals(identifier) || BlockID.FLOWING_WATER.equals(identifier)) {
            return Kind.WATER;
        }
        if (BlockID.LAVA.equals(identifier) || BlockID.FLOWING_LAVA.equals(identifier)) {
            return Kind.LAVA;
        }
        return null;
    }

    private static int depthOf(Block block) {
        return block.getProperty("liquid_depth") instanceof Number depth ? depth.intValue() : 0;
    }

    private static Block state(Kind kind, int depth) {
        String identifier = depth == 0
                ? kind == Kind.WATER ? BlockID.WATER : BlockID.LAVA
                : kind == Kind.WATER ? BlockID.FLOWING_WATER : BlockID.FLOWING_LAVA;
        Block base = Blocks.byName(identifier);
        return base == null ? null : base.with("liquid_depth", depth);
    }
}
