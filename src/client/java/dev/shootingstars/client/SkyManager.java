package dev.shootingstars.client;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;

/**
 * Runs the show: reads the world (time, weather, pause), decides when to spawn what, owns the comets,
 * and asks the 3D meteor engine to draw. Everything is drawn after opaque terrain, so real hills hide it.
 */
final class SkyManager {
	static final SkyManager I = new SkyManager();

	static final int TEST_STAR = 0;
	static final int TEST_FIREBALL = 1;
	static final int TEST_COMET = 2;
	static final int TEST_SHOWER = 3;
	static final int TEST_BURST = 4;
	static final int TEST_TRAIN = 5;
	static final int TEST_STATION = 6;
	static final int TEST_FLARE = 7;

	private static final double DEG = Math.PI / 180.0;
	private static final int TICKS_PER_MIN = 1200;
	private static final int HORIZON_RGB = 0xFF9A5A;

	private static final class Comet {
		long seed;
		V c0, vel;           // position (celestial frame unless !rot) and drift per tick
		boolean rot;
		double age, life;
		double bright;       // 1 = normal, >1 = "great comet"
		double ionLen, dustLen;
		double curve;
		double wobPhase;
		double[] stAngle = new double[6], stLen = new double[6], stAlpha = new double[6], stPhase = new double[6];
	}

	private record RenderParams(Config cfg, double radius, double partial, double rainVis, double day, double phase,
								double bright, double size, double trail, double glow, double twinkle, double color,
								boolean redden, double fade) { }

	private final Random rnd = new Random();
	private final Meteors meteors = new Meteors();
	private final Satellites satellites = new Satellites();
	private final List<Comet> comets = new ArrayList<>();
	private final ArrayDeque<Integer> pending = new ArrayDeque<>();

	// sky state, refreshed every tick
	private boolean active;
	private boolean paused;
	private double daylight;      // 0 = night, 1 = day
	private double phase;         // how far the sky has rotated (radians), noon = 0
	private double rain;
	private long lastGameTime = Long.MIN_VALUE;
	private long lastTickNs = System.nanoTime();
	private int renderBlocks = 12;
	private double[] playerLook;   // yaw, pitch in degrees

	// camera, learnt from the renderer
	private boolean camKnown;
	private double camX, camY, camZ;

	// meteor shower
	private int showerTicks;
	private boolean showerForced;
	private V radiantCel = V.UP;
	private Meteors.Shower shower = Meteors.SHOWERS[0];
	private int graceTicks = 600;   // a quiet start so the first night is not instantly busy

	// ------------------------------------------------------------------------------------------
	// public hooks
	// ------------------------------------------------------------------------------------------

	synchronized void queueTest(int kind) {
		pending.add(kind);
	}

	synchronized String status() {
		String sh = showerTicks > 0 ? "   Shower: " + shower.name() : "";
		return "Time source: " + Compat.timeSource() + "   Events: " + (meteors.eventCount() + comets.size()) + "   In orbit: " + satellites.count() + sh;
	}

	synchronized void reset() {
		meteors.clear();
		comets.clear();
		satellites.clear();
		pending.clear();
		showerTicks = 0;
		showerForced = false;
		active = false;
		camKnown = false;
		graceTicks = 600;
	}

	private double skyRadius(Config cfg) {
		return Math.min(1400.0, Math.max(96.0, cfg.skyDistance * 16.0 * renderBlocks));
	}

	synchronized void tick(Minecraft mc) {
		Object level = Compat.level(mc, mc.player);
		if (level == null) {
			reset();
			return;
		}
		Config cfg = Config.get();
		lastTickNs = System.nanoTime();

		boolean overworld = Compat.isOverworld(level);
		active = cfg.enabled && overworld;

		Boolean p = Compat.isPaused(mc);
		long gt = Compat.gameTime(level);
		if (p != null) {
			paused = p;
		} else {
			paused = gt != Long.MIN_VALUE && gt == lastGameTime;
		}
		lastGameTime = gt;

		updateSky(level, cfg);
		renderBlocks = Compat.renderDistance(mc);
		playerLook = Compat.look(mc.player);

		if (!active) {
			meteors.clear();
			comets.clear();
			satellites.clear();
			pending.clear();
			showerTicks = 0;
			showerForced = false;
			return;
		}
		if (paused || !camKnown) return;

		Meteors.Ctx ctx = ctx(cfg, mc);
		spawnLogic(cfg, ctx, mc);
		meteors.tick(ctx);
		String overhead = satellites.tick(cfg, daylight);
		if (overhead != null && cfg.satAnnounce && mc.player != null) {
			mc.player.sendSystemMessage(Component.literal(overhead));
		}

		for (int i = comets.size() - 1; i >= 0; i--) {
			Comet c = comets.get(i);
			c.age += 1.0;
			if (c.age > c.life) comets.remove(i);
		}
	}

