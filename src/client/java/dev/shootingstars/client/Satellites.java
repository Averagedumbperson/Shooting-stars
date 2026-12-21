package dev.shootingstars.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Satellites and other things in orbit. Each one flies a circular orbit around a planet-sized ball
 * under the player's feet, so it rises at one horizon, speeds up overhead and sets on the other side.
 * Nothing here touches Minecraft directly.
 */
final class Satellites {
	private static final double DEG = Math.PI / 180.0;
	private static final double EARTH = 6371.0;
	private static final V SITE = new V(0, EARTH, 0);              // the player, standing on the planet
	private static final double BASE_HEIGHT = 1400.0;
	private static final double BASE_OMEGA = 0.5 * DEG / 20.0;     // orbit angle per tick at BASE_HEIGHT
	private static final int HARD_CAP = 400;

	enum Kind { DOT, SHAPED, TUMBLER, FLARER, HIGH, TRAIN, DEBRIS, CUBE, ROCK, ISS, TIANGONG, TELESCOPE, CAPSULE }

	static final class Craft {
		Kind kind;
		V p, v;                        // orbit plane: highest point and direction of travel there (unit)
		double r, theta, omega, end;   // orbit radius, angle now (0 = highest), per tick, angle where it sets
		double along, across;          // place within a group, in orbit radians
		double mag = 0.7, size = 1.0;
		int rgb = 0xF4F6FF;
		double phase, rate, flareAt, age;
		boolean ambient, forced;
		long seed;
	}

	private final Random rnd = new Random();
	private final List<Craft> list = new ArrayList<>();
	private boolean primed;
	private int trainTimer, visitorTimer, clusterTimer;
	private int testVisitor;

	int count() { return list.size(); }

	List<Craft> crafts() { return list; }

	void clear() {
		list.clear();
		primed = false;
	}

	// ------------------------------------------------------------------------------------------
	// orbits
	// ------------------------------------------------------------------------------------------

	private Craft craft(Kind kind) {
		Craft c = new Craft();
		c.kind = kind;
		c.seed = rnd.nextLong();
		c.phase = rnd.nextDouble() * 2 * Math.PI;
		return c;
	}

	/** Puts c on an orbit whose highest point, seen by the player, is at (elevation, azimuth). */
	private void orbit(Craft c, double elevation, double azimuth, double height, boolean reverse) {
		double r = EARTH + height;
		double ce = Math.cos(elevation);
		double t = -EARTH * Math.sin(elevation) + Math.sqrt(r * r - EARTH * EARTH * ce * ce);
		V top = SITE.add(V.fromElAz(elevation, azimuth).mul(t));
		c.p = top.norm();
		c.v = new V(-Math.sin(azimuth), 0, Math.cos(azimuth)).mul(reverse ? -1 : 1);
		c.r = r;
		c.end = Math.acos(Math.min(1.0, EARTH / top.y())) + 0.03;
		c.omega = BASE_OMEGA * Math.pow((EARTH + BASE_HEIGHT) / r, 1.5);   // higher orbits are slower
		c.theta = -c.end;
	}

	private void randomOrbit(Craft c, double elMin, double elMax, double height) {
		double s0 = Math.sin(elMin * DEG), s1 = Math.sin(elMax * DEG);
		orbit(c, Math.asin(s0 + rnd.nextDouble() * (s1 - s0)), rnd.nextDouble() * 2 * Math.PI, height, rnd.nextBoolean());
	}

	/** Unit direction from the player to the craft at orbit angle theta. */
	static V dirAt(Craft c, double theta) {
		return posAt(c, theta).sub(SITE).norm();
	}

	private static V posAt(Craft c, double theta) {
		double th = theta + c.along;
		V base = c.p.mul(Math.cos(th)).add(c.v.mul(Math.sin(th)));
		if (c.across != 0) base = base.mul(Math.cos(c.across)).add(c.p.cross(c.v).mul(Math.sin(c.across)));
		return base.mul(c.r);
	}

