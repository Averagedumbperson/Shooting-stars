package dev.shootingstars.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Meteors as real 3D objects flying through a thin model of the atmosphere.
 *
 * Every body has a position and velocity in world space. Air gets denser as it descends; heating
 * strips off mass (ablation), and brightness follows the mass-loss rate, so a meteor brightens as it
 * sinks, peaks near the end, then drops away. When the air pressure on a body exceeds its strength it
 * breaks apart, and large ones can disintegrate in a single airburst. Trails are kept as real 3D
 * paths that the wind twists as they age.
 */
final class Meteors {
	static final double DEG = Math.PI / 180.0;
	/** Debug switch used by the headless tests: bit 1 smoke, 2 train, 4 afterglow, 8 hot wake, 16 heads, 32 embers. */
	static int debugMask = 63;

	enum Kind { SPORADIC, BRIGHT, SHOWER, FIREBALL, BOLIDE, GRAZER, FRAGMENT }

	record Palette(int hot, int glow, int train) { }

	record Shower(String name, double speed, int hot, int glow, int train, double trainChance, double brightChance, double rate) { }

	static final Shower[] SHOWERS = {
			new Shower("Perseids", 1.25, 0xFFF4E0, 0xFFD08A, 0xFFC080, 0.30, 0.20, 1.0),
			new Shower("Geminids", 0.85, 0xFFF1D0, 0xFFB347, 0xFFA860, 0.05, 0.28, 1.2),
			new Shower("Leonids", 1.45, 0xF0FFF6, 0x8CFFC4, 0xA8FFC8, 0.55, 0.25, 0.8),
			new Shower("Lyrids", 1.15, 0xF2F6FF, 0xA8C8FF, 0xB0D0FF, 0.35, 0.18, 0.9),
			new Shower("Orionids", 1.40, 0xFFFBE8, 0xDDEE90, 0xCCEE90, 0.40, 0.15, 0.7),
			new Shower("Quadrantids", 1.05, 0xEAF2FF, 0x7FB0FF, 0x90B8FF, 0.10, 0.30, 1.1),
	};

	/** Everything the simulation needs to know about the world this tick. */
	record Ctx(Config cfg, V cam, double radius, V look, double phase, Shower shower, V showerDir, Object mc) { }

	// ------------------------------------------------------------------------------------------
	// state
	// ------------------------------------------------------------------------------------------

	/** One glowing slice of a trail. */
	static final class P {
		double x, y, z, t, L, r, rb, hot;
		int k;
	}

	static final class Trail {
		final ArrayList<P> pts = new ArrayList<>();
		long seed;
		int counter;
		Palette pal;
		boolean starLike;
		double tauHot = 4, tauAft = 14, tauTrain = 1, tauSmoke = 1;
		double aftAmp = 0.4, trainAmp, smokeAmp;
		double dayVal = 0.015, peak = 1;
		double endAt = -1, expireAt = Double.MAX_VALUE;
	}

	static final class Body {
		Kind kind;
		Trail trail;
		boolean primary, alive = true;
		V start, dir, pos = V.ZERO, vel = V.ZERO;
		double len, dur, ease, v0, vn = 1;
		double mass = 1, bigness, sigma, lumK, size, age, peak, lastL, delay;
		double yBase;
		double hu = 4.4, lambda = 50, rho = 0.01;
		double flare, flick, flickFreq, flickPhase, beadAmp;
		int flareTick = -1, fragTick = -1, shedTick = -1, dustTick = -1, burstTick = -1, fragCount;
		double flareAmp;
		boolean crumble;
		int gen;
		double kdec = 0.004;
		long seed;
		boolean glowing = true;
	}

	static final class Ember {
		double x, y, z, vx, vy, vz, t0, life, size;
		boolean tiny;
	}

	static final class Puff {
		V pos, vel;
		double r0, growth, life, t0, hotness;
		long seed;
	}

	static final class Burst {
		V pos, dir;
		double t0, radius, energy;
		long seed;
		Palette pal;
		final List<Puff> puffs = new ArrayList<>();
	}

	static final class Boom {
		double at;
		boolean big;
		double volume;
	}

	private final Random rnd = new Random();
	double now;
	final List<Body> bodies = new ArrayList<>();
	final List<Trail> trails = new ArrayList<>();
	final List<Ember> embers = new ArrayList<>();
	final List<Burst> bursts = new ArrayList<>();
	private final List<Boom> booms = new ArrayList<>();

	void clear() {
		bodies.clear();
		trails.clear();
		embers.clear();
		bursts.clear();
		booms.clear();
	}

	int eventCount() { return bodies.size(); }

	// ------------------------------------------------------------------------------------------
	// colours
	// ------------------------------------------------------------------------------------------

	private static int hsv(double h, double s, double v) {
		double hh = (h - Math.floor(h)) * 6.0;
		int i = (int) hh;
		double f = hh - i;
		double p = v * (1 - s), q = v * (1 - s * f), t = v * (1 - s * (1 - f));
		double r, g, b;
		switch (i) {
			case 0 -> { r = v; g = t; b = p; }
			case 1 -> { r = q; g = v; b = p; }
			case 2 -> { r = p; g = v; b = t; }
			case 3 -> { r = p; g = q; b = v; }
			case 4 -> { r = t; g = p; b = v; }
			default -> { r = v; g = p; b = q; }
		}
		return ((int) Math.round(r * 255) << 16) | ((int) Math.round(g * 255) << 8) | (int) Math.round(b * 255);
	}

	/**
	 * Meteor colours come from the metals they carry: sodium glows orange-yellow, magnesium blue-white
	 * to green, nickel green, iron yellow, and speed shifts the mix. mode 0 picks like real life.
	 */
	private Palette palette(int mode, boolean fire) {
		double r = rnd.nextDouble();
		switch (mode) {
			case 1: return new Palette(0xFFFFFF, 0xDDE6F5, 0xE8EEF8);
			case 2: return new Palette(0xE6F0FF, 0x6FA8FF, 0x9CC4FF);
			case 3: return new Palette(0xEBFFF0, 0x6EFFAE, 0x9CFFCA);
			case 4: return new Palette(0xFFF3DC, 0xFFA050, 0xFFB070);
			case 5: {
				int glow = hsv(rnd.nextDouble(), 0.65, 1.0);
				return new Palette(Mesh.mixRgb(glow, 0xFFFFFF, 0.85), glow, Mesh.mixRgb(glow, 0xFFFFFF, 0.35));
			}
			default:
				if (fire) {
					if (r < 0.50) return new Palette(0xFFF6E4, 0xFFAB5A, 0xFFA864);   // sodium / iron: orange-yellow
					if (r < 0.75) return new Palette(0xF0FFF2, 0x6DFFB0, 0x8EFFC0);   // nickel / magnesium: green
					return new Palette(0xF2F6FF, 0x8EB8FF, 0xB4CCFF);                 // magnesium: blue-white
				}
				if (r < 0.62) return new Palette(0xEEF3FF, 0x9CC0FF, 0xB8D0FF);
				if (r < 0.80) return new Palette(0xFFF5DC, 0xFFC878, 0xFFD9A0);
				if (r < 0.94) return new Palette(0xEBFFF0, 0x6EFFAE, 0x9CFFCA);
				return new Palette(0xFFEEDD, 0xFF8C6E, 0xFFB39A);
		}
	}

	// ------------------------------------------------------------------------------------------
	// geometry helpers for placing events
	// ------------------------------------------------------------------------------------------

