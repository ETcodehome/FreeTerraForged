package etcodehome.freeterraforged.world.worldgen.biome;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import com.mojang.datafixers.util.Pair;
import net.minecraft.world.level.biome.Climate;

/**
 * Deterministic, thread-safe, zero-allocation-per-query spatial index over a {@link Climate.ParameterList}.
 *
 * <p>Vanilla {@link Climate.ParameterList#findValue(Climate.TargetPoint)} delegates to {@link Climate.RTree},
 * whose thread-local {@code lastResult} cache breaks distance ties in favor of whichever leaf was queried
 * previously on the calling thread. At shared parameter boundaries (for example {@code continentalness = -1100}
 * between {@code snowy_beach} and {@code snowy_taiga}), different threads or query orders can return different
 * biomes for the exact same {@link Climate.TargetPoint}.
 *
 * <p>This index always selects the exact lexicographic minimum {@code (fitnessDistance, originalListIndex)},
 * matching {@link Climate.ParameterList#findValueBruteForce(Climate.TargetPoint)} for every input regardless of
 * thread or query history, while preserving O(1) spatial-locality hits (via precomputed tie-free interior safe
 * boxes) and best-first flat-primitive R-Tree traversal on cache misses.
 */
public final class DeterministicParameterIndex<T> {
	private static final int CHILDREN_PER_NODE = 6;
	private static final int DIRECT_SCAN_THRESHOLD = 6;
	private static final int MRU_SLOTS = 4;

	private static final ThreadLocal<SearchState> SEARCH_STATE = ThreadLocal.withInitial(SearchState::new);

	private final Leaf<T>[] leaves;
	private final Node<T> root;
	private final int maxDepth;
	private final WeakReference<DeterministicParameterIndex<T>> selfRef = new WeakReference<>(this);

	private DeterministicParameterIndex(Leaf<T>[] leaves, Node<T> root, int maxDepth) {
		this.leaves = leaves;
		this.root = root;
		this.maxDepth = maxDepth;
	}

	public static <T> DeterministicParameterIndex<T> from(Climate.ParameterList<T> parameterList) {
		Objects.requireNonNull(parameterList, "parameterList");
		return from(parameterList.values());
	}

	@SuppressWarnings("unchecked")
	public static <T> DeterministicParameterIndex<T> from(List<Pair<Climate.ParameterPoint, T>> entries) {
		Objects.requireNonNull(entries, "entries");
		int count = entries.size();
		if (count == 0) {
			throw new IllegalArgumentException("Need at least one value to build a deterministic climate index");
		}
		Leaf<T>[] leaves = (Leaf<T>[]) new Leaf<?>[count];
		List<BuildNode<T>> buildNodes = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			Pair<Climate.ParameterPoint, T> entry = Objects.requireNonNull(entries.get(i), "entry");
			Climate.ParameterPoint point = Objects.requireNonNull(entry.getFirst(), "parameterPoint");
			long offset = point.offset();
			Leaf<T> leaf = new Leaf<>(
				point.temperature().min(), point.temperature().max(),
				point.humidity().min(), point.humidity().max(),
				point.continentalness().min(), point.continentalness().max(),
				point.erosion().min(), point.erosion().max(),
				point.depth().min(), point.depth().max(),
				point.weirdness().min(), point.weirdness().max(),
				offset * offset,
				i,
				entry.getSecond()
			);
			leaves[i] = leaf;
			buildNodes.add(new BuildNode<>(leaf, offset, offset));
		}

		if (count == 1) {
			leaves[0].initSafeBoxFromBounds();
			return new DeterministicParameterIndex<>(leaves, leaves[0], 1);
		}
		if (count <= DIRECT_SCAN_THRESHOLD) {
			SubTree<T> root = createSubTree(Arrays.asList(leaves));
			return new DeterministicParameterIndex<>(leaves, root, 2);
		}

