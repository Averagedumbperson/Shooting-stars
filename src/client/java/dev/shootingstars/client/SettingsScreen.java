package dev.shootingstars.client;

import java.util.List;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * A custom-drawn settings page: tabs on the left, rows on the right (switches, draggable sliders,
 * pickers), a hint line, and test buttons. Everything is drawn with plain filled rectangles and text,
 * and mouse input is handled by the screen itself.
 */
public final class SettingsScreen extends Screen {
	// palette
	private static final int BORDER = 0xFF2B3544;
	private static final int PANEL = 0xF2121820;
	private static final int SIDE = 0xFF0E1319;
	private static final int ACCENT = 0xFF4C9AFF;
	private static final int ACCENT_DARK = 0xFF2F6FCC;
	private static final int ROW_HOVER = 0x30506680;
	private static final int TEXT = 0xFFE8ECF2;
	private static final int MUTED = 0xFF8794A6;
	private static final int OFF_TEXT = 0xFF5B6574;
	private static final int BTN = 0xFF1F2833;
	private static final int BTN_HOVER = 0xFF2B3948;
	private static final int TRACK = 0xFF28323E;
	private static final int GREEN = 0xFF3DAA6D;

	private static final int SIDE_W = 108;
	private static final int HEAD_H = 28;
	private static final int SLIDER_W = 104;
	private static final int VALUE_W = 48;
	private static final int PICK_W = 118;

	private record R(int x, int y, int w, int h) {
		boolean has(int px, int py) { return px >= x && px < x + w && py >= y && py < y + h; }
	}

	private final Screen parent;
	private final List<Options.Tab> tabs = Options.build();
	private final int[] scroll = new int[16];
	private int tab;
	private Options.Opt drag;
	private int mx, my;
	private boolean peeking;

	// layout, recomputed every frame
	private int px, py, pw, ph, rowH;
	private R content;
	private int hintY, footY, tabPitch = 24;

	public SettingsScreen(Screen parent) {
		super(Component.literal("Shooting Stars & Comets"));
		this.parent = parent;
	}

	@Override
	public void onClose() {
		Config.save();
		this.minecraft.gui.setScreen(this.parent);
	}

	// No @Override on purpose: keeps the world running behind the menu where the game allows it.
	public boolean isPauseScreen() {
		return false;
	}