	private void add(Craft c) {
		if (list.size() < HARD_CAP) list.add(c);
	}

	private static String compass(V dir) {
		String[] names = {"east", "south-east", "south", "south-west", "west", "north-west", "north", "north-east"};
		return names[Math.floorMod((int) Math.round(Math.atan2(dir.z(), dir.x()) / (45 * DEG)), 8)];
	}

	// ------------------------------------------------------------------------------------------
	// spawning
	// ------------------------------------------------------------------------------------------

	private void spawnAmbient(Config cfg, boolean anywhere) {
		double roll = rnd.nextDouble();
		Kind kind = Kind.DOT;
		if (roll < 0.09) kind = cfg.satOddities ? Kind.TUMBLER : Kind.DOT;
		else if (roll < 0.105) kind = cfg.satOddities ? Kind.ROCK : Kind.DOT;
		else if (roll < 0.19) kind = cfg.satFlares ? Kind.FLARER : Kind.DOT;
		else if (roll < 0.32) kind = Kind.SHAPED;
		else if (roll < 0.45) kind = Kind.HIGH;

		Craft c = craft(kind);
		c.ambient = true;
		double height = BASE_HEIGHT * (0.7 + 0.8 * rnd.nextDouble());
		c.mag = 0.6 + 0.4 * Math.pow(rnd.nextDouble(), 1.5);
		c.rgb = rnd.nextDouble() < 0.25 ? 0xFFE9C4 : 0xF2F6FF;
		if (kind == Kind.HIGH) {
			height = 3500 + 2500 * rnd.nextDouble();
			c.mag *= 0.75;
			c.size = 0.8;
			c.rgb = 0xCFE0FF;
		} else if (kind == Kind.TUMBLER) {
			c.rate = 0.05 + 0.09 * rnd.nextDouble();
			c.rgb = 0xFFD2A0;
			c.mag = 0.95;
			c.size = 1.15;
		} else if (kind == Kind.ROCK) {
			height = 3000 + 1500 * rnd.nextDouble();
			c.size = 0.6 + 0.8 * rnd.nextDouble();
		}
		randomOrbit(c, 14, 89, height);
		if (kind == Kind.FLARER) c.flareAt = (rnd.nextDouble() - 0.5) * c.end;
		if (anywhere) c.theta = (rnd.nextDouble() * 1.7 - 0.85) * c.end;
		add(c);
	}

	/** Debris clouds and little CubeSat swarms. */
	private void spawnCluster() {
		boolean debris = rnd.nextBoolean();
		Craft lead = craft(debris ? Kind.DEBRIS : Kind.CUBE);
		randomOrbit(lead, 30, 80, BASE_HEIGHT * (0.8 + 0.4 * rnd.nextDouble()));
		int n = debris ? 14 + rnd.nextInt(12) : 5 + rnd.nextInt(5);
		double spread = debris ? 0.012 : 0.006;
		for (int i = 0; i < n; i++) {
			Craft c = craft(lead.kind);
			c.p = lead.p;
			c.v = lead.v;
			c.r = lead.r;
			c.end = lead.end;
			c.omega = lead.omega;
			c.theta = -lead.end * 0.9;
			c.along = rnd.nextGaussian() * spread;
			c.across = rnd.nextGaussian() * spread * 0.6;
			c.mag = debris ? 0.25 + 0.45 * rnd.nextDouble() : 0.55 + 0.25 * rnd.nextDouble();
			c.size = debris ? 0.45 + 0.4 * rnd.nextDouble() : 0.7;
			c.rgb = debris ? (rnd.nextBoolean() ? 0xC9C4BC : 0xE8B98A) : 0xD6F0FF;
			c.rate = 0.03 + 0.2 * rnd.nextDouble();
			add(c);
		}
	}

