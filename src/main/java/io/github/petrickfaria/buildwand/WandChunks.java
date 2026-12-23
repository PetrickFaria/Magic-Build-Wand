package io.github.petrickfaria.buildwand;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Holds a bounded window of temporary, non-persistent chunk tickets on the server thread. */
final class WandChunks implements AutoCloseable {
    private static final int MAX_TICKETS = 24;
    // A one-chunk margin lets placement and neighbor updates use adjacent blocks.
    private static final int TICKET_RADIUS = 1;
    private static final long LOAD_TIMEOUT = TimeUnit.SECONDS.toNanos(60);
    private static final DeferredRegister<TicketType> TYPES = DeferredRegister.create(Registries.TICKET_TYPE, BuildWand.ID);
    private static final DeferredHolder<TicketType, TicketType> TICKET = TYPES.register("operation",
        () -> new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING));
    private static final Map<ServerLevel, Long2IntOpenHashMap> USERS = new IdentityHashMap<>();

    private final ServerLevel level;
    private final LongLinkedOpenHashSet tickets = new LongLinkedOpenHashSet();
    private ChunkPos waiting;
    private long waitStarted;
    private boolean blocked;

    WandChunks(ServerLevel level) {
        this.level = level;
    }

    static void register(IEventBus modBus) {
        TYPES.register(modBus);
    }

    void newProbe() {
        blocked = false;
    }

    boolean ready(BlockPos pos) {
        int x = pos.getX() >> 4;
        int z = pos.getZ() >> 4;
        long key = ChunkPos.asLong(x, z);
        if (tickets.contains(key)) tickets.addAndMoveToLast(key);
        if (level.getChunkSource().getChunkNow(x, z) != null) {
            if (waiting != null && waiting.toLong() == key) waiting = null;
            return true;
        }
        blocked = true;
        if (waiting != null && waiting.toLong() == key) return false;
        if (tickets.addAndMoveToLast(key)) {
            Long2IntOpenHashMap users = USERS.computeIfAbsent(level, ignored -> new Long2IntOpenHashMap());
            if (users.addTo(key, 1) == 0) {
                level.getChunkSource().addTicketWithRadius(TICKET.get(), new ChunkPos(x, z), TICKET_RADIUS);
            }
            if (tickets.size() > MAX_TICKETS) release(tickets.removeFirstLong());
        }
        waiting = new ChunkPos(x, z);
        waitStarted = System.nanoTime();
        return false;
    }

    boolean waiting() {
        return blocked;
    }

    boolean timedOut() {
        return waiting() && System.nanoTime() - waitStarted >= LOAD_TIMEOUT;
    }

    @Override public void close() {
        while (!tickets.isEmpty()) release(tickets.removeFirstLong());
        waiting = null;
    }

    private void release(long key) {
        Long2IntOpenHashMap users = USERS.get(level);
        if (users.addTo(key, -1) == 1) {
            users.remove(key);
            level.getChunkSource().removeTicketWithRadius(TICKET.get(), new ChunkPos(key), TICKET_RADIUS);
            if (users.isEmpty()) USERS.remove(level);
        }
    }
}