	// No @Override on purpose: in preview mode the world is shown without the blurred dark backdrop.
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		if (!peeking) super.extractBackground(graphics, mouseX, mouseY, delta);
	}

	// ------------------------------------------------------------------------------------------
	// layout
	// ------------------------------------------------------------------------------------------

	private void layout() {
		pw = Math.min(this.width - 12, 452);
		ph = Math.min(this.height - 12, 312);
		px = (this.width - pw) / 2;
		py = (this.height - ph) / 2;
		rowH = ph < 262 ? 22 : 24;
		footY = py + ph - 28;
		hintY = footY - 18;
		int top = py + HEAD_H + 6;
		content = new R(px + SIDE_W + 10, top, pw - SIDE_W - 22, hintY - 3 - top);
		int sideBottom = footY - 6;
		tabPitch = Math.max(17, Math.min(24, (sideBottom - (py + HEAD_H) - 10) / Math.max(1, tabs.size())));
	}

	private R tabRect(int i) { return new R(px + 6, py + HEAD_H + 6 + i * tabPitch, SIDE_W - 12, tabPitch - 2); }

	private int maxScroll() {
		List<Options.Opt> opts = tabs.get(tab).opts();
		return Math.max(0, opts.size() * rowH - content.h());
	}

	private int clampScroll() {
		scroll[tab] = Math.max(0, Math.min(maxScroll(), scroll[tab]));
		return scroll[tab];
	}

	private R rowRect(int i) {
		return new R(content.x(), content.y() + i * rowH - scroll[tab], content.w(), rowH - 2);
	}

	private boolean rowVisible(R r) {
		return r.y() >= content.y() - 1 && r.y() + r.h() <= content.y() + content.h() + 1;
	}

	/** The part of a row that reacts as a control. */
	private R ctrlRect(Options.Opt o, R row) {
		int right = row.x() + row.w() - 8;
		return switch (o.type) {
			case TOGGLE -> new R(right - 28, row.y() + (row.h() - 14) / 2, 28, 14);
			case SLIDER -> new R(right - VALUE_W - 6 - SLIDER_W, row.y(), SLIDER_W, row.h());
			default -> new R(right - PICK_W, row.y() + (row.h() - 18) / 2, PICK_W, 18);
		};
	}

	private int footerButtonWidth(String text) { return this.font.width(text) + 14; }

	private R[] footerButtons() {
		// 0..4 tests, 5 reset tab, 6 done
		String[] labels = {"Star", "Fireball", "Burst", "Comet", "Shower"};
		R[] r = new R[7];
		int x = px + 10 + this.font.width("Test:") + 6;
		for (int i = 0; i < 5; i++) {
			int w = footerButtonWidth(labels[i]);
			r[i] = new R(x, footY, w, 20);
			x += w + 4;
		}
		int doneW = footerButtonWidth("Done") + 6;
		int resetW = footerButtonWidth("Reset tab");
		r[6] = new R(px + pw - 10 - doneW, footY, doneW, 20);
		r[5] = new R(r[6].x() - 4 - resetW, footY, resetW, 20);
		return r;
	}

	// ------------------------------------------------------------------------------------------
	// drawing helpers (fills and text only)
	// ------------------------------------------------------------------------------------------

	private static void fill(GuiGraphicsExtractor g, int x, int y, int w, int h, int c) {
		if (w > 0 && h > 0) g.fillGradient(x, y, x + w, y + h, c, c);
	}

	private static void rrect(GuiGraphicsExtractor g, int x, int y, int w, int h, int r, int c) {
		if (r <= 0 || w < 2 * r + 1 || h < 2 * r + 1) {
			fill(g, x, y, w, h, c);
			return;
		}
		for (int i = 0; i < r; i++) {
			double dy = r - i - 0.5;
			int inset = r - (int) Math.floor(Math.sqrt(r * r - dy * dy));
			fill(g, x + inset, y + i, w - 2 * inset, 1, c);
			fill(g, x + inset, y + h - 1 - i, w - 2 * inset, 1, c);
		}
		fill(g, x, y + r, w, h - 2 * r, c);
	}

	private static void outlined(GuiGraphicsExtractor g, int x, int y, int w, int h, int r, int border, int body) {
		rrect(g, x, y, w, h, r, border);
		rrect(g, x + 1, y + 1, w - 2, h - 2, Math.max(0, r - 1), body);
	}

	private void text(GuiGraphicsExtractor g, String s, int x, int y, int color, boolean shadow) {
		g.text(this.font, s, x, y, color, shadow);
	}

	private void centered(GuiGraphicsExtractor g, String s, R r, int color, boolean shadow) {
		int tx = r.x() + (r.w() - this.font.width(s)) / 2;
		int ty = r.y() + (r.h() - this.font.lineHeight) / 2 + 1;
		text(g, s, tx, ty, color, shadow);
	}

	private void button(GuiGraphicsExtractor g, R r, String label, boolean hover, boolean primary) {
		int body = primary ? (hover ? ACCENT : ACCENT_DARK) : (hover ? BTN_HOVER : BTN);
		outlined(g, r.x(), r.y(), r.w(), r.h(), 3, primary ? 0xFF6FB0FF : BORDER, body);
		centered(g, label, r, TEXT, false);
	}

	// ------------------------------------------------------------------------------------------
	// drawing
	// ------------------------------------------------------------------------------------------

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		super.extractRenderState(g, mouseX, mouseY, delta);
		this.mx = mouseX;
		this.my = mouseY;
		layout();

		if (peeking) {
			String msg = "Previewing - click anywhere to return to the settings";
			int w = this.font.width(msg) + 20;
			R pill = new R((this.width - w) / 2, this.height - 34, w, 18);
			rrect(g, pill.x(), pill.y(), pill.w(), pill.h(), 4, 0xB0000000);
			centered(g, msg, pill, TEXT, true);
			return;
		}

		clampScroll();
		Config cfg = Config.get();

		// panel
		outlined(g, px, py, pw, ph, 5, BORDER, PANEL);
		g.fillGradient(px + 1, py + 1, px + pw - 1, py + HEAD_H, 0x2E4C9AFF, 0x00121820);
		text(g, "Shooting Stars & Comets", px + 12, py + 10, 0xFFFFFFFF, true);
		String presetName = Config.PRESETS[cfg.preset];
		String right = "Preset: " + presetName;
		text(g, right, px + pw - 12 - this.font.width(right), py + 10, MUTED, false);
		fill(g, px + 1, py + HEAD_H - 1, pw - 2, 1, BORDER);

		// sidebar
		int sideBottom = footY - 6;
		fill(g, px + 1, py + HEAD_H, SIDE_W, sideBottom - py - HEAD_H, SIDE);
		fill(g, px + SIDE_W, py + HEAD_H, 1, sideBottom - py - HEAD_H, BORDER);
		fill(g, px + 1, sideBottom, pw - 2, 1, BORDER);
		for (int i = 0; i < tabs.size(); i++) {
			R r = tabRect(i);
			boolean sel = i == tab;
			boolean hov = r.has(mx, my);
			if (sel) {
				rrect(g, r.x(), r.y(), r.w(), r.h(), 3, 0xFF1B2A3E);
				fill(g, r.x(), r.y() + 3, 2, r.h() - 6, ACCENT);
			} else if (hov) {
				rrect(g, r.x(), r.y(), r.w(), r.h(), 3, 0xFF161E28);
			}
			text(g, tabs.get(i).name(), r.x() + 10, r.y() + (r.h() - this.font.lineHeight) / 2 + 1,
					sel ? 0xFFFFFFFF : (hov ? TEXT : MUTED), false);
		}

		// rows
		List<Options.Opt> opts = tabs.get(tab).opts();
		String hint = null;
		for (int i = 0; i < opts.size(); i++) {
			R row = rowRect(i);
			if (!rowVisible(row)) continue;
			Options.Opt o = opts.get(i);
			boolean en = o.enabled();
			boolean hov = row.has(mx, my) && content.has(mx, my);
			if (hov) {
				rrect(g, row.x(), row.y(), row.w(), row.h(), 3, ROW_HOVER);
				hint = o.hint;
			}
			text(g, o.label, row.x() + 8, row.y() + (row.h() - this.font.lineHeight) / 2 + 1, en ? TEXT : OFF_TEXT, false);
			drawControl(g, o, row, en, hov);
		}

		// scrollbar
		int ms = maxScroll();
		if (ms > 0) {
			int trackX = content.x() + content.w() + 3;
			rrect(g, trackX, content.y(), 3, content.h(), 1, 0xFF1C2530);
			int total = tabs.get(tab).opts().size() * rowH;
			int barH = Math.max(14, content.h() * content.h() / total);
			int barY = content.y() + (content.h() - barH) * scroll[tab] / ms;
			rrect(g, trackX, barY, 3, barH, 1, 0xFF4A5A70);
		}

		// hint / status line
		if (hint == null && cfg.showStatus) hint = SkyManager.I.status();
		if (hint != null) text(g, hint, content.x() + 2, hintY, MUTED, false);

		// footer
		text(g, "Test:", px + 10, footY + 6, MUTED, false);
		String[] labels = {"Star", "Fireball", "Burst", "Comet", "Shower", "Reset tab", "Done"};
		R[] fb = footerButtons();
		for (int i = 0; i < fb.length; i++) button(g, fb[i], labels[i], fb[i].has(mx, my), i == 6);
	}

	private void drawControl(GuiGraphicsExtractor g, Options.Opt o, R row, boolean enabled, boolean hover) {
		R c = ctrlRect(o, row);
		switch (o.type) {
			case TOGGLE -> {
				boolean on = o.getB.getAsBoolean();
				rrect(g, c.x(), c.y(), c.w(), c.h(), 6, on ? (enabled ? GREEN : 0xFF2C5A44) : 0xFF2C3642);
				int kx = on ? c.x() + c.w() - 12 : c.x() + 2;
				rrect(g, kx, c.y() + 2, 10, 10, 5, enabled ? 0xFFF4F7FB : 0xFF9AA3AF);
			}
			case SLIDER -> {
				int cy = row.y() + row.h() / 2;
				double f = o.fraction();
				int kx = c.x() + (int) Math.round(f * c.w());
				rrect(g, c.x(), cy - 2, c.w(), 4, 2, TRACK);
				if (kx > c.x()) rrect(g, c.x(), cy - 2, kx - c.x(), 4, 2, enabled ? ACCENT : 0xFF34506F);
				boolean active = drag == o || (hover && c.has(mx, my));
				rrect(g, kx - 3, cy - 6, 7, 12, 3, enabled ? (active ? 0xFFFFFFFF : 0xFFE2E8F0) : 0xFF8A93A0);
				String v = o.fmt.apply(o.getD.getAsDouble());
				text(g, v, row.x() + row.w() - 8 - this.font.width(v), row.y() + (row.h() - this.font.lineHeight) / 2 + 1,
						enabled ? 0xFFFFFFFF : OFF_TEXT, false);
			}
			case CYCLE -> {
				boolean hv = hover && c.has(mx, my);
				outlined(g, c.x(), c.y(), c.w(), c.h(), 3, BORDER, hv && enabled ? BTN_HOVER : BTN);
				String v = o.names[Math.max(0, Math.min(o.names.length - 1, o.getI.getAsInt()))];
				text(g, "<", c.x() + 6, c.y() + 5, MUTED, false);
				text(g, ">", c.x() + c.w() - 6 - this.font.width(">"), c.y() + 5, MUTED, false);
				centered(g, v, c, enabled ? 0xFFFFFFFF : OFF_TEXT, false);
			}
			default -> {
				boolean hv = hover && c.has(mx, my);
				button(g, c, o.actionText, hv, false);
			}
		}
	}

	// ------------------------------------------------------------------------------------------
	// input
	// ------------------------------------------------------------------------------------------

	/** Click coordinates from the event, falling back to the last drawn mouse position. */
	private double evX(MouseButtonEvent e) {
		Object v = Compat.invoke(e, "x");
		if (v instanceof Number n && Math.abs(n.doubleValue() - mx) <= 8) return n.doubleValue();
		return mx;
	}

	private int evButton(MouseButtonEvent e) {
		Object v = Compat.invoke(e, "button");
		return v instanceof Number n ? n.intValue() : 0;
	}

	private void changed(Options.Opt o) {
		if (o.affectsPreset) Config.get().preset = Config.CUSTOM;
	}

	private void setSlider(Options.Opt o, double xPos) {
		R c = ctrlRect(o, rowRect(tabs.get(tab).opts().indexOf(o)));
		o.setFromFraction((xPos - c.x()) / c.w());
		changed(o);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		layout();
		if (peeking) {
			peeking = false;
			return true;
		}
		int x = mx, y = my;
		int button = evButton(event);

		// footer
		R[] fb = footerButtons();
		for (int i = 0; i < fb.length; i++) {
			if (!fb[i].has(x, y)) continue;
			switch (i) {
				case 0 -> { SkyManager.I.queueTest(SkyManager.TEST_STAR); peeking = true; }
				case 1 -> { SkyManager.I.queueTest(SkyManager.TEST_FIREBALL); peeking = true; }
				case 2 -> { SkyManager.I.queueTest(SkyManager.TEST_BURST); peeking = true; }
				case 3 -> { SkyManager.I.queueTest(SkyManager.TEST_COMET); peeking = true; }
				case 4 -> { SkyManager.I.queueTest(SkyManager.TEST_SHOWER); peeking = true; }
				case 5 -> {
					for (Options.Opt o : tabs.get(tab).opts()) o.reset();
					Config.get().preset = Config.CUSTOM;
					Config.save();
				}
				default -> onClose();
			}
			return true;
		}

		// tabs
		for (int i = 0; i < tabs.size(); i++) {
			if (tabRect(i).has(x, y)) {
				tab = i;
				return true;
			}
		}

		// rows
		if (content.has(x, y)) {
			List<Options.Opt> opts = tabs.get(tab).opts();
			for (int i = 0; i < opts.size(); i++) {
				R row = rowRect(i);
				if (!rowVisible(row) || !row.has(x, y)) continue;
				Options.Opt o = opts.get(i);
				if (!o.enabled()) return true;
				R c = ctrlRect(o, row);
				switch (o.type) {
					case TOGGLE -> {
						o.setB.accept(!o.getB.getAsBoolean());
						changed(o);
					}
					case SLIDER -> {
						if (button == 1) {
							o.reset();
							changed(o);
						} else if (x >= c.x() - 6 && x <= c.x() + c.w() + 6) {
							drag = o;
							setSlider(o, evX(event));
						}
					}
					case CYCLE -> {
						int n = o.cycleCount();
						int cur = Math.max(0, Math.min(n - 1, o.getI.getAsInt()));
						boolean back = button == 1 || (button == 0 && x < c.x() + 18 && c.has(x, y));
						o.setI.accept(((back ? cur - 1 : cur + 1) % n + n) % n);
						changed(o);
					}
					default -> {
						if (c.has(x, y)) {
							o.run.run();
							if (o.peek) peeking = true;
						}
					}
				}
				Config.save();
				return true;
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (drag != null) {
			setSlider(drag, evX(event));
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (drag != null) {
			drag = null;
			Config.save();
			return true;
		}
		return super.mouseReleased(event);
	}

	@Override
	public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
		layout();
		if (!peeking && content != null && (content.has((int) x, (int) y) || content.has(mx, my))) {
			scroll[tab] -= (int) Math.signum(vertical) * rowH;
			clampScroll();
			return true;
		}
		return super.mouseScrolled(x, y, horizontal, vertical);
	}
}