	/** A Starlink-style train: a long line of satellites following each other. */
	private Craft sendTrain(Config cfg, Craft lead) {
		int n = (int) Math.round(cfg.trainLength);
		double gap = (0.22 + 0.16 * rnd.nextDouble()) * DEG;
		for (int i = 0; i < n; i++) {
			Craft c = i == 0 ? lead : craft(Kind.TRAIN);
			c.p = lead.p;
			c.v = lead.v;
			c.r = lead.r;
			c.end = lead.end;
			c.omega = lead.omega;
			c.theta = lead.theta;
			c.forced = lead.forced;
			c.along = -i * gap + rnd.nextGaussian() * gap * 0.08;
			c.across = rnd.nextGaussian() * 0.03 * DEG;
			c.mag = 0.72 + 0.2 * rnd.nextDouble();
			c.rgb = 0xEAF2FF;
			add(c);
		}
		return lead;
	}

	private static Craft style(Craft c) {
		c.mag = 1.0;
		c.size = c.kind == Kind.ISS ? 1.0 : c.kind == Kind.TIANGONG ? 0.8 : c.kind == Kind.TELESCOPE ? 0.65 : 0.5;
		c.rgb = 0xFFF1D6;
		return c;
	}

	private static String label(Kind k) {
		return switch (k) {
			case ISS -> "The International Space Station";
			case TIANGONG -> "The Tiangong space station";
			case TELESCOPE -> "The Hubble Space Telescope";
			case CAPSULE -> "A crew capsule";
			default -> "A Starlink satellite train";
		};
	}

	/** Test button: a train that is already crossing the sky where the player looks. */
	void testTrain(Config cfg, V look) {
		Craft lead = craft(Kind.TRAIN);
		lead.forced = true;
		aim(lead, look, 1100);
		lead.theta = -0.04;
		sendTrain(cfg, lead);
	}

	/** Test button: cycles through the station, Tiangong, the telescope and a capsule. */
	void testVisitor(V look) {
		Kind[] kinds = {Kind.ISS, Kind.TIANGONG, Kind.TELESCOPE, Kind.CAPSULE};
		Craft c = craft(kinds[testVisitor++ % kinds.length]);
		c.forced = true;
		aim(c, look, BASE_HEIGHT);
		c.theta = -0.07;
		add(style(c));
	}

	/** Test button: a satellite that flares a couple of seconds from now. */
	void testFlare(V look) {
		Craft c = craft(Kind.FLARER);
		c.forced = true;
		c.mag = 0.8;
		aim(c, look, BASE_HEIGHT);
		c.theta = -0.035;
		c.flareAt = 0;
		add(c);
	}

	private void aim(Craft c, V look, double height) {
		double el = Math.max(30 * DEG, Math.min(62 * DEG, look.elevation()));
		orbit(c, el, Math.atan2(look.z(), look.x()), height, rnd.nextBoolean());
	}

	// ------------------------------------------------------------------------------------------
	// per tick
	// ------------------------------------------------------------------------------------------

