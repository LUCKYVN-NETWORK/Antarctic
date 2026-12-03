package me.stella.antarctic.light;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.Arrays;
import java.util.function.LongConsumer;

/**
 * Adaptive per-world tracker that detects rapidly mutating 16x16x16 chunk sections, coalesces their light-affecting
 * edits into bounded Tier-1 (deduplicated cell) or Tier-2 (bulk chunk) states while hot, and flushes them once the
 * region quiesces (or on a bounded periodic refresh for Tier-1).
 *
 * <p>Main-thread confined; zero NMS dependencies so it can be unit-tested standalone.
 */
public final class HotLightTracker {

    public static final int SECTION_COUNT = 16;
    public static final int HEIGHT_COLUMN_PROMOTE_THRESHOLD = 16;

    private static final long HOT_BIT = 1L << 48;
    private static final long COUNT_MASK = 0xFFFFL;
    private static final int COUNT_SHIFT = 32;
    private static final long TICK_MASK = 0xFFFFFFFFL;

    public interface Gate {
        int READY = 0;
        int UNLOADED_NEIGHBORS = 1;
        int GONE = 2;

        int check(long chunkKey);
    }

    public interface CellReplay {
        void accept(long chunkKey, int localX, int y, int localZ);
    }

    public interface HeightColumnReplay {
        void accept(long chunkKey, int localX, int localZ, int minY, int maxY);
    }

    public interface QuiesceCallback {
        void onQuiesced(long chunkKey, int clearedHotMask, int settledDirtyMask, boolean bulkPromoted);
    }

    public interface NeighborHandoff {
        void handoff(long chunkKey, int localX, int y, int localZ);
    }

    private static final class ChunkEntry {
        final long chunkKey;
        long firstHotTick;
        long lastMutationTick;
        long lastPeriodicFlushTick;
        int hotSectionMask;
        int dirtySectionMask;
        boolean bulkPromoted;
        IntOpenHashSet cells;
        long[] dirtyHeightColumns;
        int dirtyHeightColumnCount;
        int minHeightY = 256;
        int maxHeightY = -1;

        ChunkEntry(long chunkKey, long tick, boolean startBulk) {
            this.chunkKey = chunkKey;
            this.firstHotTick = tick;
            this.lastMutationTick = tick;
            this.lastPeriodicFlushTick = tick;
            this.bulkPromoted = startBulk;
            if (!startBulk) {
                this.cells = new IntOpenHashSet(16);
            }
        }
    }

    private final Long2ObjectOpenHashMap<ChunkEntry> entries = new Long2ObjectOpenHashMap<ChunkEntry>();
    private final int bulkThreshold;
    private final int maxTier1Cells;
    private int totalTier1Cells;
    private long[] keyScratch = new long[32];
    private int[] cellScratch = new int[256];

    public HotLightTracker(int bulkThreshold, int maxTier1Cells) {
        this.bulkThreshold = Math.max(1, bulkThreshold);
        this.maxTier1Cells = Math.max(1, maxTier1Cells);
    }

    /**
     * Records one light-affecting edit into {@code heat[sectionY]} and returns {@code true} if the section is now HOT.
     */
    public static boolean recordHeat(long[] heat, int sectionY, long tick, int windowTicks, int threshold) {
        if (sectionY < 0 || sectionY >= SECTION_COUNT) {
            return false;
        }
        long state = heat[sectionY];
        if ((state & HOT_BIT) != 0L) {
            return true;
        }
        int tick32 = (int) tick;
        int windowStart = (int) (state & TICK_MASK);
        int elapsed = tick32 - windowStart;
        int count;
        if (state == 0L || elapsed < 0 || elapsed >= windowTicks) {
            windowStart = tick32;
            count = 1;
        } else {
            count = (int) ((state >>> COUNT_SHIFT) & COUNT_MASK);
            if (count < 65535) {
                ++count;
            }
        }
        long next = (windowStart & TICK_MASK) | ((long) count << COUNT_SHIFT);
        if (count >= threshold) {
            heat[sectionY] = next | HOT_BIT;
            return true;
        }
        heat[sectionY] = next;
        return false;
    }

    public static boolean isSectionHot(long[] heat, int sectionY) {
        return heat != null && sectionY >= 0 && sectionY < SECTION_COUNT && (heat[sectionY] & HOT_BIT) != 0L;
    }

    public static void clearHotSections(long[] heat, int sectionMask) {
        if (heat == null || sectionMask == 0) {
            return;
        }
        int mask = sectionMask & 0xFFFF;
        while (mask != 0) {
            int bit = Integer.numberOfTrailingZeros(mask);
            heat[bit] = 0L;
            mask &= mask - 1;
        }
    }

    public static int packCell(int localX, int y, int localZ) {
        return (y & 255) << 8 | (localZ & 15) << 4 | (localX & 15);
    }

    public static int unpackX(int packed) {
        return packed & 15;
    }

    public static int unpackZ(int packed) {
        return (packed >>> 4) & 15;
    }

    public static int unpackY(int packed) {
        return (packed >>> 8) & 255;
    }