	private V randomTangent(V p) {
		V e1 = p.anyPerp();
		V e2 = p.cross(e1).norm();
		double a = rnd.nextDouble() * 2 * Math.PI;
		return e1.mul(Math.cos(a)).add(e2.mul(Math.sin(a))).norm();
	}

	private V radialDir(Ctx c, boolean test, double elMin, double elMax) {
		if (test) {
			V lk = c.look();
			double el = Math.max(28 * DEG, Math.min(58 * DEG, lk.elevation()));
			return V.fromElAz(el, Math.atan2(lk.z(), lk.x()));
		}
		return V.fromElAz((elMin + rnd.nextDouble() * (elMax - elMin)) * DEG, rnd.nextDouble() * 2 * Math.PI);
	}

	private V travelDir(V r, boolean test, double maxPsiDeg) {
		V t;
		double psi = 0;
		if (test) {
			t = r.cross(V.UP).norm().mul(rnd.nextBoolean() ? 1 : -1);
			t = new V(t.x(), -0.28, t.z()).norm();
		} else {
			t = randomTangent(r);
			if (t.y() > 0.1 && rnd.nextDouble() < 0.85) t = new V(t.x(), -Math.abs(t.y()), t.z()).norm();
			psi = (rnd.nextDouble() * 2 - 1) * maxPsiDeg * DEG;
		}
		V d = t.mul(Math.cos(psi)).add(r.mul(Math.sin(psi))).norm();
		return steepen(d, 0.22 + 0.3 * rnd.nextDouble());
	}

	/** Makes sure a path descends at least a little (real meteors always fall into thicker air). */
	private static V steepen(V d, double minDrop) {
		if (d.y() <= -minDrop) return d;
		double h = Math.sqrt(Math.max(1e-9, d.x() * d.x() + d.z() * d.z()));
		double hy = Math.sqrt(1 - minDrop * minDrop);
		return new V(d.x() / h * hy, -minDrop, d.z() / h * hy);
	}

	/** Finds a path whose middle sits at distance D from the camera. Returns {start, direction} or null. */
	private V[] placePath(Ctx c, boolean test, double D, double len, V fixedDir, double elMin, double elMax,
						  double maxPsi, double minEndAlt) {
		for (int attempt = 0; attempt < 18; attempt++) {
			V r = radialDir(c, test, elMin, elMax);
			V d = fixedDir != null ? fixedDir : travelDir(r, test, maxPsi);
			V mid = c.cam().add(r.mul(D));
			V start = mid.sub(d.mul(len / 2));
			V end = mid.add(d.mul(len / 2));
			if (end.y() - c.cam().y() < minEndAlt || start.y() - c.cam().y() > 900) {
				if (test) len *= 0.85;
				continue;
			}
			// keep both ends inside the distance range known to be drawn, and away from the camera
			double limit = 1.15 * c.radius();
			if (start.sub(c.cam()).len() > limit || end.sub(c.cam()).len() > limit) continue;
			V rel = start.sub(c.cam());
			double tp = Math.max(0, Math.min(len, -rel.dot(d)));
			if (rel.add(d.mul(tp)).len() < 0.35 * D) continue;
			return new V[] {start, d};
		}
		return null;
	}

	// ------------------------------------------------------------------------------------------
	// building bodies
	// ------------------------------------------------------------------------------------------

	/** Works out how fast this body loses mass and how bright it gets, from the air it will fly through. */
	private void calibrate(Body b, double endFrac, double peak, int keyTick) {
		int T = (int) b.dur;
		double[] rho = new double[T], vn3 = new double[T], vn5 = new double[T];
		for (int k = 0; k < T; k++) {
			double tau = (k + 0.5) / T;
			double g = 1 - Math.pow(1 - tau, b.ease);
			rho[k] = Math.exp(-b.hu * (1 - g));
			double vn = Math.pow(1 - tau, b.ease - 1);
			vn3[k] = vn * vn * vn;
			vn5[k] = vn3[k] * vn * vn;
		}
		double lo = 1e-6, hi = 1e5;
		for (int it = 0; it < 60; it++) {
			double mid = Math.sqrt(lo * hi);
			double m = 1;
			for (int k = 0; k < T && m > 0; k++) m = Math.max(0, m - mid * rho[k] * vn3[k] * Math.pow(m, 2.0 / 3.0));
			if (m < endFrac) hi = mid; else lo = mid;
		}
		b.sigma = Math.sqrt(lo * hi);
		double m = 1, lmax = 1e-12;
		int key = keyTick <= 0 ? T : Math.min(T, keyTick);
		for (int k = 0; k < key; k++) {
			double mm = Math.pow(m, 2.0 / 3.0);
			lmax = Math.max(lmax, rho[k] * vn5[k] * mm);
			m = Math.max(0, m - b.sigma * rho[k] * vn3[k] * mm);
		}
		b.lumK = peak / lmax;
	}

	private Body build(Ctx c, Kind kind, V start, V dir, double len, double dur, double ease, double endFrac,
					   double peak, double bigness, double size, Palette pal, boolean starLike, double dayVal, int keyTick) {
		Body b = new Body();
		b.kind = kind;
		b.primary = true;
		b.start = start;
		b.dir = dir;
		b.len = len;
		b.dur = Math.max(4, Math.round(dur));
		b.ease = ease;
		b.bigness = bigness;
		b.size = size;
		b.peak = peak;
		b.seed = rnd.nextLong();
		b.yBase = c.cam().y() + 10;
		b.hu = kind == Kind.GRAZER ? 1.2 : (kind == Kind.BOLIDE ? 3.6 : 4.4);
		b.pos = start;
		b.v0 = len / b.dur * ease;
		b.vel = dir.mul(b.v0);
		b.lambda = len / Math.max(0.5, b.hu);
		b.flickFreq = 20 + rnd.nextDouble() * 25;
		b.flickPhase = rnd.nextDouble() * 6.28;
		Trail t = new Trail();
		t.seed = b.seed;
		t.pal = pal;
		t.starLike = starLike;
		t.dayVal = dayVal;
		t.peak = peak;
		b.trail = t;
		calibrate(b, endFrac, peak, keyTick);
		return b;
	}

	private void add(Body b) {
		bodies.add(b);
		trails.add(b.trail);
	}

	private void persistentTrain(Trail t, Config cfg, double chance, double amp, double tauMin, double tauMax) {
		if (rnd.nextDouble() < chance * cfg.trainChance / 100.0) {
			t.trainAmp = amp * (0.7 + 0.6 * rnd.nextDouble());
			t.tauTrain = tauMin + rnd.nextDouble() * (tauMax - tauMin);
		}
	}

	// ------------------------------------------------------------------------------------------
	// spawning
	// ------------------------------------------------------------------------------------------

