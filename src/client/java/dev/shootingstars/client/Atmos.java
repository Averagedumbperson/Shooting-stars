package dev.shootingstars.client;

/** A tiny model of the upper atmosphere: air density by height, wind that changes with height, and noise. */
final class Atmos {
	private Atmos() { }

	/** How quickly the air thins out with height, in blocks. */
	static final double SCALE_H = 18.0;

	/** Relative air density: 1 at yBase, thinner above, denser below. */
	static double rho(double y, double yBase) {
		return Math.exp(-(y - yBase) / SCALE_H);
	}

	private static long mix(long h) {
		h ^= h >>> 33;
		h *= 0xff51afd7ed558ccdL;
		h ^= h >>> 33;
		h *= 0xc4ceb9fe1a85ec53L;
		h ^= h >>> 33;
		return h;
	}

	static double hash01(long seed, long i) {
		return (mix(seed ^ (i * 0x9E3779B97F4A7C15L)) >>> 11) * (1.0 / (1L << 53));
	}

	private static double hash3(long seed, long x, long y, long z) {
		long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL) ^ (z * 0x165667B19E3779F9L);
		return (mix(h) >>> 11) * (1.0 / (1L << 53));
	}

	/** Smooth 1D value noise, 0..1. */
	static double vnoise(long seed, double x) {
		double f = Math.floor(x);
		long i = (long) f;
		double t = x - f;
		t = t * t * (3 - 2 * t);
		return hash01(seed, i) * (1 - t) + hash01(seed, i + 1) * t;
	}

	/** Smooth 3D value noise, 0..1. */
	static double vnoise3(long seed, double x, double y, double z) {
		double fx = Math.floor(x), fy = Math.floor(y), fz = Math.floor(z);
		long ix = (long) fx, iy = (long) fy, iz = (long) fz;
		double tx = x - fx, ty = y - fy, tz = z - fz;
		tx = tx * tx * (3 - 2 * tx);
		ty = ty * ty * (3 - 2 * ty);
		tz = tz * tz * (3 - 2 * tz);
		double c000 = hash3(seed, ix, iy, iz), c100 = hash3(seed, ix + 1, iy, iz);
		double c010 = hash3(seed, ix, iy + 1, iz), c110 = hash3(seed, ix + 1, iy + 1, iz);
		double c001 = hash3(seed, ix, iy, iz + 1), c101 = hash3(seed, ix + 1, iy, iz + 1);
		double c011 = hash3(seed, ix, iy + 1, iz + 1), c111 = hash3(seed, ix + 1, iy + 1, iz + 1);
		double a = c000 * (1 - tx) + c100 * tx, b = c010 * (1 - tx) + c110 * tx;
		double c = c001 * (1 - tx) + c101 * tx, d = c011 * (1 - tx) + c111 * tx;
		double e = a * (1 - ty) + b * ty, f = c * (1 - ty) + d * ty;
		return e * (1 - tz) + f * tz;
	}

	/**
	 * How far the wind has pushed something that was left at height y, age ticks ago. The wind direction
	 * and speed change with height, which is what twists a tall train into a corkscrew.
	 */
	static V windDisp(double y, long seed, double age, double strength) {
		if (age <= 0 || strength <= 0) return V.ZERO;
		double ph = hash01(seed, 7) * 6.2832;
		double ang = y * 0.045 + ph + 0.9 * Math.sin(y * 0.021 + hash01(seed, 11) * 6.2832);
		double sp = (0.012 + 0.032 * (0.5 + 0.5 * Math.sin(y * 0.03 + hash01(seed, 13) * 6.2832))) * strength;
		double d = sp * age * (1.0 + 0.0005 * age);
		return new V(Math.cos(ang) * d, 0.0015 * age * strength, Math.sin(ang) * d);
	}

	/** Slow, curl-like wobble that makes older train segments writhe. */
	static V turbulence(long seed, double s, double age, double strength) {
		if (age <= 0 || strength <= 0) return V.ZERO;
		double amp = Math.min(1.0, age / 160.0) * (1.2 + 0.012 * age) * strength;
		double t = age * 0.004;
		return new V((vnoise3(seed, s * 0.09, t, 0.0) - 0.5) * 2 * amp,
				(vnoise3(seed, s * 0.09, t, 17.0) - 0.5) * amp,
				(vnoise3(seed, s * 0.09, t, 31.0) - 0.5) * 2 * amp);
	}
}