    private ChunkEntry getOrCreateEntry(long chunkKey, int sectionY, long tick) {
        ChunkEntry entry = this.entries.get(chunkKey);
        if (entry == null) {
            boolean startBulk = this.totalTier1Cells >= this.maxTier1Cells;
            entry = new ChunkEntry(chunkKey, tick, startBulk);
            this.entries.put(chunkKey, entry);
        } else {
            entry.lastMutationTick = tick;
        }
        if (sectionY >= 0 && sectionY < SECTION_COUNT) {
            int bit = 1 << sectionY;
            entry.hotSectionMask |= bit;
            entry.dirtySectionMask |= bit;
        }
        return entry;
    }

    private void promoteToBulk(ChunkEntry entry) {
        if (entry.bulkPromoted) {
            return;
        }
        if (entry.cells != null) {
            this.totalTier1Cells -= entry.cells.size();
            entry.cells = null;
        }
        entry.dirtyHeightColumns = null;
        entry.dirtyHeightColumnCount = 0;
        entry.minHeightY = 256;
        entry.maxHeightY = -1;
        entry.bulkPromoted = true;
    }

    public void recordMutation(long chunkKey, int localX, int y, int localZ, int sectionY, long tick) {
        if (y < 0 || y >= 256) {
            return;
        }
        ChunkEntry entry = this.getOrCreateEntry(chunkKey, sectionY, tick);
        if (entry.bulkPromoted) {
            return;
        }
        int packed = packCell(localX, y, localZ);
        if (entry.cells.add(packed)) {
            ++this.totalTier1Cells;
            if (entry.cells.size() > this.bulkThreshold || this.totalTier1Cells > this.maxTier1Cells) {
                this.promoteToBulk(entry);
            }
        }
    }

    public void recordHeightColumn(long chunkKey, int localX, int localZ, int oldHeight, int newHeight, int sectionY, long tick) {
        ChunkEntry entry = this.getOrCreateEntry(chunkKey, sectionY, tick);
        int lo = Math.max(0, Math.min(oldHeight, newHeight));
        int hi = Math.min(255, Math.max(oldHeight, newHeight));
        int minSec = lo >> 4;
        int maxSec = hi >> 4;
        for (int s = minSec; s <= maxSec; ++s) {
            entry.dirtySectionMask |= (1 << s);
        }
        if (entry.bulkPromoted) {
            return;
        }
        if (entry.dirtyHeightColumns == null) {
            entry.dirtyHeightColumns = new long[4];
        }
        int colIdx = ((localZ & 15) << 4) | (localX & 15);
        int word = colIdx >>> 6;
        long bit = 1L << (colIdx & 63);
        if ((entry.dirtyHeightColumns[word] & bit) == 0L) {
            entry.dirtyHeightColumns[word] |= bit;
            ++entry.dirtyHeightColumnCount;
        }
        if (lo < entry.minHeightY) {
            entry.minHeightY = lo;
        }
        if (hi > entry.maxHeightY) {
            entry.maxHeightY = hi;
        }
        if (entry.dirtyHeightColumnCount > HEIGHT_COLUMN_PROMOTE_THRESHOLD) {
            this.promoteToBulk(entry);
        }
    }

    public boolean isEmpty() {
        return this.entries.isEmpty();
    }

    public int trackedChunks() {
        return this.entries.size();
    }

    public int tier1CellCount() {
        return this.totalTier1Cells;
    }

    public boolean isChunkHot(long chunkKey) {
        if (this.entries.isEmpty()) {
            return false;
        }
        ChunkEntry entry = this.entries.get(chunkKey);
        return entry != null && entry.hotSectionMask != 0;
    }

    public boolean hasPending(long chunkKey) {
        return !this.entries.isEmpty() && this.entries.containsKey(chunkKey);
    }

    public int dirtySectionMask(long chunkKey) {
        if (this.entries.isEmpty()) {
            return 0;
        }
        ChunkEntry entry = this.entries.get(chunkKey);
        return entry != null ? entry.dirtySectionMask : 0;
    }

    public void clearChunk(long chunkKey) {
        ChunkEntry removed = this.entries.remove(chunkKey);
        if (removed != null && removed.cells != null) {
            this.totalTier1Cells -= removed.cells.size();
        }
    }

    public void clear() {
        this.entries.clear();
        this.totalTier1Cells = 0;
    }

    public void trim() {
        this.entries.trim(Math.max(16, this.entries.size() * 2));
    }