	private Meteors.Ctx ctx(Config cfg, Minecraft mc) {
		V showerDir = null;
		if (showerTicks > 0) {
			V r = radiantCel.rotZ(phase);
			showerDir = r.mul(-1).norm();
		}
		return new Meteors.Ctx(cfg, new V(camX, camY, camZ), skyRadius(cfg), lookDir(), phase, shower, showerDir, mc);
	}

	// ------------------------------------------------------------------------------------------
	// sky state
	// ------------------------------------------------------------------------------------------

	private static double smooth01(double x) {
		x = Math.max(0, Math.min(1, x));
		return x * x * (3 - 2 * x);
	}

	private void updateSky(Object level, Config cfg) {
		double dayTarget;
		switch (cfg.timeMode) {
			case 1 -> {
				dayTarget = 0;
				phase = Math.PI;
			}
			case 2 -> {
				dayTarget = 1;
				phase = 0;
			}
			default -> {
				long t = Compat.dayTime(level);
				if (t != Long.MIN_VALUE) {
					// same shape as vanilla's sun angle: noon at 6000, sunset ~12000, midnight 18000
					double x = Math.floorMod(t, 24000L) / 24000.0 - 0.25;
					double d0 = x - Math.floor(x);
					double d1 = 0.5 - Math.cos(d0 * Math.PI) / 2.0;
					double ang = (d0 * 2.0 + d1) / 3.0;
					phase = ang * 2.0 * Math.PI;
					dayTarget = smooth01((Math.cos(phase) + 0.14) / 0.34);
				} else {
					Boolean bright = Compat.brightOutside(level);
					dayTarget = bright != null && bright ? 1.0 : 0.0;
				}
			}
		}
		daylight += (dayTarget - daylight) * 0.2;
		rain += (Compat.rain(level) - rain) * 0.1;
	}

	// ------------------------------------------------------------------------------------------
	// spawning
	// ------------------------------------------------------------------------------------------

