package etcodehome.freeterraforged.mixin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.client.render.WorldIconBorderRenderer;
import etcodehome.freeterraforged.client.render.WorldIconCaptureController;
import etcodehome.freeterraforged.world.worldgen.runtime.TerraForgedChunkGenerator;

@Mixin(GameRenderer.class)
public abstract class MixinGameRenderer {
	@Shadow
	@Final
	Minecraft minecraft;

	@Shadow
	private boolean hasWorldScreenshot;

	@Unique
	private final WorldIconCaptureController freeterraforged$worldIconController = new WorldIconCaptureController();

	@Inject(method = "resetData", at = @At("TAIL"))
	private void freeterraforged$resetWorldIconCapture(CallbackInfo callback) {
		this.freeterraforged$worldIconController.reset();
	}

	@Inject(method = "takeAutoScreenshot", at = @At("HEAD"), cancellable = true)
	private void freeterraforged$coordinateVanillaAutoScreenshot(Path path, CallbackInfo callback) {
		if (this.freeterraforged$worldIconController.isCaptureInFlight()) {
			callback.cancel();
			return;
		}
		if (this.minecraft.levelRenderer.countRenderedSections() > WorldIconCaptureController.MIN_RENDERED_SECTIONS
			&& this.minecraft.levelRenderer.hasRenderedAllSections()) {
			IntegratedServer server = this.minecraft.getSingleplayerServer();
			if (freeterraforged$isFtfWorld(server)) {
				WorldIconCaptureController.CaptureToken token = this.freeterraforged$worldIconController.tryAcquireVanillaCapture();
				if (token != null) {
					callback.cancel();
					this.freeterraforged$captureAndSaveIcon(path, token, true, Util.getMillis());
					return;
				}
			}
			this.freeterraforged$worldIconController.markVanillaCaptureStarted(Util.getMillis());
		}
	}

	@Inject(method = "tryTakeScreenshotIfNeeded", at = @At("TAIL"))
	private void freeterraforged$tryFallbackWorldIconScreenshot(CallbackInfo callback) {
		if (this.hasWorldScreenshot || !this.minecraft.isLocalServer()) {
			return;
		}
		if (this.freeterraforged$worldIconController.isCaptured()) {
			this.hasWorldScreenshot = true;
			return;
		}

		IntegratedServer server = this.minecraft.getSingleplayerServer();
		if (server == null || server.isStopped()) {
			return;
		}

		ClientLevel level = this.minecraft.level;
		LocalPlayer player = this.minecraft.player;
		if (level == null || player == null) {
			return;
		}

		boolean loadingScreenOrOverlay = this.minecraft.getOverlay() != null
			|| this.minecraft.screen instanceof ReceivingLevelScreen
			|| this.minecraft.screen instanceof ProgressScreen
			|| this.minecraft.screen instanceof GenericMessageScreen;
		boolean pauseScreen = this.minecraft.screen instanceof PauseScreen;

		int renderedSections = this.minecraft.levelRenderer.countRenderedSections();
		boolean hasRenderedAllSections = this.minecraft.levelRenderer.hasRenderedAllSections();
		int loadedChunks = level.getChunkSource().getLoadedChunksCount();
		boolean playerChunkLoaded = level.isLoaded(player.blockPosition());
		long nowMillis = Util.getMillis();

		WorldIconCaptureController.CaptureToken token = this.freeterraforged$worldIconController.tryAcquireCapture(
			nowMillis,
			loadingScreenOrOverlay,
			pauseScreen,
			renderedSections,
			hasRenderedAllSections,
			loadedChunks,
			playerChunkLoaded
		);
		if (token == null) {
			return;
		}

		Optional<Path> iconPathOptional = server.getWorldScreenshotFile();
		if (iconPathOptional.isEmpty()) {
			token.completeFailure(nowMillis);
			return;
		}

		this.freeterraforged$captureAndSaveIcon(
			iconPathOptional.get(),
			token,
			freeterraforged$isFtfWorld(server),
			nowMillis
		);
	}

	@Unique
	private void freeterraforged$captureAndSaveIcon(
		Path iconPath,
		WorldIconCaptureController.CaptureToken token,
		boolean applyFtfBorder,
		long nowMillis
	) {
		if (Files.isRegularFile(iconPath)) {
			token.completeSuccess();
			this.hasWorldScreenshot = true;
			return;
		}

		RenderTarget target = this.minecraft.getMainRenderTarget();
		if (target == null || target.width <= 0 || target.height <= 0) {
			token.completeFailure(nowMillis);
			return;
		}

		NativeImage screenshot;
		try {
			screenshot = Screenshot.takeScreenshot(target);
		} catch (RuntimeException exception) {
			FTFCommon.LOGGER.warn("Couldn't capture world preview screenshot", exception);
			token.completeFailure(nowMillis);
			return;
		}

		try {
			Util.ioPool().execute(() -> {
				try {
					WorldIconCaptureController.SquareCrop crop = WorldIconCaptureController.computeSquareCrop(
						screenshot.getWidth(),
						screenshot.getHeight()
					);
					try (NativeImage icon = new NativeImage(
						WorldIconCaptureController.ICON_SIZE,
						WorldIconCaptureController.ICON_SIZE,
						false
					)) {
						screenshot.resizeSubRectTo(crop.xOffset(), crop.yOffset(), crop.size(), crop.size(), icon);
						if (applyFtfBorder) {
							WorldIconBorderRenderer.applyToAbgr(
								icon.getWidth(),
								icon.getHeight(),
								icon::getPixelRGBA,
								icon::setPixelRGBA
							);
						}
						WorldIconCaptureController.writeAtomicallyIfMissing(iconPath, icon::writeToFile);
					}
					token.completeSuccess();
				} catch (IOException | RuntimeException exception) {
					FTFCommon.LOGGER.warn("Couldn't save world preview icon to {}", iconPath, exception);
					token.completeFailure(Util.getMillis());
				} finally {
					screenshot.close();
				}
			});
		} catch (RuntimeException exception) {
			screenshot.close();
			FTFCommon.LOGGER.warn("Couldn't schedule world preview icon write", exception);
			token.completeFailure(nowMillis);
		}
	}

	@Unique
	private static boolean freeterraforged$isFtfWorld(IntegratedServer server) {
		if (server == null) {
			return false;
		}
		ServerLevel overworld = server.overworld();
		return overworld != null && overworld.getChunkSource().getGenerator() instanceof TerraForgedChunkGenerator;
	}
}
