package etcodehome.freeterraforged.fabric;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import etcodehome.freeterraforged.client.debug.FlowFieldDebugRenderer;
import etcodehome.freeterraforged.client.voxy.FTFVoxyBridge;
import etcodehome.freeterraforged.fabric.network.FTFFabricClientNetworking;

public class FTFFabricClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        FTFFabricClientNetworking.init();
        FTFFabricPresetKeyMapping.register();
        FTFFabricPreviewKeyMapping.register();

        FTFVoxyBridge.initializeClient();
        ClientTickEvents.END_CLIENT_TICK.register(FTFVoxyBridge::onClientTick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> FTFVoxyBridge.onDisconnect());
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
                ClientCommandManager.literal("ftfvoxy")
                        .then(ClientCommandManager.literal("status").executes(ctx -> {
                            ctx.getSource().sendFeedback(Component.literal(FTFVoxyBridge.status()));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("regen").executes(ctx -> {
                            ctx.getSource().sendFeedback(Component.literal(FTFVoxyBridge.regen()));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("enable").executes(ctx -> {
                            ctx.getSource().sendFeedback(Component.literal(FTFVoxyBridge.setEnabled(true)));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("disable").executes(ctx -> {
                            ctx.getSource().sendFeedback(Component.literal(FTFVoxyBridge.setEnabled(false)));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("toggle").executes(ctx -> {
                            ctx.getSource().sendFeedback(Component.literal(FTFVoxyBridge.toggle()));
                            return 1;
                        }))
        ));

        Minecraft mc = Minecraft.getInstance();
        WorldRenderEvents.AFTER_TRANSLUCENT.register(context -> {
            FlowFieldDebugRenderer.render(
                    context.matrixStack(),
                    context.camera(),
                    mc.renderBuffers().bufferSource()
            );
        });
    }
}
