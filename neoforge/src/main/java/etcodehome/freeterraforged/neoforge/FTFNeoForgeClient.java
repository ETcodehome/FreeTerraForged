package etcodehome.freeterraforged.neoforge;

import etcodehome.freeterraforged.client.gui.screen.presetconfig.PresetConfigScreen;
import etcodehome.freeterraforged.client.voxy.FTFVoxyBridge;
import etcodehome.freeterraforged.data.worldgen.preset.FTFWorldPresets;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterPresetEditorsEvent;

class FTFNeoForgeClient {

	public static void registerPresetEditors(RegisterPresetEditorsEvent event) {
		event.register(FTFWorldPresets.FREETERRAFORGED, (screen, ctx) -> new PresetConfigScreen(screen));
	}

	static void onClientTick(ClientTickEvent.Post event) {
		FTFVoxyBridge.onClientTick(Minecraft.getInstance());
	}

	static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
		FTFVoxyBridge.onDisconnect();
	}

	static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
		event.getDispatcher().register(
				Commands.literal("ftfvoxy")
						.then(Commands.literal("status").executes(ctx -> {
							ctx.getSource().sendSuccess(() -> Component.literal(FTFVoxyBridge.status()), false);
							return 1;
						}))
						.then(Commands.literal("regen").executes(ctx -> {
							ctx.getSource().sendSuccess(() -> Component.literal(FTFVoxyBridge.regen()), false);
							return 1;
						}))
						.then(Commands.literal("enable").executes(ctx -> {
							ctx.getSource().sendSuccess(() -> Component.literal(FTFVoxyBridge.setEnabled(true)), false);
							return 1;
						}))
						.then(Commands.literal("disable").executes(ctx -> {
							ctx.getSource().sendSuccess(() -> Component.literal(FTFVoxyBridge.setEnabled(false)), false);
							return 1;
						}))
						.then(Commands.literal("toggle").executes(ctx -> {
							ctx.getSource().sendSuccess(() -> Component.literal(FTFVoxyBridge.toggle()), false);
							return 1;
						}))
		);
	}
}
