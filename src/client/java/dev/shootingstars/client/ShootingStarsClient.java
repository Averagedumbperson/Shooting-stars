package dev.shootingstars.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;

public final class ShootingStarsClient implements ClientModInitializer {
	public static final String MOD_ID = "shootingstars";
	public static final Logger LOGGER = LoggerFactory.getLogger("ShootingStars");

	private static KeyMapping openKey;

	@Override
	public void onInitializeClient() {
		Config.load();

		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
		openKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.shootingstars.settings",
				InputConstants.Type.KEYSYM,
				InputConstants.KEY_K,
				category));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (openKey.consumeClick()) {
				client.gui.setScreen(new SettingsScreen(null));
			}
			try {
				SkyManager.I.tick(client);
			} catch (Throwable t) {
				LOGGER.error("[Shooting Stars] tick failed", t);
			}
			showHintOnce(client);
		});

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) ->
				dispatcher.register(ClientCommands.literal("meteors").executes(cmd -> {
					Minecraft mc = Minecraft.getInstance();
					mc.execute(() -> mc.gui.setScreen(new SettingsScreen(null)));
					return 1;
				})));

		// Drawn after opaque terrain, so mountains and roofs hide it, but before clouds and water.
		LevelRenderEvents.BEFORE_TRANSLUCENT_TERRAIN.register(ctx -> {
			try {
				SkyManager.I.render(ctx);
			} catch (Throwable t) {
				if (!renderErrorLogged) {
					renderErrorLogged = true;
					LOGGER.error("[Shooting Stars] render failed (logged once)", t);
				}
			}
		});

		LOGGER.info("[Shooting Stars] loaded. Settings: press K or type /meteors");
	}

	private static boolean renderErrorLogged;

	private static void showHintOnce(Minecraft client) {
		Config cfg = Config.get();
		if (cfg.hintShown || client.player == null) return;
		cfg.hintShown = true;
		Config.save();
		client.player.sendSystemMessage(Component.literal(
				"Shooting Stars & Comets is active. Press K or type /meteors to open its settings."));
	}
}
