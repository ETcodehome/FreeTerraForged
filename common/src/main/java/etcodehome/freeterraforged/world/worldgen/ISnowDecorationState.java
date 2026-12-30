package etcodehome.freeterraforged.world.worldgen;

/**
 * Tracks whether a chunk has already started its snow decoration pass ({@code SnowAndFreezeFeature}
 * or {@code DecorateSnowFeature}), enabling lock-free store-load synchronization when neighboring
 * chunks place overhanging tree canopies across chunk borders.
 */
public interface ISnowDecorationState {
	boolean freeterraforged$hasSnowPassStarted();

	void freeterraforged$markSnowPassStarted();
}
