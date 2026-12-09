package com.lld.socialmedia.trend;

/**
 * Hashes for the sketches. Fixed functions, not {@link String#hashCode()} alone (32 bits, weak in the low bits) and
 * not seeded per process: two servers, or two runs, must agree on every bit.
 */
final class Hashing {

    private Hashing() {
    }

    /** 64-bit FNV-1a over the UTF-16 chars, finished with MurmurHash3's fmix64 so every input bit moves every output bit. */
    static long hash64(String text) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < text.length(); i++) {
            hash ^= text.charAt(i);
            hash *= 0x100000001b3L;
        }
        return fmix64(hash);
    }

    /** A second, independent-enough hash; odd, so the multiples of it cover every slot of any table size. */
    static long second(long first) {
        return fmix64(first ^ 0x9E3779B97F4A7C15L) | 1;
    }

    /** The i-th of k index functions by double hashing (Kirsch and Mitzenmacher): g_i = h1 + i * h2 mod m. */
    static int index(long first, long second, int i, int size) {
        return (int) Long.remainderUnsigned(first + i * second, size);
    }

    private static long fmix64(long k) {
        k ^= k >>> 33;
        k *= 0xff51afd7ed558ccdL;
        k ^= k >>> 33;
        k *= 0xc4ceb9fe1a85ec53L;
        k ^= k >>> 33;
        return k;
    }
}