	/** A shooting star: small, fast, usually a thin streak with a short afterglow. In a shower, on the shower's tracks. */
	void spawnSporadic(Ctx c, boolean test, Shower sh) {
		Config cfg = c.cfg();
		boolean inShower = sh != null && c.showerDir() != null && !test;
		boolean bright = rnd.nextDouble() < Math.min(0.95, (cfg.starBrightChance / 100.0) * (inShower ? 1.0 + sh.brightChance() : 1.0));
		double mag = Math.pow(rnd.nextDouble(), 1.9);
		double peak = (0.22 + 0.78 * mag) * (bright ? 1.9 : 1.0);
		if (test) peak = Math.max(peak, 0.95);
		double speedMul = Math.max(0.2, cfg.starSpeed / 100.0);

		for (int attempt = 0; attempt < 6; attempt++) {
			double D = c.radius() * (0.45 + 0.45 * rnd.nextDouble());
			double len, dur;
			V fixedDir = null;
			if (inShower) {
				fixedDir = c.showerDir().add(new V(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).mul(0.006)).norm();
				dur = 9 + rnd.nextDouble() * 12;
				double v0 = 9.5 * sh.speed() * speedMul;
				len = v0 * dur / 1.1 * (cfg.starLength / 100.0);
			} else {
				double theta = (8 + rnd.nextDouble() * 26) * cfg.starLength / 100.0;
				len = theta * DEG * D;
				dur = (8 + rnd.nextDouble() * 18) / speedMul;
			}
			V[] path = placePath(c, test, D, len, fixedDir, 14, 74, 38, 40);
			if (path == null) continue;

			double thetaS = (0.07 + 0.05 * Math.sqrt(peak)) * (bright ? 1.3 : 1.0) * cfg.starSize / 100.0;
			Palette pal = inShower ? new Palette(sh.hot(), sh.glow(), sh.train()) : palette(cfg.starColors, false);
			Kind kind = inShower ? Kind.SHOWER : (bright ? Kind.BRIGHT : Kind.SPORADIC);
			double dayVal = test ? 0.7 : (bright && rnd.nextDouble() < 0.1 ? 0.5 : 0.015);
			Body b = build(c, kind, path[0], path[1], len, dur, 1.1, 0.003, peak, 0.02 + 0.03 * rnd.nextDouble(),
					thetaS * DEG * D, pal, true, dayVal, 0);
			Trail t = b.trail;
			t.tauHot = 2.5 + rnd.nextDouble() * 1.8;
			t.tauAft = 9 + rnd.nextDouble() * 12;
			t.aftAmp = 0.4;
			double chance = inShower ? sh.trainChance() : (bright ? 0.35 : 0.10);
			persistentTrain(t, cfg, chance, 0.16 * (bright ? 1.5 : 1.0) * cfg.starAfterglow / 100.0, 150, 600);
			double fl = cfg.starFlicker / 100.0;
			b.beadAmp = 0.10 * fl;
			b.flick = (0.05 + 0.07 * rnd.nextDouble()) * fl;
			if (bright && rnd.nextDouble() < 0.5) {
				b.flareTick = (int) (b.dur * (0.3 + 0.5 * rnd.nextDouble()));
				b.flareAmp = 0.5 + 0.6 * rnd.nextDouble();
			}
			add(b);
			return;
		}
	}

	/** A slow, brilliant fireball. May flare, shed pieces, crumble into a string of fragments, and leave smoke. */
	void spawnFireball(Ctx c, boolean test) {
		Config cfg = c.cfg();
		if (!test) {
			if (rnd.nextDouble() < cfg.airburstChance / 100.0) {
				spawnBolide(c, false);
				return;
			}
			if (rnd.nextDouble() < cfg.processionChance / 100.0) {
				spawnProcession(c);
				return;
			}
		}
		double D = c.radius() * (0.45 + 0.4 * rnd.nextDouble());
		double len = (22 + rnd.nextDouble() * 38) * cfg.fbLength / 100.0 * DEG * D;
		double dur = Math.max(14, (40 + rnd.nextDouble() * 75) / Math.max(0.2, cfg.fbSpeed / 100.0));
		V[] path = placePath(c, test, D, len, null, 18, 62, 30, 45);
		if (path == null) return;
		double peak = 0.9 + rnd.nextDouble() * 0.7;
		double size = D * (0.22 + 0.12 * rnd.nextDouble()) * DEG * cfg.fbSize / 100.0;
		Palette pal = palette(cfg.fbColors, true);
		double fragChance = test ? Math.max(0.7, cfg.fbFragChance / 100.0) : cfg.fbFragChance / 100.0;
		int T = (int) Math.max(4, Math.round(dur));
		int fragTick = rnd.nextDouble() < fragChance ? (int) (T * (0.35 + 0.4 * rnd.nextDouble())) : -1;
		int key = fragTick > 0 ? Math.min(T, fragTick + 3) : T;
		Body b = build(c, Kind.FIREBALL, path[0], path[1], len, dur, 1.25 + rnd.nextDouble() * 0.25, 0.02, peak,
				0.15 + 0.25 * rnd.nextDouble(), size, pal, false, 0.85, key);
		fireStyle(b, cfg, 0.8, 0.28);
		b.beadAmp = 0.1;
		b.flick = 0.05;
		if (cfg.fbFlares && rnd.nextDouble() < 0.7) {
			b.flareTick = (int) (b.dur * (0.3 + 0.5 * rnd.nextDouble()));
			b.flareAmp = 0.6 + rnd.nextDouble();
		}
		if (fragTick > 0) {
			b.fragTick = fragTick;
			b.fragCount = 2 + rnd.nextInt(4);
			b.crumble = rnd.nextDouble() < cfg.crumbleChance / 100.0;
		}
		if (rnd.nextDouble() < 0.5) b.shedTick = (int) (b.dur * (0.2 + 0.3 * rnd.nextDouble()));
		add(b);
		if (peak > 1.15) scheduleBoom(c, b.pos, false, 0.35 + 0.2 * rnd.nextDouble());
	}

	private void fireStyle(Body b, Config cfg, double trainChance, double smoke) {
		Trail t = b.trail;
		t.tauHot = 5 + rnd.nextDouble() * 4;
		t.tauAft = 28 + rnd.nextDouble() * 26;
		t.aftAmp = 0.45;
		t.tauSmoke = 600 + rnd.nextDouble() * 700;
		t.smokeAmp = smoke;
		persistentTrain(t, cfg, trainChance, 0.22, 300, 900);
	}

	/** A large body that disintegrates in a single airburst: flash, fireball, shock ring, debris and a dust cloud. */
	void spawnBolide(Ctx c, boolean test) {
		Config cfg = c.cfg();
		double D = c.radius() * (0.55 + 0.35 * rnd.nextDouble());
		double len = (26 + rnd.nextDouble() * 30) * DEG * D;
		double dur = Math.max(30, (60 + rnd.nextDouble() * 70) / Math.max(0.2, cfg.fbSpeed / 100.0));
		V[] path = placePath(c, test, D, len, null, 20, 60, 25, 50);
		if (path == null) return;
		double peak = 2.4 + rnd.nextDouble() * 1.6;
		double size = D * (0.5 + 0.35 * rnd.nextDouble()) * DEG * cfg.fbSize / 100.0;
		int T = (int) Math.max(4, Math.round(dur));
		int burst = (int) (T * (0.58 + 0.2 * rnd.nextDouble()));
		Body b = build(c, Kind.BOLIDE, path[0], path[1], len, dur, 1.3 + rnd.nextDouble() * 0.25, 0.3, peak,
				0.6 + 0.4 * rnd.nextDouble(), size, palette(cfg.fbColors, true), false, 0.95, burst);
		fireStyle(b, cfg, 1.0, 0.5);
		b.trail.tauSmoke = 1500 + rnd.nextDouble() * 900;
		b.trail.trainAmp = Math.max(b.trail.trainAmp, 0.14);
		b.trail.tauTrain = Math.max(b.trail.tauTrain, 700);
		b.beadAmp = 0.1;
		b.flick = 0.05;
		b.dustTick = (int) (b.dur * 0.25);
		b.shedTick = (int) (b.dur * 0.4);
		b.burstTick = burst;
		add(b);
		scheduleBoom(c, path[0].add(path[1].mul(len * 0.65)), true, 0.9);
	}

