package dev.shootingstars.client;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderTypes;

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;

/**
 * Owns every sky event (shooting stars, fireballs, comets), advances them once per client tick and
 * turns them into geometry every frame.
 *
 * Everything is drawn on a big sphere around the camera, so there is no parallax: like the real sky,
 * it does not move when you walk. Terrain occludes it through the normal depth buffer.
 */
final class SkyManager {
	static final SkyManager I = new SkyManager();

	static final int TEST_STAR = 0;
	static final int TEST_FIREBALL = 1;
	static final int TEST_COMET = 2;

	private static final double DEG = Math.PI / 180.0;
	private static final int MAX_METEORS = 16;
	private static final int TICKS_PER_MIN = 1200;
	private static final int SMOKE_RGB = 0xD3D6DE;

	private enum Kind { STAR, FIREBALL, FRAG }

	private static final class Meteor {
		Kind kind;
		V p0, t0;
		double speed;       // radians per tick along the great circle
		double dur;         // ticks the head is alive
		double life;        // ticks until fully gone (head + persistent train)
		double age;
		double peak;
		double coreW, glowW, headGlow, headCore; // radians
		double hotTau, trainTau, trainAmp;       // ticks, ticks, 0..1
		double flicker, flickFreq, flickPhase;
		double flareU, flareAmp;
		double fragU;
		int fragCount;
		boolean fragDone;
		boolean dayVisible;
		int hotRgb, glowRgb, trainWarm, trainCool;

		V pos(double s) { return V.arc(p0, t0, s).norm(); }
	}

	private static final class Comet {
		V c0, vel;           // celestial-frame position / drift per tick
		double age, life;
		double bright;       // 1 = normal, >1 = "great comet"
		double ionLen, dustLen;
		double curve;        // sign and size of the dust tail bend
		double wobPhase;
	}

	private record RenderParams(double radius, double partial, double bright, double size, double trail,
								double rainVis, double day, double phase) { }

	private final Random rnd = new Random();
	private final List<Meteor> meteors = new ArrayList<>();
	private final ArrayDeque<Integer> pending = new ArrayDeque<>();
	private Comet comet;

	// sky state, refreshed every tick
	private boolean active;
	private boolean paused;
	private double daylight;      // 0 = night, 1 = day
	private double phase;         // how far the sky has rotated (radians), noon = 0
	private double rain;
	private long lastGameTime = Long.MIN_VALUE;
	private long lastTickNs = System.nanoTime();
	private int radiusBlocks = 336;
	private double[] playerLook;   // yaw, pitch in degrees

	// meteor shower
	private int showerTicks;
	private V radiantCel = V.UP;

	// ------------------------------------------------------------------------------------------
	// public hooks
	// ------------------------------------------------------------------------------------------

	synchronized void queueTest(int kind) {
		pending.add(kind);
	}

	synchronized String status() {
		return "Time source: " + Compat.timeSource() + "   Active events: " + meteors.size() + (comet != null ? " + comet" : "");
	}