	/** @return a chat announcement when something special starts to rise, otherwise null. */
	String tick(Config cfg, double day) {
		double speed = cfg.satSpeed / 100.0;
		for (int i = list.size() - 1; i >= 0; i--) {
			Craft c = list.get(i);
			c.theta += c.omega * speed;
			c.age += 1;
			if (c.theta + c.along > c.end || (!cfg.satellites && !c.forced)) list.remove(i);
		}
		double night = 1.0 - day;
		if (!cfg.satellites || night < 0.35) {
			primed = false;
			return null;
		}
		if (night < 0.6) return null;

		int target = (int) Math.round(cfg.satCount);
		int ambient = 0;
		for (Craft c : list) if (c.ambient) ambient++;

		if (!primed) {
			// fill the whole sky at once, so it is busy as soon as it gets dark
			for (int i = ambient; i < target; i++) spawnAmbient(cfg, true);
			primed = true;
			trainTimer = 20 * (15 + rnd.nextInt(30));
			visitorTimer = 20 * (50 + rnd.nextInt(50));
			clusterTimer = 20 * (10 + rnd.nextInt(40));
			return null;
		}
		if (ambient < target && rnd.nextDouble() < 0.12) spawnAmbient(cfg, false);

		if (cfg.satOddities && --clusterTimer <= 0) {
			spawnCluster();
			clusterTimer = 20 * (50 + rnd.nextInt(80));
		}

		String message = null;
		if (cfg.satTrains && --trainTimer <= 0) {
			Craft lead = craft(Kind.TRAIN);
			randomOrbit(lead, 35, 82, 1100);
			lead.theta = -lead.end * 0.85;
			sendTrain(cfg, lead);
			message = label(Kind.TRAIN) + " is rising in the " + compass(dirAt(lead, lead.theta)) + ". Look up!";
			trainTimer = (int) (cfg.trainGap * 1200 * (0.6 + 0.8 * rnd.nextDouble()));
		}
		if (cfg.satStations && --visitorTimer <= 0) {
			double roll = rnd.nextDouble();
			Kind k = roll < 0.5 ? Kind.ISS : roll < 0.7 ? Kind.TIANGONG : roll < 0.85 ? Kind.TELESCOPE : Kind.CAPSULE;
			Craft c = craft(k);
			randomOrbit(c, 40, 85, BASE_HEIGHT);
			c.theta = -c.end * 0.85;
			add(style(c));
			message = label(k) + " is rising in the " + compass(dirAt(c, c.theta)) + ". Look up!";
			visitorTimer = (int) (cfg.stationGap * 1200 * (0.6 + 0.8 * rnd.nextDouble()));
		}
		return message;
	}

	// ------------------------------------------------------------------------------------------
	// drawing
	// ------------------------------------------------------------------------------------------

	private static final double[] HALO_F = {0.0, 0.35, 1.0};
	private static final double[] CORE_F = {0.0, 0.6, 1.0};
	private static final int[] SEGS = {5, 6, 8, 10};

	private static double smooth01(double x) {
		x = Math.max(0, Math.min(1, x));
		return x * x * (3 - 2 * x);
	}