	/** An earthgrazer: a long, slow, low skim across the sky that does not burn up. */
	void spawnGrazer(Ctx c) {
		Config cfg = c.cfg();
		double D = c.radius() * (0.7 + 0.3 * rnd.nextDouble());
		double len = (55 + rnd.nextDouble() * 30) * DEG * D * cfg.starLength / 100.0;
		double dur = (90 + rnd.nextDouble() * 60) / Math.max(0.2, cfg.starSpeed / 100.0);
		for (int attempt = 0; attempt < 12; attempt++) {
			V r = V.fromElAz((7 + rnd.nextDouble() * 9) * DEG, rnd.nextDouble() * 2 * Math.PI);
			V d = r.cross(V.UP).norm().mul(rnd.nextBoolean() ? 1 : -1);
			d = new V(d.x(), -0.035, d.z()).norm();
			V mid = c.cam().add(r.mul(D));
			V start = mid.sub(d.mul(len / 2));
			if (mid.y() - c.cam().y() < 28) continue;
			double peak = 0.7 + rnd.nextDouble() * 0.5;
			Body b = build(c, Kind.GRAZER, start, d, len, dur, 1.05, 0.55, peak, 0.1, D * 0.16 * DEG * cfg.starSize / 100.0,
					palette(cfg.starColors, true), true, 0.2, 0);
			Trail t = b.trail;
			t.tauHot = 8 + rnd.nextDouble() * 4;
			t.tauAft = 40;
			t.aftAmp = 0.4;
			persistentTrain(t, cfg, 0.5, 0.2, 300, 800);
			b.beadAmp = 0.18;
			b.flick = 0.06;
			add(b);
			return;
		}
	}

	/** A "meteor procession": a train of bodies from one object that broke up before entering, flying in formation. */
	void spawnProcession(Ctx c) {
		Config cfg = c.cfg();
		double D = c.radius() * (0.55 + 0.35 * rnd.nextDouble());
		double len = (30 + rnd.nextDouble() * 25) * DEG * D;
		double dur = Math.max(30, 70 + rnd.nextDouble() * 50);
		V[] path = placePath(c, false, D, len, null, 22, 55, 20, 55);
		if (path == null) return;
		int n = 6 + rnd.nextInt(8);
		Palette pal = palette(cfg.fbColors, true);
		V side = path[1].cross(V.UP).norm();
		V up = path[1].cross(side).norm();
		double ease = 1.2;
		for (int i = 0; i < n && bodies.size() < 90; i++) {
			double peak = 0.45 + rnd.nextDouble() * 0.7;
			V off = side.mul((rnd.nextDouble() * 2 - 1) * 14).add(up.mul((rnd.nextDouble() * 2 - 1) * 7));
			Body b = build(c, Kind.FIREBALL, path[0].add(off), path[1], len, dur, ease, 0.02, peak,
					0.05 + 0.08 * rnd.nextDouble(), D * (0.12 + 0.08 * rnd.nextDouble()) * DEG * cfg.fbSize / 100.0, pal, false, 0.7, 0);
			fireStyle(b, cfg, 0.5, 0.12);
			b.delay = i * (1.5 + rnd.nextDouble() * 3.5);
			b.beadAmp = 0.25;
			b.flick = 0.07;
			add(b);
		}
	}

	// ------------------------------------------------------------------------------------------
	// breaking apart
	// ------------------------------------------------------------------------------------------

	private void kill(Body b, Ctx c) {
		b.alive = false;
		Trail t = b.trail;
		if (t.endAt < 0) {
			t.endAt = now;
			double w = Math.max(1.0, c.cfg().gTrail / 100.0);
			double horizon = Math.max(Math.max(t.tauAft * 6, 80), Math.max(t.trainAmp > 0 ? t.tauTrain * 4.5 : 0, t.smokeAmp > 0 ? t.tauSmoke * 3.5 : 0));
			t.expireAt = now + horizon * w;
		}
	}

	private Body child(Body p, double massFrac, V pos, V vel, Ctx c, double flare, double gain) {
		Body ch = new Body();
		ch.kind = Kind.FRAGMENT;
		ch.primary = false;
		ch.pos = pos;
		ch.vel = vel;
		ch.v0 = Math.max(1e-6, vel.len());
		ch.mass = massFrac;
		ch.bigness = Math.max(0.004, p.bigness * massFrac);
		double pv = Math.max(0.15, p.vn);
		ch.sigma = p.sigma * Math.pow(pv, 3) * 0.55;
		ch.lumK = p.lumK * Math.pow(pv, 5) * gain;
		ch.peak = p.peak;
		ch.size = p.size * Math.max(0.35, Math.cbrt(massFrac)) * 1.1;
		ch.yBase = p.yBase;
		ch.hu = p.hu;
		ch.lambda = p.lambda;
		ch.rho = p.rho;
		ch.seed = rnd.nextLong();
		ch.flare = flare;
		ch.beadAmp = 0.12;
		ch.flick = 0.1;
		ch.flickFreq = 25 + rnd.nextDouble() * 25;
		ch.flickPhase = rnd.nextDouble() * 6.28;
		ch.kdec = 0.006 * (0.8 + 0.5 * rnd.nextDouble());
		ch.gen = p.gen + 1;
		Trail pt = p.trail, t = new Trail();
		t.seed = ch.seed;
		t.pal = pt.pal;
		t.starLike = pt.starLike;
		t.dayVal = pt.dayVal;
		t.peak = pt.peak;
		t.tauHot = pt.tauHot * 1.0;
		t.tauAft = pt.tauAft * 0.8;
		t.aftAmp = pt.aftAmp;
		t.tauSmoke = pt.tauSmoke * 0.8;
		t.smokeAmp = pt.smokeAmp * 0.45;
		t.trainAmp = 0;
		t.tauTrain = 1;
		ch.trail = t;
		// the first slice of the new trail sits exactly where the parent broke
		addSample(ch, pos, ch.lumK * 0.0);
		return ch;
	}

	private void addSample(Body b, V pos, double L) {
		P p = new P();
		p.x = pos.x();
		p.y = pos.y();
		p.z = pos.z();
		p.t = now;
		p.L = L;
		p.r = b.size * (0.55 + 0.45 * Math.min(1.6, Math.sqrt(Math.max(L, 0) / Math.max(b.peak, 1e-6))));
		p.rb = b.size;
		p.hot = Math.max(0.0, Math.min(1.0, 0.35 + 0.65 * L / Math.max(b.peak, 1e-6)));
		p.k = b.trail.counter++;
		b.trail.pts.add(p);
		if (b.trail.pts.size() > 1100) b.trail.pts.remove(0);
	}

	private V velocityOf(Body b) {
		return b.vel;
	}

	/** Peels small pieces off the body without destroying it. */
	private void shed(Body p, Ctx c) {
		if (p.mass < 0.05 || bodies.size() > 120) return;
		int n = 2 + rnd.nextInt(3);
		for (int i = 0; i < n; i++) {
			double frac = p.mass * (0.012 + 0.03 * rnd.nextDouble());
			V v = velocityOf(p);
			V kick = randomTangent(v.norm()).mul(v.len() * (0.05 + 0.07 * rnd.nextDouble()));
			Body ch = child(p, frac, p.pos, v.mul(0.97).add(kick), c, 0.8, 3.0);
			p.mass -= frac;
			bodies.add(ch);
			trails.add(ch.trail);
		}
		p.flare += 0.5;
		spawnEmbers(p.pos, velocityOf(p), (int) Math.round(8 * Math.min(1.6, c.cfg().fbSparks / 100.0)));
	}