	synchronized void reset() {
		meteors.clear();
		pending.clear();
		comet = null;
		showerTicks = 0;
		active = false;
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

		// pause detection
		Boolean p = Compat.isPaused(mc);
		long gt = Compat.gameTime(level);
		if (p != null) {
			paused = p;
		} else {
			paused = gt != Long.MIN_VALUE && gt == lastGameTime;
		}
		lastGameTime = gt;

		updateSky(level, cfg);
		radiusBlocks = Compat.renderDistance(mc);
		playerLook = Compat.look(mc.player);

		if (!active) {
			meteors.clear();
			comet = null;
			pending.clear();
			showerTicks = 0;
			return;
		}
		if (paused) return;

		spawnLogic(cfg);

		for (int i = meteors.size() - 1; i >= 0; i--) {
			Meteor m = meteors.get(i);
			m.age += 1.0;
			if (!m.fragDone && m.fragCount > 0 && m.age >= m.fragU * m.dur) {
				m.fragDone = true;
				spawnFragments(m);
			}
			if (m.age > m.life) meteors.remove(i);
		}
		if (comet != null) {
			comet.age += 1.0;
			if (comet.age > comet.life) comet = null;
		}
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

	private void spawnLogic(Config cfg) {
		while (!pending.isEmpty()) {
			int kind = pending.poll();
			switch (kind) {
				case TEST_STAR -> spawnStar(true);
				case TEST_FIREBALL -> spawnFireball(true);
				default -> spawnComet(true);
			}
		}

		double night = 1.0 - daylight;
		double freq = Config.FREQUENCY_MUL[cfg.frequency];
		boolean room = meteors.size() < MAX_METEORS;

		// meteor showers: a burst of shooting stars from one point in the sky
		if (cfg.showers && cfg.shootingStars) {
			if (showerTicks > 0) {
				showerTicks--;
				if (night < 0.3) showerTicks = 0;
			} else if (night > 0.7 && rnd.nextDouble() < 1.0 / (14.0 * TICKS_PER_MIN)) {
				showerTicks = (int) (70 * 20 + rnd.nextDouble() * 70 * 20);
				radiantCel = V.fromElAz((20 + rnd.nextDouble() * 45) * DEG, rnd.nextDouble() * 2 * Math.PI).rotZ(-phase);
			}
		} else {
			showerTicks = 0;
		}

		if (cfg.shootingStars && room) {
			double perMin = 2.2 * freq * Math.pow(night, 1.6) * (showerTicks > 0 ? 7.0 : 1.0);
			if (rnd.nextDouble() < perMin / TICKS_PER_MIN) spawnStar(false);
		}

		if (cfg.fireballs && room) {
			double dayPart = cfg.daytime ? daylight : 0.0;
			double perMin = (0.30 * night + 0.22 * dayPart) * Math.pow(freq, 0.7);
			if (rnd.nextDouble() < perMin / TICKS_PER_MIN) spawnFireball(false);
		}

		if (!cfg.comets) {
			comet = null;
		} else if (comet == null && night > 0.55) {
			if (rnd.nextDouble() < Config.COMET_PER_MIN[cfg.cometRate] / TICKS_PER_MIN) spawnComet(false);
		}
	}

	private V lookDir() {
		if (playerLook == null) return V.fromElAz(40 * DEG, rnd.nextDouble() * 2 * Math.PI);
		double yaw = playerLook[0] * DEG, pitch = playerLook[1] * DEG;
		return new V(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch)).norm();
	}

	private V randomTangent(V p) {
		V e1 = p.anyPerp();
		V e2 = p.cross(e1).norm();
		double a = rnd.nextDouble() * 2 * Math.PI;
		return e1.mul(Math.cos(a)).add(e2.mul(Math.sin(a))).norm();
	}

	private V radiantWorld() {
		return radiantCel.rotZ(phase);
	}

	private void recentre(Meteor m, double halfLenRad) {
		V p = m.pos(-halfLenRad);
		V t = V.arcTangent(m.p0, m.t0, -halfLenRad).norm();
		m.p0 = p;
		m.t0 = t;
	}

	/** Shortens the path so it fades out before sinking into the horizon. */
	private double clipToSky(Meteor m, double lenRad) {
		int steps = 12;
		for (int k = 1; k <= steps; k++) {
			double s = lenRad * k / steps;
			if (m.pos(s).elevation() < 2 * DEG) return lenRad * (k - 1) / steps;
		}
		return lenRad;
	}

	private void palette(Meteor m, double r) {
		if (m.kind == Kind.FIREBALL) {
			if (r < 0.60) { m.hotRgb = 0xFFF6E4; m.glowRgb = 0xFFAB5A; m.trainWarm = 0xFFA864; m.trainCool = 0x9AA3B8; }
			else if (r < 0.80) { m.hotRgb = 0xF0FFF2; m.glowRgb = 0x6DFFB0; m.trainWarm = 0x8EFFC0; m.trainCool = 0x8FA7A8; }
			else { m.hotRgb = 0xF2F6FF; m.glowRgb = 0x8EB8FF; m.trainWarm = 0xB4CCFF; m.trainCool = 0x98A4BE; }
		} else {
			if (r < 0.68) { m.hotRgb = 0xEEF3FF; m.glowRgb = 0x9CC0FF; m.trainWarm = 0xB8D0FF; m.trainCool = 0x7C92C4; }
			else if (r < 0.84) { m.hotRgb = 0xFFF5DC; m.glowRgb = 0xFFC878; m.trainWarm = 0xFFD9A0; m.trainCool = 0x9C8E7A; }
			else if (r < 0.95) { m.hotRgb = 0xEBFFF0; m.glowRgb = 0x6EFFAE; m.trainWarm = 0x9CFFCA; m.trainCool = 0x6E9C88; }
			else { m.hotRgb = 0xFFEEDD; m.glowRgb = 0xFF8C6E; m.trainWarm = 0xFFB39A; m.trainCool = 0x9C7C74; }
		}
	}