		BuildNode<T> builtRoot = build(buildNodes);
		Node<T> root = builtRoot.node;
		int depth = computeDepth(root);
		computeSafeBoxes(root, leaves);
		return new DeterministicParameterIndex<>(leaves, root, depth);
	}

	public int size() {
		return this.leaves.length;
	}

	public T findValue(Climate.TargetPoint target) {
		Objects.requireNonNull(target, "target");
		Leaf<T>[] allLeaves = this.leaves;
		int count = allLeaves.length;
		if (count == 1) {
			return allLeaves[0].value;
		}
		final long t = target.temperature();
		final long h = target.humidity();
		final long c = target.continentalness();
		final long e = target.erosion();
		final long d = target.depth();
		final long w = target.weirdness();

		if (count <= DIRECT_SCAN_THRESHOLD) {
			return findDirect(allLeaves, t, h, c, e, d, w);
		}

		SearchState state = SEARCH_STATE.get();
		int lastIdx = state.getLastLeafIndex(this);
		Leaf<T> last = (lastIdx >= 0 && lastIdx < count) ? allLeaves[lastIdx] : null;
		if (last != null && last.containsSafe(t, h, c, e, d, w)) {
			return last.value;
		}

		state.ensureScratchCapacity(this.maxDepth * CHILDREN_PER_NODE);
		if (last != null) {
			state.bestLeaf = last;
			state.bestDist = last.distance(t, h, c, e, d, w);
			state.bestIndex = last.minIndex;
		} else {
			state.bestLeaf = null;
			state.bestDist = Long.MAX_VALUE;
			state.bestIndex = Integer.MAX_VALUE;
		}

		this.root.search(t, h, c, e, d, w, state, 0);
		@SuppressWarnings("unchecked")
		Leaf<T> found = (Leaf<T>) state.bestLeaf;
		state.bestLeaf = null;
		state.setLastLeafIndex(this, found.minIndex);
		return found.value;
	}

	private static <T> T findDirect(
		Leaf<T>[] leaves,
		long t,
		long h,
		long c,
		long e,
		long d,
		long w
	) {
		Leaf<T> best = leaves[0];
		long bestDist = best.distance(t, h, c, e, d, w);
		for (int i = 1; i < leaves.length; i++) {
			if (bestDist == 0L) {
				break;
			}
			Leaf<T> leaf = leaves[i];
			long dist = leaf.distance(t, h, c, e, d, w);
			if (dist < bestDist) {
				bestDist = dist;
				best = leaf;
			}
		}
		return best.value;
	}

	private static <T> BuildNode<T> build(List<BuildNode<T>> nodes) {
		int size = nodes.size();
		if (size == 1) {
			return nodes.get(0);
		}
		if (size <= CHILDREN_PER_NODE) {
			nodes.sort(Comparator.comparingLong(BuildNode::centerSum));
			List<Node<T>> childNodes = new ArrayList<>(size);
			long minOff = Long.MAX_VALUE;
			long maxOff = Long.MIN_VALUE;
			for (BuildNode<T> bn : nodes) {
				childNodes.add(bn.node);
				if (bn.minOffset < minOff) minOff = bn.minOffset;
				if (bn.maxOffset > maxOff) maxOff = bn.maxOffset;
			}
			return new BuildNode<>(createSubTree(childNodes), minOff, maxOff);
		}

		long bestCost = Long.MAX_VALUE;
		int bestDim = -1;
		List<List<BuildNode<T>>> bestBuckets = null;

		for (int dim = 0; dim < 7; dim++) {
			sortByDim(nodes, dim);
			List<List<BuildNode<T>>> buckets = bucketize(nodes);
			long totalCost = 0L;
			for (List<BuildNode<T>> bucket : buckets) {
				totalCost += bucketCost(bucket);
			}
			if (totalCost < bestCost) {
				bestCost = totalCost;
				bestDim = dim;
				bestBuckets = buckets;
			}
		}

		List<BuildNode<T>> builtChildren = new ArrayList<>(bestBuckets.size());
		for (List<BuildNode<T>> bucket : bestBuckets) {
			builtChildren.add(build(bucket));
		}
		sortByDim(builtChildren, bestDim);

		List<Node<T>> childNodes = new ArrayList<>(builtChildren.size());
		long minOff = Long.MAX_VALUE;
		long maxOff = Long.MIN_VALUE;
		for (BuildNode<T> bn : builtChildren) {
			childNodes.add(bn.node);
			if (bn.minOffset < minOff) minOff = bn.minOffset;
			if (bn.maxOffset > maxOff) maxOff = bn.maxOffset;
		}
		return new BuildNode<>(createSubTree(childNodes), minOff, maxOff);
	}

	private static <T> void sortByDim(List<BuildNode<T>> nodes, int dim) {
		nodes.sort((a, b) -> {
			if (dim == 6) {
				long va = Math.abs(a.minOffset + a.maxOffset);
				long vb = Math.abs(b.minOffset + b.maxOffset);
				int cmp = Long.compare(va, vb);
				return cmp != 0 ? cmp : Integer.compare(a.node.minIndex, b.node.minIndex);
			}
			double va = (double) a.node.min(dim) + (double) a.node.max(dim);
			double vb = (double) b.node.min(dim) + (double) b.node.max(dim);
			int cmp = Double.compare(va, vb);
			return cmp != 0 ? cmp : Integer.compare(a.node.minIndex, b.node.minIndex);
		});
	}

	private static <T> List<List<BuildNode<T>>> bucketize(List<BuildNode<T>> nodes) {
		int size = nodes.size();
		int step = (int) Math.pow(
			CHILDREN_PER_NODE,
			Math.floor(Math.log(size - 0.01D) / Math.log(CHILDREN_PER_NODE))
		);
		if (step < 1) {
			step = 1;
		}
		List<List<BuildNode<T>>> buckets = new ArrayList<>(CHILDREN_PER_NODE);
		List<BuildNode<T>> current = new ArrayList<>(Math.min(step, size));
		for (int i = 0; i < size; i++) {
			current.add(nodes.get(i));
			if (current.size() >= step) {
				buckets.add(current);
				current = new ArrayList<>(Math.min(step, size - i - 1));
			}
		}
		if (!current.isEmpty()) {
			buckets.add(current);
		}
		return buckets;
	}

	private static <T> long bucketCost(List<BuildNode<T>> bucket) {
		long minT = Long.MAX_VALUE, maxT = Long.MIN_VALUE;
		long minH = Long.MAX_VALUE, maxH = Long.MIN_VALUE;
		long minC = Long.MAX_VALUE, maxC = Long.MIN_VALUE;
		long minE = Long.MAX_VALUE, maxE = Long.MIN_VALUE;
		long minD = Long.MAX_VALUE, maxD = Long.MIN_VALUE;
		long minW = Long.MAX_VALUE, maxW = Long.MIN_VALUE;
		long minO = Long.MAX_VALUE, maxO = Long.MIN_VALUE;
		for (int i = 0; i < bucket.size(); i++) {
			BuildNode<T> bn = bucket.get(i);
			Node<T> n = bn.node;
			if (n.minT < minT) minT = n.minT;
			if (n.maxT > maxT) maxT = n.maxT;
			if (n.minH < minH) minH = n.minH;
			if (n.maxH > maxH) maxH = n.maxH;
			if (n.minC < minC) minC = n.minC;
			if (n.maxC > maxC) maxC = n.maxC;
			if (n.minE < minE) minE = n.minE;
			if (n.maxE > maxE) maxE = n.maxE;
			if (n.minD < minD) minD = n.minD;
			if (n.maxD > maxD) maxD = n.maxD;
			if (n.minW < minW) minW = n.minW;
			if (n.maxW > maxW) maxW = n.maxW;
			if (bn.minOffset < minO) minO = bn.minOffset;
			if (bn.maxOffset > maxO) maxO = bn.maxOffset;
		}
		return Math.abs(maxT - minT)
			+ Math.abs(maxH - minH)
			+ Math.abs(maxC - minC)
			+ Math.abs(maxE - minE)
			+ Math.abs(maxD - minD)
			+ Math.abs(maxW - minW)
			+ Math.abs(maxO - minO);
	}

	@SuppressWarnings("unchecked")
	private static <T> SubTree<T> createSubTree(List<Node<T>> children) {
		long minT = Long.MAX_VALUE, maxT = Long.MIN_VALUE;
		long minH = Long.MAX_VALUE, maxH = Long.MIN_VALUE;
		long minC = Long.MAX_VALUE, maxC = Long.MIN_VALUE;
		long minE = Long.MAX_VALUE, maxE = Long.MIN_VALUE;
		long minD = Long.MAX_VALUE, maxD = Long.MIN_VALUE;
		long minW = Long.MAX_VALUE, maxW = Long.MIN_VALUE;
		long minOffsetSq = Long.MAX_VALUE;
		int minIndex = Integer.MAX_VALUE;
		boolean allLeaves = true;

		Node<T>[] array = (Node<T>[]) new Node<?>[children.size()];
		for (int i = 0; i < children.size(); i++) {
			Node<T> child = children.get(i);
			array[i] = child;
			if (child.minT < minT) minT = child.minT;
			if (child.maxT > maxT) maxT = child.maxT;
			if (child.minH < minH) minH = child.minH;
			if (child.maxH > maxH) maxH = child.maxH;
			if (child.minC < minC) minC = child.minC;
			if (child.maxC > maxC) maxC = child.maxC;
			if (child.minE < minE) minE = child.minE;
			if (child.maxE > maxE) maxE = child.maxE;
			if (child.minD < minD) minD = child.minD;
			if (child.maxD > maxD) maxD = child.maxD;
			if (child.minW < minW) minW = child.minW;
			if (child.maxW > maxW) maxW = child.maxW;
			if (child.minOffsetSq < minOffsetSq) minOffsetSq = child.minOffsetSq;
			if (child.minIndex < minIndex) minIndex = child.minIndex;
			if (!(child instanceof Leaf<?>)) {
				allLeaves = false;
			}
		}
		if (allLeaves) {
			Arrays.sort(array, Comparator.comparingInt(node -> node.minIndex));
		}
		return new SubTree<>(
			minT, maxT, minH, maxH, minC, maxC, minE, maxE, minD, maxD, minW, maxW,
			minOffsetSq, minIndex, array, allLeaves
		);
	}

	private static <T> int computeDepth(Node<T> node) {
		if (node instanceof SubTree<T> sub) {
			int maxChild = 0;
			for (Node<T> child : sub.children) {
				int d = computeDepth(child);
				if (d > maxChild) {
					maxChild = d;
				}
			}
			return maxChild + 1;
		}
		return 1;
	}

	private static <T> void computeSafeBoxes(Node<T> root, Leaf<T>[] leaves) {
		for (Leaf<T> leaf : leaves) {
			if (leaf.minOffsetSq != 0L) {
				leaf.invalidateSafeBox();
				continue;
			}
			leaf.initSafeBoxFromBounds();
			if (leaf.minIndex > 0) {
				restrictSafeBox(root, leaf);
			}
		}
	}

	private static <T> void restrictSafeBox(Node<T> node, Leaf<T> target) {
		if (target.isSafeBoxEmpty() || node.minIndex >= target.minIndex || node.minOffsetSq > 0L) {
			return;
		}
		if (!node.intersectsSafeBox(target)) {
			return;
		}
		if (node instanceof SubTree<T> sub) {
			for (Node<T> child : sub.children) {
				restrictSafeBox(child, target);
				if (target.isSafeBoxEmpty()) {
					return;
				}
			}
			return;
		}
		Leaf<T> other = (Leaf<T>) node;
		if (other.value == target.value) {
			return;
		}
		target.excludeIntersectingEarlierLeaf(other);
	}

	static long axisDistance(long min, long max, long value) {
		long above = value - max;
		if (above > 0L) {
			return above;
		}
		long below = min - value;
		return Math.max(below, 0L);
	}

	private static final class BuildNode<T> {
		final Node<T> node;
		final long minOffset;
		final long maxOffset;

		BuildNode(Node<T> node, long minOffset, long maxOffset) {
			this.node = node;
			this.minOffset = minOffset;
			this.maxOffset = maxOffset;
		}

		long centerSum() {
			Node<T> n = this.node;
			return Math.abs((n.minT + n.maxT) >> 1)
				+ Math.abs((n.minH + n.maxH) >> 1)
				+ Math.abs((n.minC + n.maxC) >> 1)
				+ Math.abs((n.minE + n.maxE) >> 1)
				+ Math.abs((n.minD + n.maxD) >> 1)
				+ Math.abs((n.minW + n.maxW) >> 1)
				+ Math.abs((this.minOffset + this.maxOffset) >> 1);
		}
	}

	private abstract static class Node<T> {
		final long minT, maxT;
		final long minH, maxH;
		final long minC, maxC;
		final long minE, maxE;
		final long minD, maxD;
		final long minW, maxW;
		final long minOffsetSq;
		final int minIndex;

		Node(
			long minT, long maxT,
			long minH, long maxH,
			long minC, long maxC,
			long minE, long maxE,
			long minD, long maxD,
			long minW, long maxW,
			long minOffsetSq,
			int minIndex
		) {
			this.minT = minT;
			this.maxT = maxT;
			this.minH = minH;
			this.maxH = maxH;
			this.minC = minC;
			this.maxC = maxC;
			this.minE = minE;
			this.maxE = maxE;
			this.minD = minD;
			this.maxD = maxD;
			this.minW = minW;
			this.maxW = maxW;
			this.minOffsetSq = minOffsetSq;
			this.minIndex = minIndex;
		}

		final long distance(long t, long h, long c, long e, long d, long w) {
			long dt = axisDistance(this.minT, this.maxT, t);
			long dh = axisDistance(this.minH, this.maxH, h);
			long dc = axisDistance(this.minC, this.maxC, c);
			long de = axisDistance(this.minE, this.maxE, e);
			long dd = axisDistance(this.minD, this.maxD, d);
			long dw = axisDistance(this.minW, this.maxW, w);
			return dt * dt + dh * dh + dc * dc + de * de + dd * dd + dw * dw + this.minOffsetSq;
		}

		final boolean intersectsSafeBox(Leaf<?> target) {
			return this.maxT >= target.safeMinT && this.minT <= target.safeMaxT
				&& this.maxH >= target.safeMinH && this.minH <= target.safeMaxH
				&& this.maxC >= target.safeMinC && this.minC <= target.safeMaxC
				&& this.maxE >= target.safeMinE && this.minE <= target.safeMaxE
				&& this.maxD >= target.safeMinD && this.minD <= target.safeMaxD
				&& this.maxW >= target.safeMinW && this.minW <= target.safeMaxW;
		}

		final long min(int dim) {
			return switch (dim) {
				case 0 -> this.minT;
				case 1 -> this.minH;
				case 2 -> this.minC;
				case 3 -> this.minE;
				case 4 -> this.minD;
				default -> this.minW;
			};
		}

		final long max(int dim) {
			return switch (dim) {
				case 0 -> this.maxT;
				case 1 -> this.maxH;
				case 2 -> this.maxC;
				case 3 -> this.maxE;
				case 4 -> this.maxD;
				default -> this.maxW;
			};
		}

		abstract void search(long t, long h, long c, long e, long d, long w, SearchState state, int scratchOffset);
	}

	private static final class Leaf<T> extends Node<T> {
		final T value;
		long safeMinT, safeMaxT;
		long safeMinH, safeMaxH;
		long safeMinC, safeMaxC;
		long safeMinE, safeMaxE;
		long safeMinD, safeMaxD;
		long safeMinW, safeMaxW;

		Leaf(
			long minT, long maxT,
			long minH, long maxH,
			long minC, long maxC,
			long minE, long maxE,
			long minD, long maxD,
			long minW, long maxW,
			long offsetSq,
			int index,
			T value
		) {
			super(minT, maxT, minH, maxH, minC, maxC, minE, maxE, minD, maxD, minW, maxW, offsetSq, index);
			this.value = value;
			invalidateSafeBox();
		}

		void initSafeBoxFromBounds() {
			this.safeMinT = this.minT;
			this.safeMaxT = this.maxT;
			this.safeMinH = this.minH;
			this.safeMaxH = this.maxH;
			this.safeMinC = this.minC;
			this.safeMaxC = this.maxC;
			this.safeMinE = this.minE;
			this.safeMaxE = this.maxE;
			this.safeMinD = this.minD;
			this.safeMaxD = this.maxD;
			this.safeMinW = this.minW;
			this.safeMaxW = this.maxW;
		}

		void invalidateSafeBox() {
			this.safeMinT = 1L;
			this.safeMaxT = 0L;
		}

		boolean isSafeBoxEmpty() {
			return this.safeMinT > this.safeMaxT;
		}

		boolean containsSafe(long t, long h, long c, long e, long d, long w) {
			return t >= this.safeMinT && t <= this.safeMaxT
				&& h >= this.safeMinH && h <= this.safeMaxH
				&& c >= this.safeMinC && c <= this.safeMaxC
				&& e >= this.safeMinE && e <= this.safeMaxE
				&& d >= this.safeMinD && d <= this.safeMaxD
				&& w >= this.safeMinW && w <= this.safeMaxW;
		}

		void excludeIntersectingEarlierLeaf(Leaf<?> other) {
			int bestAxis = -1;
			boolean bestShrinkMin = false;
			long bestSpan = -1L;

			for (int axis = 0; axis < 6; axis++) {
				long sMin = safeMin(axis);
				long sMax = safeMax(axis);
				if (sMin >= sMax) {
					continue;
				}
				long span = sMax - sMin;
				if (other.max(axis) == sMin) {
					if (span > bestSpan) {
						bestSpan = span;
						bestAxis = axis;
						bestShrinkMin = true;
					}
				} else if (other.min(axis) == sMax) {
					if (span > bestSpan) {
						bestSpan = span;
						bestAxis = axis;
						bestShrinkMin = false;
					}
				}
			}

			if (bestAxis < 0) {
				invalidateSafeBox();
				return;
			}
			if (bestShrinkMin) {
				setSafeMin(bestAxis, safeMin(bestAxis) + 1L);
			} else {
				setSafeMax(bestAxis, safeMax(bestAxis) - 1L);
			}
		}

		private long safeMin(int axis) {
			return switch (axis) {
				case 0 -> this.safeMinT;
				case 1 -> this.safeMinH;
				case 2 -> this.safeMinC;
				case 3 -> this.safeMinE;
				case 4 -> this.safeMinD;
				default -> this.safeMinW;
			};
		}

		private long safeMax(int axis) {
			return switch (axis) {
				case 0 -> this.safeMaxT;
				case 1 -> this.safeMaxH;
				case 2 -> this.safeMaxC;
				case 3 -> this.safeMaxE;
				case 4 -> this.safeMaxD;
				default -> this.safeMaxW;
			};
		}

		private void setSafeMin(int axis, long value) {
			switch (axis) {
				case 0 -> this.safeMinT = value;
				case 1 -> this.safeMinH = value;
				case 2 -> this.safeMinC = value;
				case 3 -> this.safeMinE = value;
				case 4 -> this.safeMinD = value;
				default -> this.safeMinW = value;
			}
		}

		private void setSafeMax(int axis, long value) {
			switch (axis) {
				case 0 -> this.safeMaxT = value;
				case 1 -> this.safeMaxH = value;
				case 2 -> this.safeMaxC = value;
				case 3 -> this.safeMaxE = value;
				case 4 -> this.safeMaxD = value;
				default -> this.safeMaxW = value;
			}
		}

		@Override
		void search(long t, long h, long c, long e, long d, long w, SearchState state, int scratchOffset) {
			long dist = this.distance(t, h, c, e, d, w);
			long bestDist = state.bestDist;
			if (dist < bestDist || (dist == bestDist && this.minIndex < state.bestIndex)) {
				state.bestDist = dist;
				state.bestIndex = this.minIndex;
				state.bestLeaf = this;
			}
		}
	}

	private static final class SubTree<T> extends Node<T> {
		final Node<T>[] children;
		final boolean leafChildren;

		SubTree(
			long minT, long maxT,
			long minH, long maxH,
			long minC, long maxC,
			long minE, long maxE,
			long minD, long maxD,
			long minW, long maxW,
			long minOffsetSq,
			int minIndex,
			Node<T>[] children,
			boolean leafChildren
		) {
			super(minT, maxT, minH, maxH, minC, maxC, minE, maxE, minD, maxD, minW, maxW, minOffsetSq, minIndex);
			this.children = children;
			this.leafChildren = leafChildren;
		}

		@Override
		void search(long t, long h, long c, long e, long d, long w, SearchState state, int scratchOffset) {
			Node<T>[] nodes = this.children;
			int len = nodes.length;
			if (this.leafChildren) {
				long bestDist = state.bestDist;
				int bestIndex = state.bestIndex;
				for (int i = 0; i < len; i++) {
					Node<T> child = nodes[i];
					if (bestDist == 0L && child.minIndex >= bestIndex) {
						// Leaf children are sorted by ascending minIndex; none after this can beat distance 0.
						break;
					}
					long dist = child.distance(t, h, c, e, d, w);
					if (dist < bestDist || (dist == bestDist && child.minIndex < bestIndex)) {
						bestDist = dist;
						bestIndex = child.minIndex;
						state.bestDist = dist;
						state.bestIndex = bestIndex;
						state.bestLeaf = child;
					}
				}
				return;
			}

			long[] distBuf = state.scratchDists;
			int[] idxBuf = state.scratchChildIndices;
			int count = 0;
			long bestDist = state.bestDist;
			int bestIndex = state.bestIndex;
			for (int i = 0; i < len; i++) {
				Node<T> child = nodes[i];
				long dist = child.distance(t, h, c, e, d, w);
				if (dist < bestDist || (dist == bestDist && child.minIndex < bestIndex)) {
					int pos = scratchOffset + count;
					distBuf[pos] = dist;
					idxBuf[pos] = i;
					count++;
				}
			}
			if (count == 0) {
				return;
			}
			if (count == 1) {
				nodes[idxBuf[scratchOffset]].search(t, h, c, e, d, w, state, scratchOffset + CHILDREN_PER_NODE);
				return;
			}

			// Insertion-sort up to 6 candidate subtrees by ascending (distance, minIndex) so the closest
			// branch tightens the upper bound first and prunes suboptimal siblings.
			for (int i = 1; i < count; i++) {
				long keyDist = distBuf[scratchOffset + i];
				int keyChildIdx = idxBuf[scratchOffset + i];
				int keyMinIndex = nodes[keyChildIdx].minIndex;
				int j = i - 1;
				while (j >= 0) {
					long prevDist = distBuf[scratchOffset + j];
					int prevChildIdx = idxBuf[scratchOffset + j];
					if (prevDist < keyDist || (prevDist == keyDist && nodes[prevChildIdx].minIndex <= keyMinIndex)) {
						break;
					}
					distBuf[scratchOffset + j + 1] = prevDist;
					idxBuf[scratchOffset + j + 1] = prevChildIdx;
					j--;
				}
				distBuf[scratchOffset + j + 1] = keyDist;
				idxBuf[scratchOffset + j + 1] = keyChildIdx;
			}

			int nextScratch = scratchOffset + CHILDREN_PER_NODE;
			for (int i = 0; i < count; i++) {
				long candDist = distBuf[scratchOffset + i];
				Node<T> child = nodes[idxBuf[scratchOffset + i]];
				long curBestDist = state.bestDist;
				if (candDist < curBestDist || (candDist == curBestDist && child.minIndex < state.bestIndex)) {
					child.search(t, h, c, e, d, w, state, nextScratch);
				}
			}
		}
	}

	private static final class SearchState {
		@SuppressWarnings("unchecked")
		final WeakReference<DeterministicParameterIndex<?>>[] owners =
			(WeakReference<DeterministicParameterIndex<?>>[]) new WeakReference<?>[MRU_SLOTS];
		final int[] lastLeafIndices = new int[MRU_SLOTS];

		Object bestLeaf;
		long bestDist;
		int bestIndex;
		long[] scratchDists = new long[64];
		int[] scratchChildIndices = new int[64];

		SearchState() {
			Arrays.fill(this.lastLeafIndices, -1);
		}

		void ensureScratchCapacity(int required) {
			if (this.scratchDists.length < required) {
				int next = Math.max(required, this.scratchDists.length * 2);
				this.scratchDists = new long[next];
				this.scratchChildIndices = new int[next];
			}
		}

		int getLastLeafIndex(DeterministicParameterIndex<?> index) {
			WeakReference<DeterministicParameterIndex<?>> first = this.owners[0];
			if (first != null && first.get() == index) {
				return this.lastLeafIndices[0];
			}
			for (int i = 1; i < MRU_SLOTS; i++) {
				WeakReference<DeterministicParameterIndex<?>> ref = this.owners[i];
				if (ref != null && ref.get() == index) {
					int leafIdx = this.lastLeafIndices[i];
					for (int j = i; j > 0; j--) {
						this.owners[j] = this.owners[j - 1];
						this.lastLeafIndices[j] = this.lastLeafIndices[j - 1];
					}
					this.owners[0] = ref;
					this.lastLeafIndices[0] = leafIdx;
					return leafIdx;
				}
			}
			return -1;
		}

		@SuppressWarnings({"unchecked", "rawtypes"})
		void setLastLeafIndex(DeterministicParameterIndex<?> index, int leafIndex) {
			WeakReference<DeterministicParameterIndex<?>> first = this.owners[0];
			if (first != null && first.get() == index) {
				this.lastLeafIndices[0] = leafIndex;
				return;
			}
			for (int i = 1; i < MRU_SLOTS; i++) {
				WeakReference<DeterministicParameterIndex<?>> ref = this.owners[i];
				if (ref != null && ref.get() == index) {
					for (int j = i; j > 0; j--) {
						this.owners[j] = this.owners[j - 1];
						this.lastLeafIndices[j] = this.lastLeafIndices[j - 1];
					}
					this.owners[0] = ref;
					this.lastLeafIndices[0] = leafIndex;
					return;
				}
			}
			for (int j = MRU_SLOTS - 1; j > 0; j--) {
				this.owners[j] = this.owners[j - 1];
				this.lastLeafIndices[j] = this.lastLeafIndices[j - 1];
			}
			this.owners[0] = (WeakReference) index.selfRef;
			this.lastLeafIndices[0] = leafIndex;
		}
	}
}
