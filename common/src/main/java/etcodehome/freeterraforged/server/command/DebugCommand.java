package etcodehome.freeterraforged.server.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.network.FlowFieldDebugTogglePayload;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerPlayer;

/** Operator-only debug commands for FreeTerraForged. */
public final class DebugCommand {
	private static final String KEY = FTFCommon.MOD_ID + ".commands.debug.";
	private static final SimpleCommandExceptionType ERROR_PLAYER_ONLY = new SimpleCommandExceptionType(
		Component.translatableWithFallback(KEY + "player_only", "This command can only be used by a player")
	);

	private DebugCommand() {
	}

	public static LiteralArgumentBuilder<CommandSourceStack> build() {
		return Commands.literal("debug")
			.requires(source -> source.hasPermission(2))
			.then(Commands.literal("flow")
				.requires(source -> source.hasPermission(2))
				.executes(context -> toggleFlowDebug(context.getSource()))
			);
	}

	private static int toggleFlowDebug(CommandSourceStack source) throws CommandSyntaxException {
		ServerPlayer player = source.getPlayer();
		if (player == null) {
			throw ERROR_PLAYER_ONLY.create();
		}
		player.connection.send(new ClientboundCustomPayloadPacket(FlowFieldDebugTogglePayload.INSTANCE));
		return Command.SINGLE_SUCCESS;
	}
}