	private void spawnStar(boolean test) {
		Meteor m = new Meteor();
		m.kind = Kind.STAR;
		boolean shower = showerTicks > 0 && !test;
		double lenDeg = shower ? 8 + rnd.nextDouble() * 18 : 8 + rnd.nextDouble() * 26;

		for (int attempt = 0; attempt < 20; attempt++) {
			if (test) {
				V look = lookDir();
				m.p0 = new V(look.x(), Math.max(look.y(), 0.45), look.z()).norm();
				m.t0 = m.p0.cross(V.UP).norm().mul(rnd.nextBoolean() ? 1 : -1);
				recentre(m, lenDeg * DEG / 2);
			} else if (shower) {
				V r = radiantWorld();
				double th = (12 + rnd.nextDouble() * 58) * DEG;
				double az = rnd.nextDouble() * 2 * Math.PI;
				V e1 = r.anyPerp();
				V e2 = r.cross(e1).norm();
				V dir = e1.mul(Math.cos(az)).add(e2.mul(Math.sin(az)));
				m.p0 = r.mul(Math.cos(th)).add(dir.mul(Math.sin(th))).norm();
				double c = m.p0.dot(r);
				m.t0 = m.p0.mul(c).sub(r).norm(); // away from the radiant
			} else {
				m.p0 = V.fromElAz((22 + rnd.nextDouble() * 58) * DEG, rnd.nextDouble() * 2 * Math.PI);
				m.t0 = randomTangent(m.p0);
			}
			if (m.p0.elevation() > 8 * DEG) break;
			if (attempt == 19) return;
		}

		double lenRad = clipToSky(m, lenDeg * DEG);
		if (lenRad < 5 * DEG) return;
		m.dur = 8 + rnd.nextDouble() * 18;
		m.speed = lenRad / m.dur;

		boolean bright = rnd.nextDouble() < 0.14;
		m.peak = (0.6 + rnd.nextDouble() * 0.4) * (bright ? 1.45 : 1.0);
		m.coreW = (0.105 + rnd.nextDouble() * 0.05) * DEG * (bright ? 1.4 : 1.0);
		m.glowW = 0.38 * DEG * (bright ? 1.5 : 1.0);
		m.headGlow = (0.45 + rnd.nextDouble() * 0.25) * DEG * (bright ? 1.6 : 1.0);
		m.headCore = 0.17 * DEG * (bright ? 1.3 : 1.0);
		m.hotTau = 3 + rnd.nextDouble() * 2.5;
		m.trainTau = (bright ? 45 : 14) + rnd.nextDouble() * (bright ? 40 : 26);
		m.trainAmp = bright ? 0.28 : 0.12 + rnd.nextDouble() * 0.08;
		m.flicker = 0.06 + rnd.nextDouble() * 0.08;
		m.flickFreq = 25 + rnd.nextDouble() * 30;
		m.flickPhase = rnd.nextDouble() * 6.28;
		m.flareAmp = bright && rnd.nextDouble() < 0.5 ? 0.5 : 0.0;
		m.flareU = 0.4 + rnd.nextDouble() * 0.3;
		m.dayVisible = test || bright && rnd.nextDouble() < 0.1;
		palette(m, rnd.nextDouble());
		m.life = m.dur + m.trainTau * 4.5;
		meteors.add(m);
	}

