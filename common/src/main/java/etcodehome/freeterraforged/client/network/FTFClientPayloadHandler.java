package etcodehome.freeterraforged.client.network;

import etcodehome.freeterraforged.client.debug.FlowFieldDebugRenderer;
import etcodehome.freeterraforged.network.ActivePresetSnapshotPayload;
import etcodehome.freeterraforged.network.FlowFieldSyncPayload;
import etcodehome.freeterraforged.network.FlowSettingsSyncPayload;
import etcodehome.freeterraforged.world.worldgen.IFlowFieldHolder;
import etcodehome.freeterraforged.world.worldgen.IFlowSettingsHolder;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.PresetPreviewScreen;
import etcodehome.freeterraforged.client.gui.screen.presetconfig.PresetViewScreen;
import etcodehome.freeterraforged.network.PresetSnapshotPurpose;
import etcodehome.freeterraforged.network.PreviewLocationPayload;
import etcodehome.freeterraforged.network.PreviewSnapshotPurpose;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

public class FTFClientPayloadHandler {
	static {
		ActivePresetSnapshotHandlers.register(PresetSnapshotPurpose.COPY, snapshot ->
			Minecraft.getInstance().keyboardHandler.setClipboard(snapshot.presetJson())
		);
		ActivePresetSnapshotHandlers.register(PresetSnapshotPurpose.VIEW, snapshot ->
			Minecraft.getInstance().setScreen(new PresetViewScreen(snapshot.presetJson(), snapshot.dimension()))
		);
		ActivePresetSnapshotHandlers.register(
			PreviewSnapshotPurpose.OPEN,
			snapshot -> Minecraft.getInstance().setScreen(PresetPreviewScreen.create(snapshot))
		);
	}

	public static void handleActivePresetSnapshot(ActivePresetSnapshotPayload payload) {
		ActivePresetSnapshotHandlers.handle(payload);
	}

    public static void handleFlowFieldSync(FlowFieldSyncPayload payload, Player player) {
        if (player != null && player.level() instanceof ClientLevel clientLevel) {
            ChunkAccess chunk = clientLevel.getChunk(payload.pos().x, payload.pos().z, ChunkStatus.FULL, false);
            if (chunk instanceof IFlowFieldHolder holder) {
                holder.freeterraforged$getOrCreateFlowField().loadRawGrid(payload.rawGrid());
			}
		}
	}

	public static void handleFlowSettingsSync(FlowSettingsSyncPayload payload, Player player) {
		if (player != null && player.level() instanceof ClientLevel clientLevel) {
			((IFlowSettingsHolder) clientLevel).freeterraforged$setFlowSettings(payload.settings());
		}
	}

	public static void handlePreviewLocation(PreviewLocationPayload payload) {
		PresetPreviewScreen.handleLocation(payload);
	}

	public static void handleFlowFieldDebugToggle(Player player) {
		if (player == null || !player.hasPermissions(2)) {
			return;
		}
		boolean enabled = FlowFieldDebugRenderer.toggle();
		Component message = enabled
			? Component.translatableWithFallback(
				"freeterraforged.commands.debug.flow.enabled",
				"Flow field debug rendering enabled."
			)
			: Component.translatableWithFallback(
				"freeterraforged.commands.debug.flow.disabled",
				"Flow field debug rendering disabled."
			);
		player.displayClientMessage(message, false);
	}
}