	/** Pressure exceeded the body's strength: it splits into pieces that fan out along nearly the same path. */
	private void fragment(Body p, Ctx c) {
		if (p.mass < 0.01 || p.gen > 3 || bodies.size() > 130) {
			return;
		}
		int k = Math.max(2, p.fragCount);
		double dust = 0.12 + 0.25 * rnd.nextDouble();
		double[] w = new double[k];
		double sum = 0;
		for (int i = 0; i < k; i++) {
			w[i] = Math.pow(rnd.nextDouble(), 2.0) + 0.06;
			sum += w[i];
		}
		V v = velocityOf(p);
		V vd = v.len() > 1e-9 ? v.norm() : p.dir;
		for (int i = 0; i < k; i++) {
			double frac = p.mass * (1 - dust) * w[i] / sum;
			V kick = randomTangent(vd).mul(v.len() * (0.08 + 0.17 * rnd.nextDouble()));
			Body ch = child(p, frac, p.pos, v.mul(0.97 + 0.04 * rnd.nextDouble()).add(kick), c, 1.0 + 1.2 * rnd.nextDouble(), 2.4);
			if (p.crumble && ch.gen < 3 && frac > 0.04) {
				ch.fragTick = 6 + rnd.nextInt(16);
				ch.fragCount = 2 + rnd.nextInt(2);
				ch.crumble = true;
			}
			bodies.add(ch);
			trails.add(ch.trail);
		}
		spawnEmbers(p.pos, v, (int) Math.round(18 * Math.min(1.6, c.cfg().fbSparks / 100.0)));
		kill(p, c);
	}

	/** Catastrophic disintegration: the biggest event. */
	private void airburst(Body p, Ctx c) {
		Config cfg = c.cfg();
		Burst bu = new Burst();
		V v = velocityOf(p);
		bu.pos = p.pos;
		bu.dir = v.len() > 1e-9 ? v.norm() : p.dir;
		bu.t0 = now;
		bu.seed = rnd.nextLong();
		bu.pal = p.trail.pal;
		double dist = Math.max(40, p.pos.sub(c.cam()).len());
		bu.radius = dist * (1.0 + 1.4 * p.bigness) * DEG * cfg.airburstSize / 100.0;
		bu.energy = 0.6 + 1.6 * p.bigness;

		// a spray of fragments, a few large and many small
		int n = (int) Math.round((20 + rnd.nextDouble() * 22) * cfg.debris / 100.0);
		n = Math.max(0, Math.min(n, 70));
		double dust = 0.3;
		double[] w = new double[Math.max(1, n)];
		double sum = 0;
		for (int i = 0; i < n; i++) {
			w[i] = Math.pow(rnd.nextDouble(), 2.6) + 0.02;
			sum += w[i];
		}
		for (int i = 0; i < n && bodies.size() < 150; i++) {
			double frac = Math.max(0.004, p.mass * (1 - dust) * w[i] / sum);
			// the spray outruns the fireball: speeds scale with the explosion's size, not with the parent's speed
			V kick = new V(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).norm()
					.mul(bu.radius / 11.0 * (0.35 + 1.1 * rnd.nextDouble()));
			V fv = v.mul(0.86 + 0.12 * rnd.nextDouble()).add(kick);
			Body ch = child(p, frac, p.pos, fv, c, 1.5 + 2.0 * rnd.nextDouble(), 9.0);
			ch.kdec = 0.012 * (0.8 + 0.6 * rnd.nextDouble());
			ch.trail.smokeAmp *= 0.35;
			bodies.add(ch);
			trails.add(ch.trail);
		}
		spawnEmbers(p.pos, v, (int) Math.round(40 * Math.min(1.6, cfg.fbSparks / 100.0)), bu.radius / 14.0);

		// dust and vapour left along the last stretch of the path and around the burst
		int puffs = (int) Math.round(16 * cfg.dustCloud / 100.0);
		for (int i = 0; i < puffs; i++) {
			Puff pf = new Puff();
			double behind = Math.pow(rnd.nextDouble(), 1.4) * p.len * 0.22;
			V scatter = new V(rnd.nextGaussian(), rnd.nextGaussian() * 0.6, rnd.nextGaussian()).mul(bu.radius * 0.45);
			pf.pos = p.pos.sub(bu.dir.mul(behind)).add(scatter);
			pf.vel = new V((rnd.nextDouble() - 0.5) * 0.03, 0.004 + 0.016 * rnd.nextDouble(), (rnd.nextDouble() - 0.5) * 0.03);
			pf.r0 = bu.radius * (0.25 + 0.4 * rnd.nextDouble());
			pf.growth = pf.r0 * (0.5 + 0.8 * rnd.nextDouble()) / 6.0;
			pf.life = 1500 + rnd.nextDouble() * 2000;
			pf.t0 = now;
			pf.hotness = 0.5 + 0.5 * rnd.nextDouble();
			pf.seed = rnd.nextLong();
			bu.puffs.add(pf);
		}
		bursts.add(bu);
		scheduleBoom(c, p.pos, true, Math.min(1.0, 0.6 + 0.4 * bu.energy));
		kill(p, c);
	}

	private void spawnEmbers(V pos, V vel, int count) {
		spawnEmbers(pos, vel, count, vel.len() * 0.05);
	}

	private void spawnEmbers(V pos, V vel, int count, double spread) {
		for (int i = 0; i < count && embers.size() < 260; i++) {
			Ember e = new Ember();
			e.x = pos.x();
			e.y = pos.y();
			e.z = pos.z();
			V k = new V(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).mul(spread);
			V ev = vel.mul(0.55 + 0.4 * rnd.nextDouble()).add(k);
			e.vx = ev.x();
			e.vy = ev.y();
			e.vz = ev.z();
			e.t0 = now;
			e.life = 10 + rnd.nextDouble() * 26;
			e.size = 0.12 + 0.18 * rnd.nextDouble();
			embers.add(e);
		}
	}

	private void scheduleBoom(Ctx c, V where, boolean big, double volume) {
		if (!c.cfg().sounds) return;
		double dist = where.sub(c.cam()).len();
		Boom b = new Boom();
		double seconds = 2.5 + dist / 110.0 + (big ? 1.5 + 2.0 * rnd.nextDouble() : 0.5 * rnd.nextDouble());
		b.at = now + seconds * 20;
		b.big = big;
		b.volume = volume;
		booms.add(b);
	}

	// ------------------------------------------------------------------------------------------
	// per-tick update
	// ------------------------------------------------------------------------------------------

	void tick(Ctx c) {
		now += 1;
		for (int i = bodies.size() - 1; i >= 0; i--) {
			Body b = bodies.get(i);
			if (b.alive) step(b, c);
			if (!b.alive) bodies.remove(i);
		}
		for (int i = embers.size() - 1; i >= 0; i--) {
			Ember e = embers.get(i);
			if (now - e.t0 > e.life) {
				embers.remove(i);
				continue;
			}
			e.x += e.vx;
			e.y += e.vy;
			e.z += e.vz;
			e.vx *= 0.96;
			e.vy = e.vy * 0.96 - 0.004;
			e.vz *= 0.96;
		}
		trails.removeIf(t -> t.endAt >= 0 && now > t.expireAt);
		bursts.removeIf(bu -> now - bu.t0 > 4200);
		for (int i = booms.size() - 1; i >= 0; i--) {
			Boom b = booms.get(i);
			if (now < b.at) continue;
			booms.remove(i);
			Config cfg = c.cfg();
			if (!cfg.sounds) continue;
			float vol = (float) Math.max(0.0, Math.min(1.6, b.volume * cfg.soundVolume / 100.0));
			if (vol <= 0.01f) continue;
			if (b.big) {
				Compat.playSound(c.mc(), new String[] {"GENERIC_EXPLODE"}, vol, 0.55f);
				Compat.playSound(c.mc(), new String[] {"LIGHTNING_BOLT_THUNDER"}, vol * 0.8f, 0.5f);
			} else {
				Compat.playSound(c.mc(), new String[] {"LIGHTNING_BOLT_THUNDER", "GENERIC_EXPLODE"}, vol * 0.6f, 0.65f);
			}
		}
	}