	private void spawnFireball(boolean test) {
		Meteor m = new Meteor();
		m.kind = Kind.FIREBALL;
		double lenDeg = 22 + rnd.nextDouble() * 36;

		for (int attempt = 0; attempt < 20; attempt++) {
			if (test) {
				V look = lookDir();
				m.p0 = new V(look.x(), Math.max(look.y(), 0.5), look.z()).norm();
				m.t0 = m.p0.cross(V.UP).norm().mul(rnd.nextBoolean() ? 1 : -1);
				recentre(m, lenDeg * DEG / 2);
			} else {
				m.p0 = V.fromElAz((25 + rnd.nextDouble() * 50) * DEG, rnd.nextDouble() * 2 * Math.PI);
				m.t0 = randomTangent(m.p0);
			}
			if (m.p0.elevation() > 10 * DEG) break;
			if (attempt == 19) return;
		}

		double lenRad = clipToSky(m, lenDeg * DEG);
		if (lenRad < 8 * DEG) return;
		m.dur = 55 + rnd.nextDouble() * 70;
		m.speed = lenRad / m.dur;
		m.peak = 1.0 + rnd.nextDouble() * 0.6;
		m.coreW = 0.24 * DEG;
		m.glowW = 1.1 * DEG;
		m.headGlow = (2.0 + rnd.nextDouble() * 1.8) * DEG;
		m.headCore = 0.45 * DEG;
		m.hotTau = 7 + rnd.nextDouble() * 6;
		m.trainTau = 90 + rnd.nextDouble() * 160;
		m.trainAmp = 0.40 + rnd.nextDouble() * 0.35;
		m.flicker = 0.10;
		m.flickFreq = 18 + rnd.nextDouble() * 20;
		m.flickPhase = rnd.nextDouble() * 6.28;
		m.flareAmp = rnd.nextDouble() < 0.7 ? 0.5 + rnd.nextDouble() * 1.1 : 0.0;
		m.flareU = 0.35 + rnd.nextDouble() * 0.45;
		if (rnd.nextDouble() < 0.55) {
			m.fragCount = 2 + rnd.nextInt(3);
			m.fragU = 0.45 + rnd.nextDouble() * 0.3;
		}
		m.dayVisible = true;
		palette(m, rnd.nextDouble());
		m.life = m.dur + m.trainTau * 4.2;
		meteors.add(m);
	}

	private void spawnFragments(Meteor parent) {
		double s = parent.speed * Math.min(parent.age, parent.dur);
		V p = parent.pos(s);
		V t = V.arcTangent(parent.p0, parent.t0, s).norm();
		V side = p.cross(t).norm();
		for (int i = 0; i < parent.fragCount && meteors.size() < MAX_METEORS + 6; i++) {
			Meteor f = new Meteor();
			f.kind = Kind.FRAG;
			double dev = (0.3 + rnd.nextDouble() * 1.1) * DEG * (rnd.nextBoolean() ? 1 : -1);
			f.p0 = p;
			f.t0 = t.add(side.mul(Math.tan(dev))).norm();
			f.dur = 18 + rnd.nextDouble() * 26;
			f.speed = parent.speed * (0.82 + rnd.nextDouble() * 0.16);
			f.peak = parent.peak * (0.35 + rnd.nextDouble() * 0.3);
			f.coreW = parent.coreW * 0.6;
			f.glowW = parent.glowW * 0.55;
			f.headGlow = parent.headGlow * 0.45;
			f.headCore = parent.headCore * 0.6;
			f.hotTau = parent.hotTau * 0.7;
			f.trainTau = parent.trainTau * 0.45;
			f.trainAmp = parent.trainAmp * 0.55;
			f.flicker = 0.12;
			f.flickFreq = 30 + rnd.nextDouble() * 30;
			f.flickPhase = rnd.nextDouble() * 6.28;
			f.dayVisible = true;
			f.hotRgb = parent.hotRgb;
			f.glowRgb = parent.glowRgb;
			f.trainWarm = parent.trainWarm;
			f.trainCool = parent.trainCool;
			f.life = f.dur + f.trainTau * 4.2;
			meteors.add(f);
		}
	}

	private void spawnComet(boolean test) {
		Config cfg = Config.get();
		Comet c = new Comet();
		V world = null;
		V c0 = V.UP;
		for (int attempt = 0; attempt < 14; attempt++) {
			if (test) {
				V look = lookDir();
				world = new V(look.x(), Math.max(0.45, Math.min(0.7, look.y())), look.z()).norm();
			} else {
				world = V.fromElAz((20 + rnd.nextDouble() * 38) * DEG, rnd.nextDouble() * 2 * Math.PI);
			}
			c0 = world.rotZ(-phase);
			if (c0.y() < 0.55) break; // keep it well away from the sun
		}
		c.c0 = c0;
		V e1 = c0.anyPerp();
		V e2 = c0.cross(e1).norm();
		double a = rnd.nextDouble() * 2 * Math.PI;
		c.vel = e1.mul(Math.cos(a)).add(e2.mul(Math.sin(a))).mul((0.0006 + rnd.nextDouble() * 0.0006) * DEG);
		c.life = Config.COMET_LIFE_MIN[cfg.cometLife] * TICKS_PER_MIN;
		c.bright = rnd.nextDouble() < 0.2 ? 1.6 : 1.0;
		c.ionLen = (17 + rnd.nextDouble() * 14) * DEG * (c.bright > 1.2 ? 1.4 : 1.0);
		c.dustLen = (11 + rnd.nextDouble() * 9) * DEG * (c.bright > 1.2 ? 1.3 : 1.0);
		c.curve = (rnd.nextBoolean() ? 1 : -1) * (0.30 + rnd.nextDouble() * 0.25);
		c.wobPhase = rnd.nextDouble() * 6.28;
		if (test) c.age = 160; // skip most of the fade-in so the test button shows something right away
		comet = c;
	}

