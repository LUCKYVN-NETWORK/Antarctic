package me.stella.antarctic.spatial;

/**
 * Compact 4096-bit (512-byte) spatial occupancy bitmap for a single 16x16x16 ChunkSection.
 * Layout: 4 longs per Y-layer ((y << 2) | (z >> 2)), 4 Z-rows of 16 X-bits per long (((z & 3) << 4) | x).
 * Enables O(1) bitwise box existence and capped population-count queries via AND / POPCNT.
 */
public final class SectionBitMap {

    public static final int WORD_COUNT = 64;
    private static final long X_BROADCAST = 0x0001_0001_0001_0001L;
    private static final long[] Z_RANGE_MASK = new long[16];

    static {
        for (int rz0 = 0; rz0 < 4; ++rz0) {
            for (int rz1 = rz0; rz1 < 4; ++rz1) {
                long mask = 0L;
                for (int r = rz0; r <= rz1; ++r) {
                    mask |= 0xFFFFL << (r << 4);
                }
                Z_RANGE_MASK[(rz0 << 2) | rz1] = mask;
            }
        }
    }

    private final long[] words = new long[WORD_COUNT];
    private int count;

    public boolean set(int x, int y, int z) {
        int wordIdx = ((y & 15) << 2) | ((z & 15) >> 2);
        long bit = 1L << (((z & 3) << 4) | (x & 15));
        long prev = this.words[wordIdx];
        if ((prev & bit) != 0L) {
            return false;
        }
        this.words[wordIdx] = prev | bit;
        ++this.count;
        return true;
    }

    public boolean clear(int x, int y, int z) {
        int wordIdx = ((y & 15) << 2) | ((z & 15) >> 2);
        long bit = 1L << (((z & 3) << 4) | (x & 15));
        long prev = this.words[wordIdx];
        if ((prev & bit) == 0L) {
            return false;
        }
        this.words[wordIdx] = prev & ~bit;
        --this.count;
        return true;
    }

    public boolean get(int x, int y, int z) {
        int wordIdx = ((y & 15) << 2) | ((z & 15) >> 2);
        long bit = 1L << (((z & 3) << 4) | (x & 15));
        return (this.words[wordIdx] & bit) != 0L;
    }

    public int count() {
        return this.count;
    }

    public boolean isEmpty() {
        return this.count <= 0;
    }

    public long getWord(int y, int zWord) {
        return this.words[((y & 15) << 2) | (zWord & 3)];
    }

    public static long computeRowMask(int x0, int x1, int rz0, int rz1) {
        long xMask4 = (((1L << (x1 - x0 + 1)) - 1L) << x0) * X_BROADCAST;
        return xMask4 & Z_RANGE_MASK[(rz0 << 2) | rz1];
    }

    /**
     * Returns true if any set bit exists inside the inclusive local box [x0..x1] x [y0..y1] x [z0..z1].
     * Callers must supply coordinates in [0..15] with x0 <= x1, y0 <= y1, z0 <= z1.
     */
    public boolean anyInBox(int x0, int y0, int z0, int x1, int y1, int z1) {
        long xMask4 = (((1L << (x1 - x0 + 1)) - 1L) << x0) * X_BROADCAST;
        int w0 = z0 >> 2;
        int w1 = z1 >> 2;
        if (w0 == w1) {
            long mask = xMask4 & Z_RANGE_MASK[((z0 & 3) << 2) | (z1 & 3)];
            for (int y = y0; y <= y1; ++y) {
                if ((this.words[(y << 2) | w0] & mask) != 0L) {
                    return true;
                }
            }
            return false;
        }

        long firstMask = xMask4 & Z_RANGE_MASK[((z0 & 3) << 2) | 3];
        long lastMask = xMask4 & Z_RANGE_MASK[z1 & 3];
        for (int y = y0; y <= y1; ++y) {
            int base = y << 2;
            if ((this.words[base | w0] & firstMask) != 0L) {
                return true;
            }
            for (int w = w0 + 1; w < w1; ++w) {
                if ((this.words[base | w] & xMask4) != 0L) {
                    return true;
                }
            }
            if ((this.words[base | w1] & lastMask) != 0L) {
                return true;
            }
        }
        return false;
    }

    /**
     * Counts set bits inside the inclusive local box [x0..x1] x [y0..y1] x [z0..z1], stopping early once cap is reached.
     * Callers must supply coordinates in [0..15] with x0 <= x1, y0 <= y1, z0 <= z1.
     */
    public int countInBox(int x0, int y0, int z0, int x1, int y1, int z1, int cap) {
        if (cap <= 0 || this.count == 0) {
            return 0;
        }
        long xMask4 = (((1L << (x1 - x0 + 1)) - 1L) << x0) * X_BROADCAST;
        int w0 = z0 >> 2;
        int w1 = z1 >> 2;
        int total = 0;

        if (w0 == w1) {
            long mask = xMask4 & Z_RANGE_MASK[((z0 & 3) << 2) | (z1 & 3)];
            for (int y = y0; y <= y1; ++y) {
                total += Long.bitCount(this.words[(y << 2) | w0] & mask);
                if (total >= cap) {
                    return total;
                }
            }
            return total;
        }

        long firstMask = xMask4 & Z_RANGE_MASK[((z0 & 3) << 2) | 3];
        long lastMask = xMask4 & Z_RANGE_MASK[z1 & 3];
        for (int y = y0; y <= y1; ++y) {
            int base = y << 2;
            total += Long.bitCount(this.words[base | w0] & firstMask);
            if (total >= cap) {
                return total;
            }
            for (int w = w0 + 1; w < w1; ++w) {
                total += Long.bitCount(this.words[base | w] & xMask4);
                if (total >= cap) {
                    return total;
                }
            }
            total += Long.bitCount(this.words[base | w1] & lastMask);
            if (total >= cap) {
                return total;
            }
        }
        return total;
    }
}
