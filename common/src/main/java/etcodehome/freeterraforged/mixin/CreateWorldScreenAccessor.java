package etcodehome.freeterraforged.mixin;

import java.nio.file.Path;

import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(CreateWorldScreen.class)
public interface CreateWorldScreenAccessor {
	@Accessor("recreated")
	boolean freeterraforged$isRecreated();

	@Accessor("tempDataPackDir")
	@Nullable
	Path freeterraforged$getTempDataPackDir();
}
