package etcodehome.freeterraforged.fabric.network;

import etcodehome.freeterraforged.client.network.FTFClientPayloadHandler;
import etcodehome.freeterraforged.network.ActivePresetSnapshotPayload;
import etcodehome.freeterraforged.network.FlowFieldDebugTogglePayload;
import etcodehome.freeterraforged.network.FlowFieldSyncPayload;
import etcodehome.freeterraforged.network.FlowSettingsSyncPayload;
import etcodehome.freeterraforged.network.PreviewLocationPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

public class FTFFabricClientNetworking {

    public static void init() {
		ClientPlayNetworking.registerGlobalReceiver(ActivePresetSnapshotPayload.TYPE, (payload, context) ->
			context.client().execute(() -> FTFClientPayloadHandler.handleActivePresetSnapshot(payload))
		);
        ClientPlayNetworking.registerGlobalReceiver(FlowFieldSyncPayload.TYPE, (payload, context) ->
                context.client().execute(() ->
                        FTFClientPayloadHandler.handleFlowFieldSync(payload, context.player())
                )
		);
		ClientPlayNetworking.registerGlobalReceiver(FlowSettingsSyncPayload.TYPE, (payload, context) ->
				context.client().execute(() ->
						FTFClientPayloadHandler.handleFlowSettingsSync(payload, context.player())
				)
		);
		ClientPlayNetworking.registerGlobalReceiver(PreviewLocationPayload.TYPE, (payload, context) ->
			context.client().execute(() -> FTFClientPayloadHandler.handlePreviewLocation(payload))
		);
		ClientPlayNetworking.registerGlobalReceiver(FlowFieldDebugTogglePayload.TYPE, (payload, context) ->
			context.client().execute(() ->
				FTFClientPayloadHandler.handleFlowFieldDebugToggle(context.player())
			)
		);
    }
}
