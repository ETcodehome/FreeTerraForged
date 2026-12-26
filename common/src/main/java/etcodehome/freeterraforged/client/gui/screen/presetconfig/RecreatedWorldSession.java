package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.nio.file.Path;

import org.jetbrains.annotations.Nullable;

public interface RecreatedWorldSession {
	@Nullable
	String freeterraforged$getRecreatedWorldName();

	@Nullable
	Path freeterraforged$getRecreatedPresetPath();

	void freeterraforged$setRecreatedPresetPath(@Nullable Path path);
}