	void render(Mesh mesh, Config cfg, double radius, double partial, double day, double rainVis, double phase) {
		V sun = new V(-Math.sin(phase), Math.cos(phase), 0);
		double speed = cfg.satSpeed / 100.0;
		double bright = cfg.satBrightness / 100.0 * cfg.gBrightness / 100.0;
		double scale = cfg.satSize / 100.0 * cfg.gSize / 100.0;
		double glow = cfg.gGlow / 100.0;
		double colour = Math.max(0, Math.min(1, cfg.gColor / 100.0));
		double fade = cfg.horizonFade * DEG;
		int segs = SEGS[Math.max(0, Math.min(3, cfg.quality))];

		for (Craft c : list) {
			double theta = c.theta + c.omega * speed * partial;
			V pos = posAt(c, theta);
			V dir = pos.sub(SITE).norm();
			if (dir.y() < -0.01) continue;

			boolean station = c.kind.ordinal() >= Kind.ISS.ordinal();
			double dayPart = Math.min(1.0, cfg.satDay / 100.0 + (station ? 0.12 : 0.0));
			double vis = Math.pow(1 - day, 1.5) + (1 - Math.pow(1 - day, 1.5)) * dayPart;
			if (c.forced) vis = Math.max(vis, 0.9);
			vis *= rainVis * smooth01((dir.elevation() + 0.5 * DEG) / (fade + 0.5 * DEG)) * smooth01((c.age + 1) / 30.0);
			if (cfg.satShadow) {
				double s = pos.dot(sun);
				if (s < 0) vis *= smooth01((pos.sub(sun.mul(s)).len() - EARTH) / 160.0 + 0.5);
			}
			double a = c.mag * vis * bright;
			if (a < 0.02) continue;

			int rgb = Mesh.mixRgb(c.rgb, 0xFFFFFF, 1.0 - colour);
			double flare = 0;
			if (c.kind == Kind.TUMBLER) {
				a *= 0.2 + 0.8 * Math.pow(Math.abs(Math.sin((c.age + partial) * c.rate + c.phase)), 8);
			} else if (c.kind == Kind.DEBRIS) {
				a *= 0.6 + 0.4 * Math.sin((c.age + partial) * c.rate + c.phase);
			} else if (c.kind == Kind.FLARER) {
				double d = (theta - c.flareAt) / 0.014;
				flare = Math.exp(-d * d) * vis * Math.min(1.5, bright);
			}

			if (c.kind == Kind.ROCK) {
				double size = radius * 0.009 * c.size * scale;
				mesh.blob(dir.mul(radius), V.UP, size * 1.3, size, size, Mesh.mixRgb(0x2E2A26, 0xB5A898, Math.min(1, a)),
						0x4A423A, Math.min(0.97, vis), 0.25, false, 6, 8, c.seed, 0.45);
				continue;
			}
			if (station) {
				model(mesh, c, theta, dir, radius, 1.4 * DEG * c.size * scale, Math.min(1.0, vis * bright), colour);
				mesh.disc(dir, 2.0 * DEG * c.size * scale, HALO_F, new double[] {0.20 * a * glow, 0.06 * a * glow, 0},
						rgb, radius * 1.001, 12);
				continue;
			}

			double core = (0.12 + 0.11 * c.mag) * DEG * c.size * scale;
			if (cfg.satTrails > 0) trail(mesh, c, theta, radius * 0.999, core * 0.6, Math.min(0.6, a * 0.45), rgb, cfg.satTrails / 100.0);
			if (c.kind == Kind.SHAPED) {
				model(mesh, c, theta, dir, radius, 0.42 * DEG * c.size * scale, Math.min(1.0, a * 1.2), colour);
			}
			if (glow > 0) {
				mesh.disc(dir, core * 3.5, HALO_F, new double[] {Math.min(1, a * 0.28 * glow), a * 0.07 * glow, 0},
						rgb, radius, segs);
			}
			double ca = Math.min(1.0, a * 1.25);
			mesh.disc(dir, core, CORE_F, new double[] {ca, ca * 0.9, 0}, rgb, radius * 0.992, segs);

			if (flare > 0.02) {
				double f = Math.min(1.0, flare);
				mesh.disc(dir, (0.4 + 1.4 * f) * DEG * scale, HALO_F, new double[] {0.8 * f, 0.22 * f, 0},
						0xEAF4FF, radius * 0.991, 14);
				mesh.disc(dir, 0.28 * DEG * f * scale, CORE_F, new double[] {f, f, 0}, 0xFFFFFF, radius * 0.99, 10);
			}
		}
	}

	/** A faint streak behind a satellite, like a long-exposure photo. */
	private void trail(Mesh mesh, Craft c, double theta, double radius, double halfW, double alpha, int rgb, double length) {
		int n = 6;
		V[] d = new V[n];
		double[] w = new double[n], a = new double[n];
		int[] col = new int[n];
		for (int i = 0; i < n; i++) {
			double f = (double) i / (n - 1);
			d[i] = dirAt(c, theta - f * 0.022 * length);
			w[i] = halfW * (1 - 0.6 * f);
			a[i] = alpha * (1 - f) * (1 - f);
			col[i] = rgb;
		}
		mesh.ribbon(d, w, a, col, radius);
	}

	/** Frame for drawing flat shapes on the sky: x across the direction of travel, y along it. */
	private record Pen(Mesh mesh, V dir, V side, V fwd, double unit, double radius, double alpha, double colour) {
		V at(double x, double y, double r) {
			return dir.add(side.mul(x * unit)).add(fwd.mul(y * unit)).norm().mul(r);
		}

		/** A four-cornered shape; layer 0 is furthest back. */
		void quad(int layer, int rgb, double x0, double y0, double x1, double y1, double x2, double y2, double x3, double y3) {
			double r = radius * (0.998 - 0.0015 * layer);
			int c = Mesh.argb(alpha, Mesh.mixRgb(rgb, 0xFFFFFF, (1.0 - colour) * 0.6));
			mesh.quad(at(x0, y0, r), c, at(x1, y1, r), c, at(x2, y2, r), c, at(x3, y3, r), c);
		}

