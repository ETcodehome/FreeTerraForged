package etcodehome.freeterraforged.world.worldgen.glacier;

import etcodehome.freeterraforged.FTFCommon;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;

import static net.minecraft.commands.Commands.literal;

/**
 * {@code /ftf glacier} and {@code /ftf waterfall [tall|split|horseshoe]}: locates the nearest feature
 * (and on subsequent calls, the next one), including in ungenerated terrain.
 */
public final class Commands {
   private static final Map<String, Set<Long>> GIVEN = new ConcurrentHashMap<>();
   private static final Set<String> BUSY = ConcurrentHashMap.newKeySet();

   private Commands() {
   }

   static void forget() {
      GIVEN.clear();
      BUSY.clear();
   }

   public static LiteralArgumentBuilder<CommandSourceStack> buildGlacier() {
      return literal("glacier")
         .executes(c -> find(c.getSource(), "glacier", null))
         .then(literal("reset").executes(c -> reset(c.getSource())));
   }

   public static LiteralArgumentBuilder<CommandSourceStack> buildWaterfall() {
      return literal("waterfall")
         .executes(c -> find(c.getSource(), "waterfall", FallFinder.Kind.ANY))
         .then(literal("tall").executes(c -> find(c.getSource(), "tall waterfall", FallFinder.Kind.TALL)))
         .then(literal("split").executes(c -> find(c.getSource(), "split waterfall", FallFinder.Kind.SPLIT)))
         .then(literal("horseshoe").executes(c -> find(c.getSource(), "horseshoe waterfall", FallFinder.Kind.HORSESHOE)))
         .then(literal("reset").executes(c -> reset(c.getSource())));
   }

   private static int reset(CommandSourceStack source) {
      GIVEN.keySet().removeIf(k -> k.startsWith(source.getTextName() + "/"));
      source.sendSuccess(() -> Component.literal("Starting again with the nearest ones."), false);
      return 1;
   }

   /** A place to look from, which way, and what is there. */
   private record Found(int x, int y, int z, float dirX, float dirZ, String what) {
   }

   private static int find(CommandSourceStack source, String label, FallFinder.Kind fallKind) {
      if (!(source.getLevel().getChunkSource().getGenerator() instanceof TerraForgedChunkGenerator generator) || generator.generatorContext().isEmpty()) {
         source.sendFailure(Component.literal("This dimension is not made by FreeTerraForged."));
         return 0;
      }
      GeneratorContext ctx = generator.generatorContext().get();
      Tiles tiles = Tiles.of(ctx);
      boolean isGlacier = fallKind == null;
      if (tiles == null
            || (isGlacier && (!ctx.preset.glaciers().enabled || tiles.glaciers == null))
            || (!isGlacier && !ctx.preset.rivers().waterfalls.enabled)) {
         source.sendFailure(Component.literal((isGlacier ? "Glaciers are" : "Waterfalls are") + " disabled in this world's preset."));
         return 0;
      }
      String who = source.getTextName();
      if (!BUSY.add(who)) {
         source.sendFailure(Component.literal("Still looking for the last one."));
         return 0;
      }
      BlockPos from = BlockPos.containing(source.getPosition());
      Set<Long> given = GIVEN.computeIfAbsent(who + "/" + source.getLevel().dimension().location() + "/" + label, k -> ConcurrentHashMap.newKeySet());
      source.sendSuccess(() -> Component.literal("Looking for a " + label + " ..."), false);
      Supplier<Found> look = () -> isGlacier ? glacier(ctx, tiles, from, given) : fall(ctx, from, given, fallKind);
      CompletableFuture<Found> looked = new CompletableFuture<>();
      Thread thread = new Thread(() -> {
         try {
            looked.complete(look.get());
         } catch (Throwable t) {
            looked.completeExceptionally(t);
         }
      }, "ftf-glacier-find");
      thread.setDaemon(true);
      thread.start();
      looked.whenComplete((found, error) -> source.getServer().execute(() -> {
         BUSY.remove(who);
         if (error != null) {
            FTFCommon.LOGGER.error("Looking for a {} went wrong", label, error);
            source.sendFailure(Component.literal("That went wrong, see the log."));
         } else if (found == null) {
            source.sendFailure(Component.literal("No " + label + " found around here."));
         } else {
            String tp = "/tp @s " + found.x + " " + found.y + " " + found.z + " " + Math.round(Math.toDegrees(Math.atan2(-found.dirX, found.dirZ))) + " 8";
            source.sendSuccess(() -> Component.literal(found.what + ", " + (int)Math.hypot(found.x - from.getX(), found.z - from.getZ()) + " blocks away: ")
               .append(Component.literal("[" + tp.substring(7) + "]").withStyle(s -> s.withColor(ChatFormatting.GREEN)
                  .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, tp)).withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(tp))))), false);
         }
      }));
      return 1;
   }

   private static Found glacier(GeneratorContext ctx, Tiles tiles, BlockPos from, Set<Long> given) {
      Glaciers.Glacier g = tiles.glaciers.nearest(from.getX(), from.getZ(), 6, o -> given.contains(Tiles.key(o.snoutX, o.snoutZ)));
      if (g == null) {
         return null;
      }
      given.add(Tiles.key(g.snoutX, g.snoutZ));
      int ground = ctx.levels.scale(Tiles.cell(ctx, g.snoutX, g.snoutZ).height);
      // (its line runs from the snow down to its mouth and on along its river, in steps of four blocks)
      int up = Math.max(0, g.mouth - 25);
      return new Found(g.snoutX, ground + 25, g.snoutZ, g.px[up] - g.snoutX, g.pz[up] - g.snoutZ, "A glacier's lower end");
   }

   private static Found fall(GeneratorContext ctx, BlockPos from, Set<Long> given, FallFinder.Kind kind) {
      FallFinder.Fall fall = FallFinder.nearest(ctx, from.getX(), from.getZ(), kind, (x, z) -> given.contains(Tiles.key(x, z)));
      if (fall == null) {
         return null;
      }
      given.add(Tiles.key(fall.x(), fall.z()));
      int[] view = FallFinder.view(ctx, fall);
      return new Found(view[0], view[1], view[2], -fall.dirX(), -fall.dirZ(), "A waterfall " + Math.round(fall.height()) + " blocks high" + (fall.split() ? ", divided by rock" : fall.horseshoe() ? ", a horseshoe" : ""));
   }
}