	private void step(Body b, Ctx c) {
		if (b.delay > 0) {
			b.delay -= 1;
			return;
		}
		if (b.primary) {
			double tau = (b.age + 0.5) / b.dur;
			if (tau >= 1.0) {
				kill(b, c);
				return;
			}
			double g = 1 - Math.pow(1 - tau, b.ease);
			b.pos = b.start.add(b.dir.mul(b.len * g));
			b.vn = Math.pow(1 - tau, b.ease - 1);
			b.vel = b.dir.mul(b.v0 * b.vn);
			b.rho = Math.exp(-b.hu * (1 - g));
		} else {
			b.vn = b.vel.len() / b.v0;
			b.pos = b.pos.add(b.vel);
			// the fragment keeps falling into thicker air
			b.rho = Math.min(40.0, b.rho * Math.exp(b.vel.len() / Math.max(1e-6, b.lambda)));
			double drag = b.kdec * b.rho * Math.cbrt(1.0 / (b.mass * b.bigness + 1e-3));
			b.vel = b.vel.mul(Math.exp(-drag)).sub(new V(0, 0.0025, 0));
			if (b.vn < 0.2) {
				addSample(b, b.pos, 0);
				kill(b, c);
				return;
			}
		}

		double rho = b.rho;
		double mm = Math.pow(Math.max(b.mass, 1e-9), 2.0 / 3.0);
		double vn = b.vn;
		double L = b.lumK * rho * Math.pow(vn, 5) * mm;
		double dm = b.sigma * rho * vn * vn * vn * mm;
		L *= 1 + b.beadAmp * (2 * Atmos.vnoise(b.seed, b.age * 0.2) - 1) + b.flick * Math.sin(b.age * b.flickFreq + b.flickPhase);
		L *= 1 + b.flare;
		L = Math.min(L, 3.0 * b.peak);
		b.flare *= 0.8;
		b.mass = Math.max(0, b.mass - dm);
		b.lastL = Math.max(0, L);
		addSample(b, b.pos, Math.max(0, L));

		int a = (int) b.age;
		b.age += 1;
		if (a == b.flareTick) {
			b.flare += b.flareAmp;
			spawnEmbers(b.pos, b.vel, (int) Math.round(6 * Math.min(1.6, c.cfg().fbSparks / 100.0)));
		}
		if (a == b.dustTick) {
			b.flare += 0.7;
			spawnEmbers(b.pos, b.vel, 6);
		}
		if (a == b.shedTick) shed(b, c);
		if (a == b.fragTick) {
			fragment(b, c);
			return;
		}
		if (a == b.burstTick) {
			airburst(b, c);
			return;
		}
		if (!b.primary && b.mass < 0.0008) kill(b, c);
	}

	// ------------------------------------------------------------------------------------------
	// rendering
	// ------------------------------------------------------------------------------------------

	static final class RC {
		Config cfg;
		V cam;
		double now, rainVis, day, bright, size, trail, glow, twinkle, color, fade, wind, dv;
		boolean redden;
		int sides, maxSamples, lat, lon, budget;
	}

	private static double soft(double x) { return 1.0 - Math.exp(-1.7 * Math.max(0, x)); }

	private static double smooth01(double x) {
		x = Math.max(0, Math.min(1, x));
		return x * x * (3 - 2 * x);
	}

	private static double horizon(V dir, double fadeRad) {
		return smooth01((dir.elevation() + 0.5 * DEG) / (fadeRad + 0.5 * DEG));
	}

	private static double redness(V dir, RC rc) {
		return rc.redden ? 0.45 * (1.0 - smooth01(dir.elevation() / (22 * DEG))) : 0.0;
	}

	private static int tint(int rgb, double red, double strength) {
		int c = red > 0.001 ? Mesh.mixRgb(rgb, 0xFF9A5A, red) : rgb;
		return strength < 0.999 ? Mesh.mixRgb(c, 0xFFFFFF, 1.0 - strength) : c;
	}

	private static double vis(RC rc, double dayVal) {
		return rc.rainVis * (1.0 - rc.day + rc.day * Math.min(1.2, dayVal * rc.dv));
	}

	/** Glowing metal vapour cools from white through yellow and orange to dull red. */
	private static int heat(Palette p, double T) {
		T = Math.max(0, Math.min(1, T));
		int red = Mesh.mixRgb(0xC8461E, p.glow(), 0.25);
		if (T > 0.66) return Mesh.mixRgb(p.glow(), p.hot(), (T - 0.66) / 0.34);
		if (T > 0.25) return Mesh.mixRgb(red, p.glow(), (T - 0.25) / 0.41);
		return Mesh.mixRgb(0x5A3A32, red, T / 0.25);
	}

	private static V rel(RC rc, double x, double y, double z) {
		return new V(x - rc.cam.x(), y - rc.cam.y(), z - rc.cam.z());
	}

	/** Draws everything. Priority goes to the brightest events if the polygon budget runs out. */
	void render(Mesh mesh, RC rc) {
		for (Burst bu : bursts) addBurst(mesh, bu, rc);
		List<Trail> order = new ArrayList<>(trails);
		order.sort((a, b) -> Double.compare(b.peak, a.peak));
		for (Trail t : order) addTrail(mesh, t, rc);
		if ((debugMask & 16) != 0) for (Body b : bodies) addHead(mesh, b, rc);
		if ((debugMask & 32) != 0) for (Ember e : embers) addEmber(mesh, e, rc);
	}

	private void addTrail(Mesh mesh, Trail tr, RC rc) {
		int n = tr.pts.size();
		if (n < 2 || mesh.quadCount() > rc.budget) return;
		Config cfg = rc.cfg;
		int stride = 1;
		while (n / stride > rc.maxSamples * 2) stride *= 2;
		List<P> sel = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			P p = tr.pts.get(i);
			if (p.k % stride == 0 || i == n - 1) sel.add(p);
		}
		int m = sel.size();
		if (m < 2) return;

		double lw = rc.trail;
		double vis = vis(rc, tr.dayVal);
		if (vis < 0.004) return;
		double bright = rc.bright * (tr.starLike ? cfg.starBrightness : cfg.fbBrightness) / 100.0;
		double after = tr.starLike ? cfg.starAfterglow / 100.0 : 1.0;
		double smokeK = tr.starLike ? 0 : cfg.fbSmoke / 100.0;

		V[] c = new V[m];
		double[] hotR = new double[m], hotA = new double[m], aftR = new double[m], aftA = new double[m];
		double[] trR = new double[m], trA = new double[m], smR = new double[m], smA = new double[m];
		int[] hotC = new int[m], hotE = new int[m], aftC = new int[m], aftE = new int[m];
		int[] trC = new int[m], trE = new int[m], smC = new int[m], smE = new int[m];
		boolean anyHot = false, anyAft = false, anyTr = false, anySm = false;

