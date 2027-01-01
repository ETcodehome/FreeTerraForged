package etcodehome.freeterraforged.compat.reflowing;

import java.util.function.Supplier;

import dev.reflowing.api.v1.Reflowing;
import dev.reflowing.api.v1.WorldWork;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.platform.ModLoaderUtil;

/**
 * Tells Reflowing Core, where that optional mod is installed, what FTF is working on while a world opens. The core shows
 * it on the loading screen and counts it in its loading timer. Without the core the work simply runs.
 *
 * <p>This class names nothing from the Reflowing API outside of {@link Core}, so it is safe to load without that mod.</p>
 */
public final class LoadingReport {
	private static volatile boolean on = supported();

	private LoadingReport() {
	}

	/** Runs the work and has the core show it as {@code step}, a few plain words ("planning the rivers"). */
	public static <T> T during(String step, double usualSeconds, Supplier<T> work) {
		AutoCloseable report = on ? open(step, usualSeconds) : null;
		if (report == null) {
			return work.get();
		}
		try {
			return work.get();
		} finally {
			close(report);
		}
	}

	private static boolean supported() {
		try {
			return ModLoaderUtil.isLoaded(RiverHandover.MOD_ID) && Core.supported();
		} catch (RuntimeException | LinkageError failure) {
			return false;
		}
	}

	private static AutoCloseable open(String step, double usualSeconds) {
		try {
			return Core.open(step, usualSeconds);
		} catch (RuntimeException | LinkageError failure) {
			on = false;
			FTFCommon.LOGGER.warn("Could not report FTF's work to Reflowing Core", failure);
			return null;
		}
	}

	private static void close(AutoCloseable report) {
		try {
			report.close();
		} catch (Exception failure) {
			on = false;
		}
	}

	/** The calls into the Reflowing API. Loaded only when that mod is installed. */
	static final class Core {
		/** The API revision that brought {@code WorldWork}. */
		private static final int MIN_REVISION = 17;

		static boolean supported() {
			return Reflowing.api().revision() >= MIN_REVISION;
		}

		static AutoCloseable open(String step, double usualSeconds) {
			WorldWork work = WorldWork.begin("FreeTerraForged");
			work.step(step, 0.0, 1.0, usualSeconds);
			return work;
		}
	}
}