	// ------------------------------------------------------------------------------------------
	// rendering
	// ------------------------------------------------------------------------------------------

	void render(LevelRenderContext ctx) {
		Mesh mesh = buildMesh();
		if (mesh == null || mesh.isEmpty()) return;
		final Mesh fm = mesh;
		ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), RenderTypes.debugFilledBox(),
				(pose, buffer) -> fm.emit(pose, buffer));
	}

	/** Builds this frame's geometry. Returns null when there is nothing to draw. */
	synchronized Mesh buildMesh() {
		Config cfg = Config.get();
		if (!active || !cfg.enabled) return null;
		if (meteors.isEmpty() && comet == null) return null;

		double partial = paused ? 0.0 : Math.max(0.0, Math.min(1.0, (System.nanoTime() - lastTickNs) / 5.0e7));
		// The sphere must be bigger than the terrain we draw (so ground always hides it), yet inside the far plane.
		double radius = Math.min(1400.0, Math.max(96.0, 1.75 * 16.0 * radiusBlocks));
		double rainVis = cfg.hideInRain ? 1.0 - 0.92 * rain : 1.0;
		RenderParams rp = new RenderParams(radius, partial, Config.BRIGHTNESS_MUL[cfg.brightness],
				Config.SIZE_MUL[cfg.size], Config.TRAIL_MUL[cfg.trail], rainVis, daylight, phase);

		Mesh mesh = new Mesh();
		for (Meteor m : meteors) addMeteor(mesh, m, rp);
		if (comet != null) addComet(mesh, comet, rp);
		return mesh;
	}

	private static double layerR(RenderParams rp, int layer) {
		return rp.radius() * (1.0 - 0.004 * layer);
	}

	private static double horizon(V dir) {
		double x = (dir.elevation() + 0.5 * DEG) / (8.5 * DEG);
		return smooth01(x);
	}

	private static int mix(int a, int b, double t) {
		t = Math.max(0, Math.min(1, t));
		int r = (int) Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
		int g = (int) Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
		int bl = (int) Math.round((a & 255) * (1 - t) + (b & 255) * t);
		return (r << 16) | (g << 8) | bl;
	}

	private static double light(Meteor m, double u) {
		if (u < 0 || u > 1) return 0;
		double rise = m.kind == Kind.FIREBALL ? 0.12 : 0.18;
		double base;
		if (u < rise) {
			double x = u / rise;
			base = x * x * (3 - 2 * x);
		} else {
			double x = (u - rise) / (1 - rise);
			base = Math.pow(1 - x, m.kind == Kind.FIREBALL ? 0.9 : 1.15);
		}
		base *= 1 + m.flicker * Math.sin(u * m.flickFreq + m.flickPhase);
		if (m.flareAmp > 0) {
			double d = (u - m.flareU) / 0.045;
			base += m.flareAmp * Math.exp(-d * d);
		}
		return Math.max(0, base);
	}

	private static final double[] GLOW_FRAC = {0.0, 0.3, 0.65, 1.0};
	private static final double[] GLOW_ALPHA = {1.0, 0.30, 0.08, 0.0};
	private static final double[] FIRE_ALPHA = {1.0, 0.55, 0.20, 0.0};
	private static final double[] CORE_FRAC = {0.0, 0.55, 1.0};
	private static final double[] CORE_ALPHA = {1.0, 0.90, 0.0};

	private void addMeteor(Mesh mesh, Meteor m, RenderParams rp) {
		double ageR = m.age + rp.partial();
		double dEnd = Math.min(ageR, m.dur);
		if (dEnd < 0.05) return;

		double day = rp.day();
		// shooting stars vanish in daylight; fireballs and fragments stay visible
		double vis = rp.rainVis() * (m.dayVisible ? 1.0 - 0.15 * day : 1.0 - 0.985 * day);
		double glowDay = m.dayVisible ? 1.0 - 0.6 * day : 1.0;
		if (vis < 0.004) return;

		int ns = m.kind == Kind.FIREBALL ? 28 : 22;
		double hotTau = m.hotTau * rp.trail();
		double trainTau = m.trainTau * rp.trail();

		V[] dirs = new V[ns + 1];
		double[] hotCore = new double[ns + 1], hotGlow = new double[ns + 1], train = new double[ns + 1];
		double[] wCore = new double[ns + 1], wGlow = new double[ns + 1], wTrain = new double[ns + 1];
		int[] trainRgb = new int[ns + 1];

		for (int i = 0; i <= ns; i++) {
			double te = dEnd * i / ns;
			V d = m.pos(m.speed * te);
			dirs[i] = d;
			double L = light(m, te / m.dur) * m.peak;
			double since = ageR - te;
			double hz = horizon(d);
			double hot = L * Math.exp(-since / hotTau) * hz * vis * rp.bright();
			double tr = L * m.trainAmp * Math.exp(-since / trainTau) * hz * vis * rp.bright();
			hotCore[i] = hot;
			hotGlow[i] = hot * 0.55 * glowDay;
			train[i] = tr * (m.kind == Kind.FIREBALL && day > 0.3 ? 0.9 : 1.0);

			double frac = (double) i / ns;
			wCore[i] = m.coreW * rp.size() * (0.45 + 0.55 * frac);
			wGlow[i] = m.glowW * rp.size() * (0.5 + 0.5 * frac);
			wTrain[i] = m.glowW * rp.size() * 2.2 * (1 + 0.9 * since / trainTau);
			int c = mix(m.trainWarm, m.trainCool, since / (trainTau * 0.8));
			trainRgb[i] = mix(c, SMOKE_RGB, m.dayVisible ? day : 0.0);
		}

		int[] glowRgb = new int[ns + 1], hotRgb = new int[ns + 1];
		java.util.Arrays.fill(glowRgb, m.glowRgb);
		java.util.Arrays.fill(hotRgb, m.hotRgb);

		mesh.ribbon(dirs, wTrain, train, trainRgb, layerR(rp, 0));
		mesh.ribbon(dirs, wGlow, hotGlow, glowRgb, layerR(rp, 1));
		mesh.ribbon(dirs, wCore, hotCore, hotRgb, layerR(rp, 2));

		if (ageR <= m.dur + 0.6) {
			V head = dirs[ns];
			double Lh = light(m, dEnd / m.dur) * m.peak;
			double headA = Lh * horizon(head) * vis * rp.bright();
			if (headA > 0.01) {
				double gr = m.headGlow * rp.size() * (0.65 + 0.5 * Math.min(1.5, Lh));
				double[] ga = scaled(m.kind == Kind.STAR ? GLOW_ALPHA : FIRE_ALPHA, 0.8 * headA * glowDay);
				mesh.disc(head, gr, GLOW_FRAC, ga, m.glowRgb, layerR(rp, 3), 10);
				double cr = m.headCore * rp.size() * (0.8 + 0.3 * Math.min(1.5, Lh));
				double[] ca = scaled(CORE_ALPHA, headA);
				mesh.disc(head, cr, CORE_FRAC, ca, m.hotRgb, layerR(rp, 4), 8);
			}
		}
	}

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
		double ageR = c.age + rp.partial();
		// fixed fade times (10 s in, 15 s out) so even a 20-minute comet shows up quickly
		double fade = smooth01(ageR / 200.0) * smooth01((c.life - ageR) / 300.0);
		double dayHit = c.bright > 1.2 ? 0.55 : 0.93;
		double vis = rp.rainVis() * (1 - dayHit * rp.day()) * fade * rp.bright();
		if (vis < 0.004) return;

		V cc = c.c0.add(c.vel.mul(ageR)).norm();
		V headW = cc.rotZ(rp.phase());
		if (headW.elevation() < -25 * DEG) return;

		// tail points directly away from the sun (the sun sits at the celestial "up" point)
		V sun = V.UP;
		double cosT = cc.dot(sun);
		double sinT = Math.sqrt(Math.max(0, 1 - cosT * cosT));
		V u1 = cc.sub(sun.mul(cosT));
		u1 = u1.len() < 1e-6 ? cc.anyPerp() : u1.norm();
		V tail = u1.mul(cosT).sub(sun.mul(sinT)).norm();
		V bin = cc.cross(tail).norm();

		double size = rp.size();
		double lenMul = Math.sqrt(rp.trail());
		int ns = 28;
		int ionRgb = 0x8CBEFF, dustRgb = 0xFFECCB;
		double ionLen = c.ionLen * lenMul, dustLen = c.dustLen * lenMul;
		double k = c.bright;

		// dust tail: broad, curved, yellowish
		{
			V[] d = tailDirs(cc, tail, bin, dustLen, ns, c.curve, 2.0, 0.0, 0.0, rp.phase());
			double[] w = new double[ns + 1], a = new double[ns + 1];
			int[] rgb = new int[ns + 1];
			for (int i = 0; i <= ns; i++) {
				double f = (double) i / ns;
				w[i] = (0.8 + 6.5 * f) * DEG * size * Math.min(1.4, k);
				a[i] = 0.40 * k * Math.pow(1 - f, 1.2) * horizon(d[i]) * vis;
				rgb[i] = dustRgb;
			}
			mesh.ribbon(d, w, a, rgb, layerR(rp, 0));
			double[] w2 = new double[ns + 1], a2 = new double[ns + 1];
			for (int i = 0; i <= ns; i++) { w2[i] = w[i] * 0.45; a2[i] = a[i] * 0.8; }
			mesh.ribbon(d, w2, a2, rgb, layerR(rp, 1));
		}

		// ion tail: thin, straight, blue, with a couple of fainter streamers
		{
			V[] d = tailDirs(cc, tail, bin, ionLen, ns, 0.0, 1.0, 0.010, c.wobPhase, rp.phase());
			double[] wg = new double[ns + 1], ag = new double[ns + 1], wc = new double[ns + 1], ac = new double[ns + 1];
			int[] rgb = new int[ns + 1];
			for (int i = 0; i <= ns; i++) {
				double f = (double) i / ns;
				double fall = Math.pow(1 - f, 1.7) * horizon(d[i]) * vis;
				wc[i] = (0.11 + 0.65 * f) * DEG * size;
				ac[i] = 0.62 * k * fall;
				wg[i] = wc[i] * 2.6;
				ag[i] = 0.30 * k * fall;
				rgb[i] = ionRgb;
			}
			mesh.ribbon(d, wg, ag, rgb, layerR(rp, 2));
			mesh.ribbon(d, wc, ac, rgb, layerR(rp, 3));

			for (int sgn = -1; sgn <= 1; sgn += 2) {
				V[] sd = tailDirs(cc, tail, bin, ionLen * 0.72, 22, sgn * (1.3 + 0.5 * c.wobPhase / 6.28) * DEG, 0.6,
						0.006, c.wobPhase + sgn, rp.phase());
				double[] sw = new double[23], sa = new double[23];
				int[] sr = new int[23];
				for (int i = 0; i <= 22; i++) {
					double f = (double) i / 22;
					sw[i] = (0.06 + 0.30 * f) * DEG * size;
					sa[i] = 0.34 * k * Math.pow(1 - f, 1.5) * horizon(sd[i]) * vis;
					sr[i] = ionRgb;
				}
				mesh.ribbon(sd, sw, sa, sr, layerR(rp, 4));
			}
		}

		// head: faint halo, bright coma, tiny nucleus
		double hz = horizon(headW) * vis;
		if (hz > 0.004) {
			mesh.disc(headW, 3.2 * DEG * size, new double[] {0, 0.4, 1}, new double[] {0.10 * hz * k, 0.035 * hz * k, 0},
					0xBCDCFF, layerR(rp, 5), 12);
			mesh.disc(headW, 1.4 * DEG * size, GLOW_FRAC, scaled(GLOW_ALPHA, 0.75 * hz * Math.min(1.3, k)),
					0xE8F3FF, layerR(rp, 6), 12);
			mesh.disc(headW, 0.26 * DEG * size, CORE_FRAC, scaled(CORE_ALPHA, Math.min(1.0, hz * 1.2)),
					0xFFFCEB, layerR(rp, 7), 8);
		}
	}
}