    public int drain(
            long currentTick,
            int settleDelayTicks,
            int maxDeferTicks,
            int cellBudget,
            Gate gate,
            CellReplay cellReplay,
            HeightColumnReplay heightReplay,
            QuiesceCallback quiesceCallback,
            LongArrayList bulkBatchOut,
            NeighborHandoff handoff,
            LongConsumer bulkHandoff) {
        int entryCount = this.entries.size();
        if (entryCount == 0) {
            return 0;
        }
        if (this.keyScratch.length < entryCount) {
            this.keyScratch = new long[Math.max(entryCount, this.keyScratch.length << 1)];
        }
        int keyLen = 0;
        for (long key : this.entries.keySet()) {
            this.keyScratch[keyLen++] = key;
        }

        int processed = 0;
        for (int idx = 0; idx < keyLen; ++idx) {
            long chunkKey = this.keyScratch[idx];
            ChunkEntry entry = this.entries.get(chunkKey);
            if (entry == null) {
                continue;
            }
            boolean quiesced = (currentTick - entry.lastMutationTick) >= settleDelayTicks;
            boolean periodicDue = !quiesced && maxDeferTicks > 0 && (currentTick - entry.lastPeriodicFlushTick) >= maxDeferTicks;
            if (!quiesced && !periodicDue) {
                continue;
            }

            int state = gate.check(chunkKey);
            if (state == Gate.GONE) {
                this.clearChunk(chunkKey);
                continue;
            }
            if (state == Gate.UNLOADED_NEIGHBORS) {
                if (quiesced) {
                    int hotMask = entry.hotSectionMask;
                    if (entry.bulkPromoted || entry.dirtyHeightColumnCount > 0) {
                        if (bulkHandoff != null) {
                            bulkHandoff.accept(chunkKey);
                        }
                    } else if (entry.cells != null && !entry.cells.isEmpty() && handoff != null) {
                        var it = entry.cells.iterator();
                        while (it.hasNext()) {
                            int packed = it.nextInt();
                            handoff.handoff(chunkKey, unpackX(packed), unpackY(packed), unpackZ(packed));
                        }
                    }
                    this.clearChunk(chunkKey);
                    if (quiesceCallback != null) {
                        quiesceCallback.onQuiesced(chunkKey, hotMask, 0, entry.bulkPromoted);
                    }
                }
                continue;
            }

            // Gate.READY
            if (entry.bulkPromoted) {
                if (quiesced) {
                    int hotMask = entry.hotSectionMask;
                    int dirtyMask = entry.dirtySectionMask;
                    if (bulkBatchOut != null) {
                        bulkBatchOut.add(chunkKey);
                    }
                    this.clearChunk(chunkKey);
                    if (quiesceCallback != null) {
                        quiesceCallback.onQuiesced(chunkKey, hotMask, dirtyMask, true);
                    }
                }
                continue;
            }

            if (processed >= cellBudget) {
                continue;
            }

            // Tier-1: drain height columns first, then deduplicated cells within remaining budget
            if (entry.dirtyHeightColumnCount > 0 && entry.dirtyHeightColumns != null) {
                int minY = Math.max(0, entry.minHeightY);
                int maxY = Math.min(255, entry.maxHeightY);
                int spanCost = Math.max(1, maxY - minY + 1);
                for (int w = 0; w < 4 && processed < cellBudget; ++w) {
                    long bits = entry.dirtyHeightColumns[w];
                    while (bits != 0L && processed < cellBudget) {
                        int b = Long.numberOfTrailingZeros(bits);
                        bits &= bits - 1L;
                        entry.dirtyHeightColumns[w] &= ~(1L << b);
                        --entry.dirtyHeightColumnCount;
                        int colIdx = (w << 6) | b;
                        int lx = colIdx & 15;
                        int lz = (colIdx >>> 4) & 15;
                        if (heightReplay != null && maxY >= minY) {
                            heightReplay.accept(chunkKey, lx, lz, minY, maxY);
                        }
                        processed += spanCost;
                    }
                }
                if (entry.dirtyHeightColumnCount == 0) {
                    entry.minHeightY = 256;
                    entry.maxHeightY = -1;
                }
            }

            int remaining = cellBudget - processed;
            if (remaining > 0 && entry.cells != null && !entry.cells.isEmpty()) {
                int take = Math.min(remaining, entry.cells.size());
                if (this.cellScratch.length < take) {
                    this.cellScratch = new int[Math.max(take, this.cellScratch.length << 1)];
                }
                int taken = 0;
                var it = entry.cells.iterator();
                while (it.hasNext() && taken < take) {
                    this.cellScratch[taken++] = it.nextInt();
                    it.remove();
                }
                this.totalTier1Cells -= taken;
                for (int i = 0; i < taken; ++i) {
                    int packed = this.cellScratch[i];
                    if (cellReplay != null) {
                        cellReplay.accept(chunkKey, unpackX(packed), unpackY(packed), unpackZ(packed));
                    }
                }
                processed += taken;
            }

            boolean empty = (entry.cells == null || entry.cells.isEmpty()) && entry.dirtyHeightColumnCount == 0;
            if (empty) {
                if (quiesced) {
                    int hotMask = entry.hotSectionMask;
                    int dirtyMask = entry.dirtySectionMask;
                    this.clearChunk(chunkKey);
                    if (quiesceCallback != null) {
                        quiesceCallback.onQuiesced(chunkKey, hotMask, dirtyMask, false);
                    }
                } else {
                    entry.lastPeriodicFlushTick = currentTick;
                }
            }
        }
        return processed;
    }
}
