package dev.shootingstars.client;

import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Two-column settings page: what appears on the left, how it looks on the right. */
public final class SettingsScreen extends Screen {
	private static final int COL_W = 150;
	private static final int GAP = 10;

	private final Screen parent;
	private int rowTop;

	public SettingsScreen(Screen parent) {
		super(Component.literal("Shooting Stars & Comets"));
		this.parent = parent;
	}

	@Override
	public void onClose() {
		Config.save();
		this.minecraft.gui.setScreen(this.parent);
	}

	// No @Override on purpose: keeps the world running while the menu is open (if the game supports it).
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	protected void init() {
		Config c = Config.get();
		int left = this.width / 2 - COL_W - GAP / 2;
		int right = this.width / 2 + GAP / 2;

		int rows = 7;
		this.rowTop = 40;
		int rowH = Math.max(21, Math.min(24, (this.height - this.rowTop - 62) / rows));

		int y = this.rowTop;
		toggle(left, y, "Shooting stars", () -> c.shootingStars, v -> c.shootingStars = v);
		cycle(right, y, "Frequency", Config.FREQUENCY, () -> c.frequency, v -> c.frequency = v);
		y += rowH;
		toggle(left, y, "Fireballs", () -> c.fireballs, v -> c.fireballs = v);
		cycle(right, y, "Brightness", Config.BRIGHTNESS, () -> c.brightness, v -> c.brightness = v);
		y += rowH;
		toggle(left, y, "Comets", () -> c.comets, v -> c.comets = v);
		cycle(right, y, "Comet rarity", Config.COMET_RATE, () -> c.cometRate, v -> c.cometRate = v);
		y += rowH;
		toggle(left, y, "Meteor showers", () -> c.showers, v -> c.showers = v);
		cycle(right, y, "Size", Config.SIZE, () -> c.size, v -> c.size = v);
		y += rowH;
		toggle(left, y, "Daytime fireballs", () -> c.daytime, v -> c.daytime = v);
		cycle(right, y, "Trail length", Config.TRAIL, () -> c.trail, v -> c.trail = v);
		y += rowH;
		toggle(left, y, "Hide in rain", () -> c.hideInRain, v -> c.hideInRain = v);
		cycle(right, y, "Comet lasts", Config.COMET_LIFE, () -> c.cometLife, v -> c.cometLife = v);
		y += rowH;
		toggle(left, y, "Mod enabled", () -> c.enabled, v -> c.enabled = v);
		cycle(right, y, "Time of day", Config.TIME_MODE, () -> c.timeMode, v -> c.timeMode = v);
		y += rowH;

		// test buttons
		int tw = (COL_W * 2 + GAP - 10) / 3;
		int ty = y + 6;
		testButton(left, ty, tw, "Test: star", SkyManager.TEST_STAR);
		testButton(left + tw + 5, ty, tw, "Test: fireball", SkyManager.TEST_FIREBALL);
		testButton(left + 2 * (tw + 5), ty, tw, "Test: comet", SkyManager.TEST_COMET);

		this.addRenderableWidget(Button.builder(Component.literal("Done"), b -> this.onClose())
				.bounds(this.width / 2 - 100, ty + 26, 200, 20).build());
	}

	private void toggle(int x, int y, String label, BooleanSupplier get, java.util.function.Consumer<Boolean> set) {
		Button b = Button.builder(Component.literal(label + ": " + (get.getAsBoolean() ? "ON" : "OFF")), btn -> {
			set.accept(!get.getAsBoolean());
			btn.setMessage(Component.literal(label + ": " + (get.getAsBoolean() ? "ON" : "OFF")));
			Config.save();
		}).bounds(x, y, COL_W, 20).build();
		this.addRenderableWidget(b);
	}

	private void cycle(int x, int y, String label, String[] names, IntSupplier get, IntConsumer set) {
		Button b = Button.builder(Component.literal(label + ": " + names[get.getAsInt()]), btn -> {
			set.accept((get.getAsInt() + 1) % names.length);
			btn.setMessage(Component.literal(label + ": " + names[get.getAsInt()]));
			Config.save();
		}).bounds(x, y, COL_W, 20).build();
		this.addRenderableWidget(b);
	}

	private void testButton(int x, int y, int w, String label, int kind) {
		this.addRenderableWidget(Button.builder(Component.literal(label), btn -> SkyManager.I.queueTest(kind))
				.bounds(x, y, w, 20).build());
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		super.extractRenderState(graphics, mouseX, mouseY, delta);

		String title = "Shooting Stars & Comets";
		graphics.text(this.font, title, this.width / 2 - this.font.width(title) / 2, 12, 0xFFFFFFFF, true);

		int left = this.width / 2 - COL_W - GAP / 2;
		int right = this.width / 2 + GAP / 2;
		graphics.text(this.font, "What appears", left, this.rowTop - 11, 0xFFAAAAAA, false);
		graphics.text(this.font, "How it looks", right, this.rowTop - 11, 0xFFAAAAAA, false);

		String status = SkyManager.I.status();
		graphics.text(this.font, status, this.width / 2 - this.font.width(status) / 2, this.height - 12, 0xFF777777, false);
	}
}
