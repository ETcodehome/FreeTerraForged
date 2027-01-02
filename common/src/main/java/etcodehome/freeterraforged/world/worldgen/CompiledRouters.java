package etcodehome.freeterraforged.world.worldgen;

import java.lang.reflect.Method;

import net.minecraft.world.level.levelgen.NoiseRouter;

/** Finds the readable router behind one compiled by C2ME's density-function compiler ({@code opts-dfc}). */
public final class CompiledRouters {
	private static final Method SOURCE = find();

	private CompiledRouters() {
	}

	/** The router the given one was compiled from, or the given one when it was not compiled. */
	public static NoiseRouter source(NoiseRouter router) {
		if (router == null || SOURCE == null) {
			return router;
		}
		try {
			return SOURCE.invoke(router) instanceof NoiseRouter source ? source : router;
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			return router;
		}
	}

	private static Method find() {
		for (Method method : NoiseRouter.class.getMethods()) {
			if (method.getName().equals("c2me$getOriginalNoiseRouter") && method.getParameterCount() == 0) {
				return method;
			}
		}
		return null;
	}
}
