package etcodehome.freeterraforged.world.worldgen.noise.module;

import java.util.Arrays;

/**
 * Per-thread stack pool of reusable primitive {@code float[]} and {@code int[]} scratch buffers
 * for zero-allocation nested {@link Noise#computeBatch} and {@code Domain} batch evaluation.
 *
 * <p>Callers must pair {@link #mark()} with {@link #reset(int)} (or {@link #markInt()}/{@link #resetInt(int)})
 * in LIFO order.
 */
public final class NoiseBatchScratch {
	private static final ThreadLocal<NoiseBatchScratch> LOCAL = ThreadLocal.withInitial(NoiseBatchScratch::new);

	private float[][] floatPool = new float[16][];
	private int floatSp;

	private int[][] intPool = new int[8][];
	private int intSp;

	private NoiseBatchScratch() {
	}

	public static NoiseBatchScratch get() {
		return LOCAL.get();
	}

	public int mark() {
		return this.floatSp;
	}

	public float[] alloc(int minLength) {
		int idx = this.floatSp++;
		if (idx >= this.floatPool.length) {
			this.floatPool = Arrays.copyOf(this.floatPool, this.floatPool.length * 2);
		}
		float[] buf = this.floatPool[idx];
		if (buf == null || buf.length < minLength) {
			int cap = Math.max(minLength, 128);
			buf = new float[cap];
			this.floatPool[idx] = buf;
		}
		return buf;
	}

	public void reset(int mark) {
		this.floatSp = mark;
	}

	public int markInt() {
		return this.intSp;
	}

	public int[] allocInt(int minLength) {
		int idx = this.intSp++;
		if (idx >= this.intPool.length) {
			this.intPool = Arrays.copyOf(this.intPool, this.intPool.length * 2);
		}
		int[] buf = this.intPool[idx];
		if (buf == null || buf.length < minLength) {
			int cap = Math.max(minLength, 128);
			buf = new int[cap];
			this.intPool[idx] = buf;
		}
		return buf;
	}

	public void resetInt(int mark) {
		this.intSp = mark;
	}
}
