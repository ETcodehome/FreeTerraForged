package me.cortex.voxy.client;

import java.nio.file.Path;
import me.cortex.voxy.commonImpl.VoxyInstance;

public class VoxyClientInstance extends VoxyInstance {
	private VoxyClientInstance() {
		super(() -> true);
	}

	public Path getStorageBasePath() {
		throw new UnsupportedOperationException("Compile-only Voxy stub");
	}
}
