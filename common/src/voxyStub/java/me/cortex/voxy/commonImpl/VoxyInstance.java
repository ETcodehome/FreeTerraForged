package me.cortex.voxy.commonImpl;

import java.util.function.BooleanSupplier;

public abstract class VoxyInstance {
	public final BooleanSupplier savingServiceRateLimiter;

	protected VoxyInstance(BooleanSupplier savingServiceRateLimiter) {
		this.savingServiceRateLimiter = savingServiceRateLimiter;
	}
}
