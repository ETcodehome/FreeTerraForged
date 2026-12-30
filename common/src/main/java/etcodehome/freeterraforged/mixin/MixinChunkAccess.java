package etcodehome.freeterraforged.mixin;

import java.lang.ref.SoftReference;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Mixin;
import org.jetbrains.annotations.Nullable;
import net.minecraft.world.level.chunk.ChunkAccess;
import etcodehome.freeterraforged.world.worldgen.IFlowFieldHolder;
import etcodehome.freeterraforged.world.worldgen.ChunkFlowField;
import etcodehome.freeterraforged.world.worldgen.IChunkCellsHolder;
import etcodehome.freeterraforged.world.worldgen.ISnowDecorationState;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.filter.ChunkFilterGrid;

@Mixin(ChunkAccess.class)
public abstract class MixinChunkAccess implements IFlowFieldHolder, IChunkCellsHolder, ISnowDecorationState {
	@Unique
	@Nullable
	private volatile ChunkFlowField freeterraforged$flowField;

	@Unique
	@Nullable
	private volatile SoftReference<Cell[]> freeterraforged$chunkCellsRef;

	@Unique
	private volatile int freeterraforged$clampedCellCountY = -1;

	@Unique
	private volatile boolean freeterraforged$snowPassStarted;

	@Override
	public ChunkFlowField freeterraforged$getFlowField() {
		return this.freeterraforged$flowField;
	}

	@Override
	public ChunkFlowField freeterraforged$getOrCreateFlowField() {
		ChunkFlowField current = this.freeterraforged$flowField;
		if (current != null) {
			return current;
		}
		synchronized (this) {
			current = this.freeterraforged$flowField;
			if (current == null) {
				current = new ChunkFlowField();
				this.freeterraforged$flowField = current;
			}
		}
		return current;
	}

	@Override
	@Nullable
	public Cell[] freeterraforged$getChunkCells() {
		SoftReference<Cell[]> ref = this.freeterraforged$chunkCellsRef;
		return ref != null ? ref.get() : null;
	}

	@Override
	public void freeterraforged$setChunkCells(Cell[] cells) {
		this.freeterraforged$chunkCellsRef = cells != null ? new SoftReference<>(cells) : null;
	}

	@Override
	public Cell[] freeterraforged$getOrCreateChunkCells(GeneratorContext context) {
		SoftReference<Cell[]> ref = this.freeterraforged$chunkCellsRef;
		Cell[] current = ref != null ? ref.get() : null;
		if (current != null) {
			return current;
		}
		synchronized (this) {
			ref = this.freeterraforged$chunkCellsRef;
			current = ref != null ? ref.get() : null;
			if (current == null) {
				ChunkAccess chunk = (ChunkAccess) (Object) this;
				current = context.filteredChunkCache.getFilteredChunk(chunk.getPos().x, chunk.getPos().z);
				this.freeterraforged$chunkCellsRef = new SoftReference<>(current);
			}
		}
		return current;
	}

	@Override
	public Cell freeterraforged$getCell(int localX, int localZ, GeneratorContext context) {
		Cell[] cells = this.freeterraforged$getOrCreateChunkCells(context);
		return cells[(localZ & 15) * 16 + (localX & 15)];
	}

	@Override
	public int freeterraforged$getClampedCellCountY() {
		return this.freeterraforged$clampedCellCountY;
	}

	@Override
	public void freeterraforged$setClampedCellCountY(int cellCountY) {
		this.freeterraforged$clampedCellCountY = cellCountY;
	}

	@Override
	public boolean freeterraforged$hasSnowPassStarted() {
		return this.freeterraforged$snowPassStarted;
	}

	@Override
	public void freeterraforged$markSnowPassStarted() {
		this.freeterraforged$snowPassStarted = true;
	}
}
