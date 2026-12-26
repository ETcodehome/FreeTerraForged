package etcodehome.freeterraforged.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record FlowFieldDebugTogglePayload() implements CustomPacketPayload {

	public static final FlowFieldDebugTogglePayload INSTANCE = new FlowFieldDebugTogglePayload();

	public static final Type<FlowFieldDebugTogglePayload> TYPE = new Type<>(
		ResourceLocation.fromNamespaceAndPath("freeterraforged", "flow_debug_toggle")
	);

	public static final StreamCodec<FriendlyByteBuf, FlowFieldDebugTogglePayload> CODEC = StreamCodec.unit(INSTANCE);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