		for (int i = 0; i < m; i++) {
			P p = sel.get(i);
			double age = Math.max(0, rc.now - p.t);
			V wd = Atmos.windDisp(p.y, tr.seed, age, rc.wind);
			V tb = age > 25 ? Atmos.turbulence(tr.seed, p.k, age, rc.wind) : V.ZERO;
			V rl = rel(rc, p.x, p.y, p.z).add(wd).add(tb);
			c[i] = rl;
			double dist = Math.max(1.0, rl.len());
			V dir = rl.mul(1.0 / dist);
			double hz = horizon(dir, rc.fade);
			double red = redness(dir, rc);
			double base = bright * vis * hz;
			double T = p.hot * Math.exp(-age / (tr.tauHot * lw * 1.8));

			double ha = soft(p.L * Math.exp(-age / (tr.tauHot * lw)) * base);
			hotA[i] = ha;
			hotR[i] = (0.7 * p.rb + 0.3 * p.r) * (0.45 + 0.55 * Math.exp(-age / (tr.tauHot * lw * 2.0)));
			hotC[i] = tint(heat(tr.pal, Math.min(1, T + 0.3)), red, rc.color);
			hotE[i] = tint(heat(tr.pal, T * 0.8), red, rc.color);
			anyHot |= ha > 0.004;

			double lrA = Math.min(1.5, p.L / Math.max(tr.peak, 1e-6));
			double aa = soft(lrA * tr.aftAmp * 0.9 * Math.exp(-age / (tr.tauAft * lw)) * base * rc.glow);
			aftA[i] = aa;
			aftR[i] = p.rb * (0.9 + 0.02 * age);
			aftC[i] = tint(Mesh.mixRgb(tr.pal.glow(), tr.pal.train(), 0.4), red, rc.color);
			aftE[i] = tint(tr.pal.train(), red, rc.color);
			anyAft |= aa > 0.004;

			if (tr.trainAmp > 0) {
				double lr = Math.min(1.5, p.L / Math.max(tr.peak, 1e-6));
				double ta = soft(lr * tr.trainAmp * after * Math.exp(-age / (tr.tauTrain * lw)) * base * rc.glow
						* (0.75 + 0.5 * Atmos.vnoise(tr.seed + 5, p.k * 0.13 + age * 0.002)));
				trA[i] = ta;
				trR[i] = p.rb * Math.min(22, 1.4 + 0.02 * Math.pow(age, 1.05));
				trC[i] = tint(tr.pal.train(), red, rc.color);
				trE[i] = tint(Mesh.mixRgb(tr.pal.train(), 0x806040, 0.4), red, rc.color);
				anyTr |= ta > 0.004;
			}

			if (tr.smokeAmp > 0 && smokeK > 0) {
				double warm = Math.exp(-age / 50.0) * Math.min(1.0, p.L / Math.max(tr.peak, 1e-6));
				double sd = rc.day;
				double sv = rc.rainVis * (1.0 - sd + sd * 0.9);
				double dens = tr.smokeAmp * smokeK * smooth01(age / 30.0) * Math.exp(-age / (tr.tauSmoke * lw))
						* Math.pow(Math.min(1.0, p.L / Math.max(tr.peak, 1e-6)), 0.8) * sv * hz;
				double night = 0.12 + 0.88 * sd;
				double sa = soft(dens * night * 0.75);
				smA[i] = sa;
				smR[i] = p.rb * (1.6 + 0.5 * Math.sqrt(age));
				int grayDay = 0xDADCE2, grayNight = 0x726B68;
				int core = Mesh.mixRgb(grayNight, grayDay, sd);
				core = Mesh.mixRgb(core, tr.pal.glow(), 0.55 * warm * (1 - sd));
				smC[i] = tint(core, red * 0.5, rc.color);
				smE[i] = tint(Mesh.mixRgb(core, sd > 0.5 ? 0x9AA0AA : 0x2A2624, 0.45), red * 0.5, rc.color);
				anySm |= sa > 0.004;
			}
		}

