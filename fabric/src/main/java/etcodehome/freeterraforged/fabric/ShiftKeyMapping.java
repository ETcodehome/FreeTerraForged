package etcodehome.freeterraforged.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.chat.Component;

/**
 * Applies a default Shift modifier to Fabric's vanilla key-mapping implementation while allowing
 * players to rebind to any standalone key or unbind the shortcut cleanly.
 */
final class ShiftKeyMapping extends KeyMapping {
	ShiftKeyMapping(String name, InputConstants.Type type, int keyCode, String category) {
		super(name, type, keyCode, category);
	}

	boolean requiresShift() {
		return this.isDefault();
	}

	@Override
	public Component getTranslatedKeyMessage() {
		Component base = super.getTranslatedKeyMessage();
		return this.requiresShift()
			? Component.translatable("key.freeterraforged.shift", base)
			: base;
	}
}