	private V lookDir() {
		if (playerLook == null) return V.fromElAz(40 * DEG, rnd.nextDouble() * 2 * Math.PI);
		double yaw = playerLook[0] * DEG, pitch = playerLook[1] * DEG;
		return new V(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch)).norm();
	}

	private void startShower(Config cfg, boolean forced, Minecraft mc) {
		int kind = cfg.showerKind == 0 ? rnd.nextInt(Meteors.SHOWERS.length) : cfg.showerKind - 1;
		shower = Meteors.SHOWERS[Math.max(0, Math.min(Meteors.SHOWERS.length - 1, kind))];
		double secs = cfg.showerDuration * (0.7 + 0.6 * rnd.nextDouble());
		showerTicks = (int) (secs * 20);
		showerForced = forced;
		radiantCel = V.fromElAz((26 + rnd.nextDouble() * 38) * DEG, rnd.nextDouble() * 2 * Math.PI).rotZ(-phase);
		if (cfg.announceShowers && mc != null && mc.player != null) {
			mc.player.sendSystemMessage(Component.literal("The " + shower.name()
					+ " meteor shower has begun. Look up: the meteors will seem to fan out from one point."));
		}
	}

	private void spawnLogic(Config cfg, Meteors.Ctx ctx, Minecraft mc) {
		while (!pending.isEmpty()) {
			int kind = pending.poll();
			switch (kind) {
				case TEST_STAR -> meteors.spawnSporadic(ctx, true, null);
				case TEST_FIREBALL -> meteors.spawnFireball(ctx, true);
				case TEST_BURST -> meteors.spawnBolide(ctx, true);
				case TEST_SHOWER -> startShower(cfg, true, mc);
				case TEST_TRAIN -> satellites.testTrain(cfg, lookDir());
				case TEST_STATION -> satellites.testVisitor(lookDir());
				case TEST_FLARE -> satellites.testFlare(lookDir());
				default -> spawnComet(true);
			}
		}
		if (graceTicks > 0) graceTicks--;

		double night = 1.0 - daylight;
		int cap = (int) Math.round(cfg.maxEvents);
		boolean room = meteors.eventCount() < cap * 3;
		boolean inShower = showerTicks > 0;
		Meteors.Ctx live = inShower ? ctx(cfg, mc) : ctx;

		// showers: parallel tracks seen in perspective, so they fan out from the radiant
		if (inShower) {
			showerTicks--;
			V rw = radiantCel.rotZ(phase);
			boolean set = rw.y() < 0.1;
			if (!showerForced && (!cfg.showers || !cfg.stars || night < 0.3)) showerTicks = 0;
			if (set) showerTicks = 0;
			if (showerTicks == 0) showerForced = false;
		} else if (cfg.showers && cfg.stars && night > 0.7 && graceTicks == 0
				&& rnd.nextDouble() < 1.0 / (Math.max(1.0, cfg.showerGap) * TICKS_PER_MIN)) {
			startShower(cfg, false, mc);
		}

		if ((cfg.stars || showerForced) && room) {
			double nightW = showerForced ? Math.max(night, 0.9) : night;
			double perMin = cfg.starRate * Math.pow(nightW, 1.6) * (inShower ? cfg.showerIntensity * shower.rate() : 1.0);
			if (rnd.nextDouble() < perMin / TICKS_PER_MIN) {
				meteors.spawnSporadic(live, false, inShower ? shower : null);
			}
			if (!inShower && cfg.starGrazers > 0 && rnd.nextDouble() < (perMin * cfg.starGrazers / 100.0 * 0.15) / TICKS_PER_MIN) {
				meteors.spawnGrazer(live);
			}
		}

		if (cfg.fireballs && room) {
			double dayRate = cfg.daytimeEvents ? cfg.fbDay * daylight : 0.0;
			double perMin = cfg.fbNight * night + dayRate;
			if (rnd.nextDouble() < perMin / TICKS_PER_MIN) meteors.spawnFireball(ctx, false);
		}

		if (cfg.comets && comets.size() < (int) Math.round(cfg.cometMax) && night > 0.55) {
			double perMin = cfg.cometPerHour / 60.0;
			if (rnd.nextDouble() < perMin / TICKS_PER_MIN) spawnComet(false);
		} else if (!cfg.comets) {
			comets.clear();
		}
	}

	private void spawnComet(boolean test) {
		Config cfg = Config.get();
		Comet c = new Comet();
		c.seed = rnd.nextLong();
		c.rot = cfg.cometRotate;
		V world = null;
		V c0 = V.UP;
		for (int attempt = 0; attempt < 14; attempt++) {
			if (test) {
				V look = lookDir();
				world = new V(look.x(), Math.max(0.45, Math.min(0.7, look.y())), look.z()).norm();
			} else {
				world = V.fromElAz((20 + rnd.nextDouble() * 38) * DEG, rnd.nextDouble() * 2 * Math.PI);
			}
			c0 = c.rot ? world.rotZ(-phase) : world;
			if (!c.rot || c0.y() < 0.55) break; // keep it well away from the sun
		}
		c.c0 = c0;
		V e1 = c0.anyPerp();
		V e2 = c0.cross(e1).norm();
		double a = rnd.nextDouble() * 2 * Math.PI;
		c.vel = e1.mul(Math.cos(a)).add(e2.mul(Math.sin(a))).mul((0.0006 + rnd.nextDouble() * 0.0006) * DEG);
		c.life = Math.max(1.0, cfg.cometMinutes) * TICKS_PER_MIN;
		c.bright = rnd.nextDouble() < cfg.cometGreatChance / 100.0 ? 1.6 : 1.0;
		c.ionLen = (17 + rnd.nextDouble() * 14) * DEG * (c.bright > 1.2 ? 1.4 : 1.0);
		c.dustLen = (11 + rnd.nextDouble() * 9) * DEG * (c.bright > 1.2 ? 1.3 : 1.0);
		c.curve = (rnd.nextBoolean() ? 1 : -1) * (0.30 + rnd.nextDouble() * 0.25);
		c.wobPhase = rnd.nextDouble() * 6.28;
		for (int j = 0; j < 6; j++) {
			double sign = j % 2 == 0 ? 1 : -1;
			c.stAngle[j] = sign * (0.7 + rnd.nextDouble() * 2.6) * DEG;
			c.stLen[j] = 0.45 + rnd.nextDouble() * 0.5;
			c.stAlpha[j] = 0.30 + rnd.nextDouble() * 0.30;
			c.stPhase[j] = rnd.nextDouble() * 6.28;
		}
		if (test) c.age = 160; // skip most of the fade-in so the test button shows something right away
		comets.add(c);
	}

	// ------------------------------------------------------------------------------------------
	// rendering
	// ------------------------------------------------------------------------------------------

	void render(LevelRenderContext ctx) {
		Vec3 cam = ctx.levelState().cameraRenderState.pos;
		Mesh mesh = buildMesh(cam.x, cam.y, cam.z);
		if (mesh == null || mesh.isEmpty()) return;
		final Mesh fm = mesh;
		ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), RenderTypes.debugFilledBox(),
				(pose, buffer) -> fm.emit(pose, buffer));
	}

	private static final int[] SIDES = {5, 7, 9, 12};
	private static final int[] SAMPLES = {20, 32, 48, 72};
	private static final int[] LAT = {4, 5, 6, 8};
	private static final int[] LON = {6, 8, 10, 14};
	private static final int[] BUDGET = {5000, 10000, 20000, 40000};

	/** Builds this frame's geometry (everything camera-relative). Returns null when there is nothing to draw. */
	synchronized Mesh buildMesh(double cx, double cy, double cz) {
		camX = cx;
		camY = cy;
		camZ = cz;
		camKnown = true;
		Config cfg = Config.get();
		if (!active || !cfg.enabled) return null;
		boolean anyMeteors = meteors.eventCount() > 0 || !meteors.trails.isEmpty() || !meteors.bursts.isEmpty() || !meteors.embers.isEmpty();
		if (!anyMeteors && comets.isEmpty() && satellites.count() == 0) return null;

		double partial = paused ? 0.0 : Math.max(0.0, Math.min(1.0, (System.nanoTime() - lastTickNs) / 5.0e7));
		double radius = skyRadius(cfg);
		double rainVis = 1.0 - (cfg.rainHide / 100.0) * rain;
		double gBright = cfg.gBrightness / 100.0, gSize = cfg.gSize / 100.0, gTrail = cfg.gTrail / 100.0;
		double gGlow = cfg.gGlow / 100.0, gTwinkle = cfg.gTwinkle / 100.0;
		double gColor = Math.max(0.0, Math.min(1.0, cfg.gColor / 100.0));
		double fade = cfg.horizonFade * DEG;
		RenderParams rp = new RenderParams(cfg, radius, partial, rainVis, daylight, phase, gBright, gSize, gTrail,
				gGlow, gTwinkle, gColor, cfg.reddening, fade);

		Mesh mesh = new Mesh();
		if (anyMeteors) {
			Meteors.RC rc = new Meteors.RC();
			rc.cfg = cfg;
			rc.cam = new V(cx, cy, cz);
			rc.now = meteors.now + partial;
			rc.rainVis = rainVis;
			rc.day = daylight;
			rc.bright = gBright;
			rc.size = gSize;
			rc.trail = gTrail;
			rc.glow = gGlow;
			rc.twinkle = gTwinkle;
			rc.color = gColor;
			rc.fade = fade;
			rc.wind = cfg.trainWind / 100.0;
			rc.dv = cfg.dayVisibility / 100.0;
			rc.redden = cfg.reddening;
			int q = Math.max(0, Math.min(3, cfg.quality));
			rc.sides = SIDES[q];
			rc.maxSamples = SAMPLES[q];
			rc.lat = LAT[q];
			rc.lon = LON[q];
			rc.budget = BUDGET[q];
			meteors.render(mesh, rc);

			// a gentle, single whiteout for a big airburst (never a strobe)
			double flash = meteors.flashLevel(rc) * cfg.screenFlash / 100.0 * 0.22;
			if (flash > 0.01) {
				double a = Math.min(0.5, flash);
				mesh.blob(V.ZERO, V.UP, 0.35, 0.35, 0.35, 0xFFFFFF, 0xFFF4DC, a, 0.0, false, 6, 10, 0, 0);
			}
		}
		for (Comet c : comets) addComet(mesh, c, rp);
		satellites.render(mesh, cfg, radius, partial, daylight, rainVis, phase);
		mesh.sortBackToFront();
		return mesh;
	}

	private static double layerR(RenderParams rp, int layer) {
		return rp.radius() * (1.0 - 0.004 * layer);
	}

	/** Fades events out as they sink toward the horizon (thicker air, atmospheric extinction). */
	private static double horizon(V dir, double fadeRad) {
		double x = (dir.elevation() + 0.5 * DEG) / (fadeRad + 0.5 * DEG);
		return smooth01(x);
	}

	private static double redness(V dir, RenderParams rp) {
		return rp.redden() ? 0.45 * (1.0 - smooth01(dir.elevation() / (22 * DEG))) : 0.0;
	}

	private static int mix(int a, int b, double t) {
		t = Math.max(0, Math.min(1, t));
		int r = (int) Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
		int g = (int) Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
		int bl = (int) Math.round((a & 255) * (1 - t) + (b & 255) * t);
		return (r << 16) | (g << 8) | bl;
	}

	/** Horizon reddening and the global colour-strength slider. */
	private static int tint(int rgb, double red, double strength) {
		int c = red > 0.001 ? mix(rgb, HORIZON_RGB, red) : rgb;
		return strength < 0.999 ? mix(c, 0xFFFFFF, 1.0 - strength) : c;
	}

	private static final double[] GLOW_FRAC = {0.0, 0.3, 0.65, 1.0};
	private static final double[] GLOW_ALPHA = {1.0, 0.30, 0.08, 0.0};
	private static final double[] CORE_FRAC = {0.0, 0.55, 1.0};
	private static final double[] CORE_ALPHA = {1.0, 0.90, 0.0};

	private static double[] scaled(double[] a, double k) {
		double[] r = new double[a.length];
		for (int i = 0; i < a.length; i++) r[i] = a[i] * k;
		return r;
	}

	private V[] tailDirs(V c, V t, V b, double len, int ns, double psiEnd, double psiPow, double wobble, double wobPhase, double phase) {
		V[] out = new V[ns + 1];
		for (int i = 0; i <= ns; i++) {
			double f = (double) i / ns;
			double s = len * f;
			double psi = psiEnd * Math.pow(f, psiPow) + wobble * Math.sin(f * 7.0 + wobPhase) * f;
			V side = t.mul(Math.cos(psi)).add(b.mul(Math.sin(psi)));
			out[i] = c.mul(Math.cos(s)).add(side.mul(Math.sin(s))).rotZ(phase).norm();
		}
		return out;
	}

	private void addComet(Mesh mesh, Comet c, RenderParams rp) {
		Config cfg = rp.cfg();
		double ageR = c.age + rp.partial();
		// fixed fade times (10 s in, 15 s out) so even a 20-minute comet shows up quickly
		double fade = smooth01(ageR / 200.0) * smooth01((c.life - ageR) / 300.0);
		double base = cfg.cometDay / 100.0;
		double dayVal = c.bright > 1.2 ? Math.min(1.0, base + 0.38) : base;
		double vis = rp.rainVis() * (1.0 - rp.day() + rp.day() * dayVal) * fade * rp.bright() * cfg.cometBrightness / 100.0;
		if (vis < 0.004) return;

		double ph = c.rot ? rp.phase() : 0.0;
		V cc = c.c0.add(c.vel.mul(ageR * cfg.cometDrift / 100.0)).norm();
		V headW = cc.rotZ(ph);
		if (headW.elevation() < -25 * DEG) return;

		// tail points directly away from the sun
		V sun = c.rot ? V.UP : new V(-Math.sin(rp.phase()), Math.cos(rp.phase()), 0);
		double cosT = cc.dot(sun);
		double sinT = Math.sqrt(Math.max(0, 1 - cosT * cosT));
		V u1 = cc.sub(sun.mul(cosT));
		u1 = u1.len() < 1e-6 ? cc.anyPerp() : u1.norm();
		V tail = u1.mul(cosT).sub(sun.mul(sinT)).norm();
		V bin = cc.cross(tail).norm();

		double size = rp.size();
		double lenMul = Math.sqrt(rp.trail()) * cfg.cometTail / 100.0;
		int ns = 28;
		int ionRgb = tint(Config.ION_RGB[cfg.ionColor], 0, rp.color());
		int dustRgb = tint(Config.DUST_RGB[cfg.dustColor], 0, rp.color());
		double ionLen = c.ionLen * lenMul, dustLen = c.dustLen * lenMul;
		double k = c.bright;

		// dust tail: broad, curved
		if (cfg.dustTail) {
			V[] d = tailDirs(cc, tail, bin, dustLen, ns, c.curve, 2.0, 0.0, 0.0, ph);
			double[] w = new double[ns + 1], a = new double[ns + 1];
			int[] rgb = new int[ns + 1];
			for (int i = 0; i <= ns; i++) {
				double f = (double) i / ns;
				w[i] = (0.8 + 6.5 * f) * DEG * size * Math.min(1.4, k);
				a[i] = 0.40 * k * Math.pow(1 - f, 1.2) * horizon(d[i], rp.fade()) * vis * rp.glow();
				rgb[i] = dustRgb;
			}
			mesh.ribbon(d, w, a, rgb, layerR(rp, 0));
			double[] w2 = new double[ns + 1], a2 = new double[ns + 1];
			for (int i = 0; i <= ns; i++) { w2[i] = w[i] * 0.45; a2[i] = a[i] * 0.8; }
			mesh.ribbon(d, w2, a2, rgb, layerR(rp, 1));
		}

		// ion tail: thin and straight, with bright knots drifting along it, plus fainter streamers
		if (cfg.ionTail) {
			V[] d = tailDirs(cc, tail, bin, ionLen, ns, 0.0, 1.0, 0.010, c.wobPhase, ph);
			double[] wg = new double[ns + 1], ag = new double[ns + 1], wc = new double[ns + 1], ac = new double[ns + 1];
			int[] rgb = new int[ns + 1];
			for (int i = 0; i <= ns; i++) {
				double f = (double) i / ns;
				double knots = 1.0 + 0.3 * (2.0 * Atmos.vnoise(c.seed, f * 9.0 + ageR * 0.004) - 1.0);
				double fall = Math.pow(1 - f, 1.7) * horizon(d[i], rp.fade()) * vis * knots;
				wc[i] = (0.11 + 0.65 * f) * DEG * size;
				ac[i] = 0.62 * k * fall;
				wg[i] = wc[i] * 2.6;
				ag[i] = 0.30 * k * fall * rp.glow();
				rgb[i] = ionRgb;
			}
			mesh.ribbon(d, wg, ag, rgb, layerR(rp, 2));
			mesh.ribbon(d, wc, ac, rgb, layerR(rp, 3));

			int n = (int) Math.max(0, Math.min(6, Math.round(cfg.cometStreamers)));
			for (int j = 0; j < n; j++) {
				V[] sd = tailDirs(cc, tail, bin, ionLen * c.stLen[j], 22, c.stAngle[j], 0.6, 0.006, c.stPhase[j], ph);
				double[] sw = new double[23], sa = new double[23];
				int[] sr = new int[23];
				for (int i = 0; i <= 22; i++) {
					double f = (double) i / 22;
					sw[i] = (0.06 + 0.30 * f) * DEG * size;
					sa[i] = c.stAlpha[j] * k * Math.pow(1 - f, 1.5) * horizon(sd[i], rp.fade()) * vis;
					sr[i] = ionRgb;
				}
				mesh.ribbon(sd, sw, sa, sr, layerR(rp, 4));
			}
		}

		// head: faint halo, green-tinted coma (like real comets), tiny nucleus
		double hz = horizon(headW, rp.fade()) * vis;
		if (hz > 0.004) {
			double comaMul = cfg.cometComa / 100.0;
			double tw = 1.0 + 0.05 * rp.twinkle() * Math.sin(ageR * 0.9 + c.wobPhase);
			mesh.disc(headW, 3.2 * DEG * size * comaMul, new double[] {0, 0.4, 1},
					new double[] {0.10 * hz * k * rp.glow(), 0.035 * hz * k * rp.glow(), 0}, tint(0xB4F2DC, 0, rp.color()), layerR(rp, 5), 12);
			mesh.disc(headW, 1.4 * DEG * size * comaMul, GLOW_FRAC, scaled(GLOW_ALPHA, 0.75 * hz * Math.min(1.3, k) * tw * rp.glow()),
					tint(0xE8FFF2, 0, rp.color()), layerR(rp, 6), 12);
			mesh.disc(headW, 0.26 * DEG * size, CORE_FRAC, scaled(CORE_ALPHA, Math.min(1.0, hz * 1.2)),
					tint(0xFFFCEB, 0, rp.color()), layerR(rp, 7), 8);
		}
	}
}