		for (int i = 0; i < Math.min(5, m); i++) {
			double f = smooth01((i + 0.5) / 5.0);
			hotA[i] *= f;
			aftA[i] *= f;
			trA[i] *= f;
			smA[i] *= f;
		}
		if (tr.endAt >= 0) {
			for (int i = 0; i < Math.min(4, m); i++) {
				int j = m - 1 - i;
				double f = smooth01((i + 0.5) / 4.0);
				hotA[j] *= f;
				aftA[j] *= f;
				trA[j] *= f;
				smA[j] *= f;
			}
		}
		int sides = rc.sides;
		if (anySm && (debugMask & 1) != 0) mesh.tube(c, smR, smA, smC, smE, sides, 2.0, 0.0, tr.seed, 0.05);
		if (anyTr && (debugMask & 2) != 0) mesh.tube(c, trR, trA, trC, trE, sides, 3.2, 0.0, tr.seed + 1, 0.06);
		if (anyAft && (debugMask & 4) != 0) mesh.tube(c, aftR, aftA, aftC, aftE, sides, 3.2, 0.0, tr.seed + 2, 0.04);
		if (anyHot && (debugMask & 8) != 0) mesh.tube(c, hotR, hotA, hotC, hotE, sides, 2.6, 0.0, tr.seed + 3, 0.04);
	}

	private void addHead(Mesh mesh, Body b, RC rc) {
		if (!b.alive || b.delay > 0 || b.age < 1 || mesh.quadCount() > rc.budget + 2000) return;
		Config cfg = rc.cfg;
		Trail tr = b.trail;
		boolean starLike = tr.starLike;
		double vis = vis(rc, tr.dayVal);
		if (vis < 0.004) return;
		double bright = rc.bright * (starLike ? cfg.starBrightness : cfg.fbBrightness) / 100.0;
		V rl = rel(rc, b.pos.x(), b.pos.y(), b.pos.z());
		double dist = Math.max(1.0, rl.len());
		V dir = rl.mul(1.0 / dist);
		double hz = horizon(dir, rc.fade);
		double red = redness(dir, rc);
		double L = b.lastL;
		double rel = Math.sqrt(Math.max(L, 0) / Math.max(b.peak, 1e-6));
		double tw = 1.0 + 0.07 * rc.twinkle * Math.sin(b.age * 1.9 + b.flickPhase);
		double a = L * bright * vis * hz * tw;
		if (a < 0.004) return;
		double r = b.size * (0.7 + 0.5 * Math.min(1.5, rel)) * (1 + 0.35 * Math.min(2, b.flare)) * rc.size
				* (starLike ? cfg.starSize : cfg.fbSize) / 100.0;
		V axis = b.vel.len() > 1e-9 ? b.vel.norm() : b.dir;
		int hot = tint(tr.pal.hot(), red, rc.color), glow = tint(tr.pal.glow(), red, rc.color);
		long seed = b.seed;
		int lat = rc.lat, lon = rc.lon;
		double sh = rc.glow;
		// white-hot core inside layers of cooler plasma, like a glowing teardrop
		mesh.blob(rl, axis, r * 9, r * 14, r * 9, glow, glow, soft(a * 0.12 * sh), 2.6, 0.9, false, lat, lon, seed, 0);
		mesh.blob(rl, axis, r * 3.8, r * 9, r * 3.8, glow, glow, soft(a * 0.3 * sh), 2.1, 0.85, false, lat, lon, seed, 0);
		mesh.blob(rl, axis, r * 1.8, r * 4.5, r * 1.8, glow, hot, soft(a * 0.65), 1.6, 0.7, false, lat, lon, seed, 0);
		mesh.blob(rl, axis, r * 0.9, r * 2.2, r * 0.9, 0xFFFFFF, hot, soft(a * 1.5), 1.0, false, lat, lon, seed, 0);
		// supersonic shock front around bright heads
		if (rel > 0.5 && !starLike) {
			mesh.blob(rl, axis, r * 1.2, r * 1.2, r * 1.5, hot, glow, soft(a * 0.18), 2.0, true, lat, lon, seed, 0);
		}
	}

	private void addEmber(Mesh mesh, Ember e, RC rc) {
		if (mesh.quadCount() > rc.budget + 2500) return;
		double age = rc.now - e.t0;
		double f = age / e.life;
		if (f >= 1) return;
		V head = rel(rc, e.x + e.vx * 0.0, e.y, e.z);
		V tail = head.sub(new V(e.vx, e.vy, e.vz).mul(2.5));
		double dist = Math.max(1.0, head.len());
		double hz = horizon(head.mul(1.0 / dist), rc.fade);
		double a = soft(Math.pow(1 - f, 1.3) * 1.3 * rc.bright * rc.cfg.fbBrightness / 100.0 * rc.rainVis * hz
				* Math.min(1.5, rc.cfg.fbSparks / 100.0) * (1.0 - 0.6 * rc.day));
		if (a < 0.01) return;
		Palette pal = new Palette(0xFFF4DC, 0xFFA850, 0xE04A2A);
		int cH = tint(heat(pal, 1 - f * 0.9), 0, rc.color);
		int cE = tint(heat(pal, 0.7 - f * 0.6), 0, rc.color);
		double r = e.size * (1 - 0.5 * f);
		mesh.tube(new V[] {tail, head}, new double[] {r * 0.6, r}, new double[] {a * 0.5, a}, new int[] {cE, cH},
				new int[] {cE, cE}, 4, 1.0, 0.2, 0, 0);
	}

	/** Combined brightness of any recent airburst flashes, for the gentle whiteout. */
	double flashLevel(RC rc) {
		double sum = 0;
		for (Burst bu : bursts) {
			double age = rc.now - bu.t0;
			if (age < 0 || age > 60) continue;
			sum += bu.energy * smooth01(age / 3.0) * Math.exp(-age / 11.0);
		}
		return sum;
	}

	/** Bigger-looking blobs get more facets so their outlines stay smooth. */
	private static int detail(int base, double radius, double dist, int cap) {
		double theta = radius / Math.max(1.0, dist);
		return (int) Math.min(cap, Math.round(base * (1.0 + theta / 0.025)));
	}

	private void addBurst(Mesh mesh, Burst bu, RC rc) {
		double age = rc.now - bu.t0;
		if (age < 0) return;
		Config cfg = rc.cfg;
		double vis = vis(rc, 0.95);
		V cen = rel(rc, bu.pos.x(), bu.pos.y(), bu.pos.z());
		double dist = Math.max(1.0, cen.len());
		double hz = horizon(cen.mul(1.0 / dist), rc.fade);
		double base = vis * hz * rc.bright * cfg.fbBrightness / 100.0;
		double R = bu.radius * rc.size;

		if (age < 300) {
			double grow = Math.pow(1 - Math.exp(-age / 10.0), 0.6);
			double r = R * grow * (1 + 0.25 * Math.sqrt(age / 80.0));
			double heat = Math.exp(-age / 34.0);
			double fade = Math.exp(-age / 80.0);
			int white = 0xFFF8E8;
			int yellow = Mesh.mixRgb(0xFFB36A, 0xFFE9B0, heat);
			int orange = Mesh.mixRgb(0x8A3018, 0xFF8A3A, heat);
			V ax = bu.dir;
			int lat = detail(rc.lat, r, dist, 12), lon = detail(rc.lon, r, dist, 24);

			// the flash: a small white-hot core with a soft glare that fades within about a second
			double flash = bu.energy * Math.exp(-age / 12.0) * base * rc.glow;
			int glat = detail(rc.lat, R * 3.5, dist, 12), glon = detail(rc.lon, R * 3.5, dist, 24);
			mesh.blob(cen, ax, R * 3.5, R * 3.5, R * 3.5, white, yellow, soft(0.16 * flash), 1.8, 0.0, false, glat, glon, bu.seed, 0);
			mesh.blob(cen, ax, R * 1.5, R * 1.5, R * 1.5, white, yellow, soft(0.5 * flash), 1.4, 0.0, false, glat, glon, bu.seed, 0);

			if (r > 0.01) {
				// cauliflower-shaped fireball: layers from red outside to white-hot inside
				mesh.blob(cen, ax, r * 1.2, r * 1.1, r * 1.15, orange, orange, soft(0.7 * fade * base), 1.6, 0.5, false, lat, lon, bu.seed + 1, 0.22);
				mesh.blob(cen, ax, r * 0.85, r * 0.8, r * 0.85, yellow, orange, soft(1.1 * fade * base), 1.4, 0.4, false, lat, lon, bu.seed + 2, 0.15);
				mesh.blob(cen, ax, r * 0.5, r * 0.5, r * 0.5, white, yellow, soft(1.8 * Math.pow(heat, 0.7) * base), 1.1, 0.0, false, lat, lon, bu.seed + 3, 0.08);
			}
			if (cfg.shockRing && age < 160) {
				double rr = Math.min(R * 6, R * (1.1 + 0.07 * age));
				double ra = 0.55 * bu.energy * Math.exp(-age / 28.0) * base;
				int rl = detail(12, rr, dist, 18), rn = detail(24, rr, dist, 40);
				mesh.blob(cen, ax, rr, rr, rr, 0xFFFFFF, 0xCFE0FF, soft(ra), 2.4, true, rl, rn, bu.seed + 4, 0.02);
			}
		}

		// persistent dust and vapour
		double sd = rc.day;
		for (Puff p : bu.puffs) {
			double pa = rc.now - p.t0;
			if (pa < 0 || pa > p.life || mesh.quadCount() > rc.budget + 4000) continue;
			V wd = Atmos.windDisp(p.pos.y(), bu.seed, pa, rc.wind);
			V pp = rel(rc, p.pos.x(), p.pos.y(), p.pos.z()).add(p.vel.mul(pa)).add(wd);
			double pr = (p.r0 + p.growth * Math.sqrt(pa)) * rc.size;
			double pd = Math.max(1.0, pp.len());
			double warm = p.hotness * Math.exp(-pa / 45.0);
			double alpha = 0.34 * smooth01(pa / 20.0) * Math.exp(-pa / p.life * 2.6) * vis(rc, 0.9) * hz
					* (0.25 + 0.75 * (sd + (1 - sd) * 0.4 * Math.min(1, cfg.fbSmoke / 100.0)));
			if (alpha < 0.004) continue;
			int core = Mesh.mixRgb(Mesh.mixRgb(0x6C6561, 0xD8DAE0, sd), 0xFFAA60, warm * (1 - 0.4 * sd));
			int edge = Mesh.mixRgb(core, sd > 0.5 ? 0x9AA0AA : 0x25211F, 0.5);
			int plat = detail(rc.lat + 2, pr, pd, 12), plon = detail(rc.lon + 4, pr, pd, 22);
			mesh.blob(pp, V.UP, pr, pr * 0.9, pr, core, edge, soft(alpha), 1.0, 0.0, false, plat, plon, p.seed, 0.03);
			if (warm > 0.08) {
				mesh.blob(pp, V.UP, pr * 0.6, pr * 0.55, pr * 0.6, 0xFFE0A0, 0xFF9A50, soft(alpha * warm * 1.4), 1.3, 0.0, false, plat, plon, p.seed + 1, 0.02);
			}
		}
	}
}
