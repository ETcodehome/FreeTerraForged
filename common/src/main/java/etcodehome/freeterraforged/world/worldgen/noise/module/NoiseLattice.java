package etcodehome.freeterraforged.world.worldgen.noise.module;

/** Coordinate handling for the 32-bit lattice hashes used by Perlin and Cubic noise. */
final class NoiseLattice {
    private static final float INT_LIMIT = 0x1.0p31F;
    private static final float HASH_PERIOD = 0x1.0p32F;

    private NoiseLattice() {}

    static boolean needsWrapping(float x, float y) {
        // Include -2^31 because the usual negative-coordinate floor subtracts one.
        return Math.abs(x) >= INT_LIMIT || Math.abs(y) >= INT_LIMIT;
    }

    static int wrappedIndex(float coordinate) {
        // Reduce before narrowing so the hash keeps the low 32 bits even beyond the long range.
        return (int) (long) Math.floor(coordinate % HASH_PERIOD);
    }

    static float offset(float coordinate, int index) {
        // A float this large has no fractional bits. The other axis may still have a fraction.
        return Math.abs(coordinate) >= INT_LIMIT ? 0.0F : coordinate - index;
    }
}