		void rect(int layer, int rgb, double x0, double y0, double x1, double y1) {
			quad(layer, rgb, x0, y0, x1, y0, x1, y1, x0, y1);
		}
	}

	private void model(Mesh mesh, Craft c, double theta, V dir, double radius, double unit, double alpha, double colour) {
		V f = dirAt(c, theta + 0.002).sub(dir);
		f = f.sub(dir.mul(f.dot(dir)));
		f = f.len() < 1e-9 ? dir.anyPerp() : f.norm();
		Pen p = new Pen(mesh, dir, dir.cross(f).norm(), f, unit, radius, alpha, colour);

		switch (c.kind) {
			case ISS -> {
				p.rect(1, 0xB9C0CA, -1.05, -0.04, 1.05, 0.04);                  // main truss
				for (double x : new double[] {-0.92, -0.66, 0.66, 0.92}) {      // eight golden wings
					p.rect(0, 0xD8963C, x - 0.10, 0.08, x + 0.10, 0.66);
					p.rect(0, 0xD8963C, x - 0.10, -0.66, x + 0.10, -0.08);
					p.rect(1, 0x6E4A22, x - 0.008, -0.66, x + 0.008, 0.66);
				}
				p.rect(0, 0xEDEFF2, -0.36, -0.42, -0.24, -0.04);                // radiators
				p.rect(0, 0xEDEFF2, 0.24, -0.42, 0.36, -0.04);
				p.rect(2, 0xF7F7F4, -0.08, -0.46, 0.08, 0.50);                  // living modules
				p.rect(2, 0xE4E6EA, -0.24, 0.24, 0.24, 0.35);
			}
			case TIANGONG -> {
				p.rect(2, 0xF2F2EE, -0.09, -0.58, 0.09, 0.50);
				p.rect(2, 0xE2E4E8, -0.52, 0.28, 0.52, 0.46);
				for (int s = -1; s <= 1; s += 2) {
					p.rect(0, 0x4C74C8, s * 0.55, 0.26, s * 1.12, 0.48);
					p.rect(0, 0x4C74C8, s * 0.13, -0.52, s * 0.72, -0.37);
				}
			}
			case TELESCOPE -> {
				p.rect(1, 0xD5DAE2, -0.17, -0.55, 0.17, 0.48);
				p.quad(1, 0x9AA2AE, -0.17, 0.48, 0.17, 0.48, 0.34, 0.74, 0.06, 0.80);  // open lens cover
				p.rect(2, 0x8A909A, -0.18, -0.22, 0.18, -0.14);
				for (int s = -1; s <= 1; s += 2) {
					p.rect(0, 0x8C6A36, s * 0.17, -0.03, s * 0.34, 0.03);
					p.rect(0, 0x35518F, s * 0.34, -0.26, s * 0.95, 0.26);
				}
			}
			case CAPSULE -> {
				p.quad(1, 0xF0F0EC, -0.42, -0.05, 0.42, -0.05, 0.18, 0.55, -0.18, 0.55);  // cone
				p.rect(1, 0x8D949E, -0.40, -0.55, 0.40, -0.08);                          // trunk
				for (int s = -1; s <= 1; s += 2) p.rect(0, 0x3A558C, s * 0.40, -0.55, s * 0.70, -0.15);
				if ((c.age % 24) < 5) {
					p.rect(3, 0xFF4040, -0.62, -0.12, -0.42, 0.08);
					p.rect(3, 0x40FF70, 0.42, -0.12, 0.62, 0.08);
				}
			}
			default -> {                                                        // an ordinary satellite
				p.rect(2, 0xC9CDD4, -0.20, -0.34, 0.20, 0.34);
				for (int s = -1; s <= 1; s += 2) p.rect(1, 0x4C78D8, s * 0.28, -0.24, s * 1.15, 0.24);
			}
		}
	}
}
