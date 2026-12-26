package etcodehome.freeterraforged.server.command;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import etcodehome.freeterraforged.client.command.FTFCommands;
import etcodehome.freeterraforged.client.debug.FlowFieldDebugRenderer;
import etcodehome.freeterraforged.network.FlowFieldDebugTogglePayload;
import io.netty.buffer.Unpooled;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

public class DebugCommandTest {

	@AfterEach
	public void resetDebugRenderer() {
		FlowFieldDebugRenderer.setEnabled(false);
	}

	private static CommandSourceStack sourceWithPermission(int permissionLevel) {
		return new CommandSourceStack(
			CommandSource.NULL,
			Vec3.ZERO,
			Vec2.ZERO,
			null,
			permissionLevel,
			"test",
			Component.literal("test"),
			null,
			null
		);
	}

	private static List<String> suggest(CommandDispatcher<CommandSourceStack> dispatcher, String input, int permissionLevel) {
		CommandSourceStack source = sourceWithPermission(permissionLevel);
		ParseResults<CommandSourceStack> parse = dispatcher.parse(input, source);
		Suggestions suggestions = dispatcher.getCompletionSuggestions(parse).join();
		return suggestions.getList().stream().map(Suggestion::getText).toList();
	}

	@Test
	public void testTypeHintsAndPermissionsForFtfDebugFlow() {
		CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
		FTFCommands.register(dispatcher);

		// Operators (level 2+) see "debug" under "/ftf " and "flow" under "/ftf debug "
		assertTrue(suggest(dispatcher, "ftf ", 2).contains("debug"));
		assertEquals(List.of("debug"), suggest(dispatcher, "ftf d", 2));
		assertEquals(List.of("flow"), suggest(dispatcher, "ftf debug ", 2));
		assertEquals(List.of("flow"), suggest(dispatcher, "ftf debug f", 2));

		// Non-operators (level 0 and 1) do not receive suggestions and cannot parse the command
		assertTrue(suggest(dispatcher, "ftf ", 0).isEmpty());
		assertTrue(suggest(dispatcher, "ftf debug ", 0).isEmpty());
		assertTrue(suggest(dispatcher, "ftf ", 1).isEmpty());
		assertTrue(suggest(dispatcher, "ftf debug ", 1).isEmpty());

		ParseResults<CommandSourceStack> opParse = dispatcher.parse("ftf debug flow", sourceWithPermission(2));
		assertNotNull(opParse.getContext().getCommand());
		assertTrue(opParse.getExceptions().isEmpty());

		ParseResults<CommandSourceStack> nonOpParse = dispatcher.parse("ftf debug flow", sourceWithPermission(0));
		assertNull(nonOpParse.getContext().getCommand());
	}

	@Test
	public void testPlayerOnlyFailureWhenExecutedWithoutPlayer() {
		CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
		FTFCommands.register(dispatcher);

		CommandSyntaxException ex = assertThrows(
			CommandSyntaxException.class,
			() -> dispatcher.execute("ftf debug flow", sourceWithPermission(2))
		);
		assertTrue(ex.getMessage().contains("player"));
	}

	@Test
	public void testFlowFieldDebugRendererToggle() {
		FlowFieldDebugRenderer.setEnabled(false);
		assertFalse(FlowFieldDebugRenderer.isEnabled());

		assertTrue(FlowFieldDebugRenderer.toggle());
		assertTrue(FlowFieldDebugRenderer.isEnabled());

		assertFalse(FlowFieldDebugRenderer.toggle());
		assertFalse(FlowFieldDebugRenderer.isEnabled());
	}

	@Test
	public void testFlowFieldDebugTogglePayloadCodecRoundTrip() {
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		FlowFieldDebugTogglePayload.CODEC.encode(buf, FlowFieldDebugTogglePayload.INSTANCE);
		FlowFieldDebugTogglePayload decoded = FlowFieldDebugTogglePayload.CODEC.decode(buf);
		assertEquals(FlowFieldDebugTogglePayload.INSTANCE, decoded);
		assertEquals(FlowFieldDebugTogglePayload.TYPE, decoded.type());
	}
}
