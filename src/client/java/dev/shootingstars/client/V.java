package dev.shootingstars.client;

/** Tiny immutable 3D vector. World axes: +X east, +Y up, +Z south. */
record V(double x, double y, double z) {
	static final V UP = new V(0, 1, 0);
	static final V ZERO = new V(0, 0, 0);

	static V fromElAz(double elevation, double azimuth) {
		double ce = Math.cos(elevation);
		return new V(ce * Math.cos(azimuth), Math.sin(elevation), ce * Math.sin(azimuth));
	}

	V add(V o) { return new V(x + o.x, y + o.y, z + o.z); }
	V sub(V o) { return new V(x - o.x, y - o.y, z - o.z); }
	V mul(double s) { return new V(x * s, y * s, z * s); }
	double dot(V o) { return x * o.x + y * o.y + z * o.z; }

	V cross(V o) {
		return new V(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x);
	}

	double len() { return Math.sqrt(x * x + y * y + z * z); }

	V norm() {
		double l = len();
		return l < 1e-12 ? this : new V(x / l, y / l, z / l);
	}

	/** Rotate around the Z axis (the axis the vanilla sky turns around). */
	V rotZ(double a) {
		double c = Math.cos(a), s = Math.sin(a);
		return new V(x * c - y * s, x * s + y * c, z);
	}

	/** Some unit vector perpendicular to this one (this must be a unit vector). */
	V anyPerp() {
		V ref = Math.abs(y) < 0.9 ? UP : new V(1, 0, 0);
		return cross(ref).norm();
	}

	/** Elevation above the horizon in radians (this must be a unit vector). */
	double elevation() {
		return Math.asin(Math.max(-1, Math.min(1, y)));
	}

	boolean finite() {
		return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
	}

	/** Point on a great circle: start p0, initial direction t0 (both unit, perpendicular), angle s. */
	static V arc(V p0, V t0, double s) {
		return p0.mul(Math.cos(s)).add(t0.mul(Math.sin(s)));
	}

	/** Tangent of that great circle at angle s. */
	static V arcTangent(V p0, V t0, double s) {
		return p0.mul(-Math.sin(s)).add(t0.mul(Math.cos(s)));
	}
}
