package dev.shootingstars.client;

import java.util.Arrays;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

/**
 * Collects camera-relative, vertex-coloured quads. Every quad is emitted with a single winding that
 * faces the camera (the camera sits at the origin), so it renders the same whether or not the
 * pipeline culls back faces.
 */
final class Mesh {
	private float[] pos = new float[3 * 8192];
	private int[] col = new int[8192];
	private int n;

	boolean isEmpty() { return n == 0; }
	int vertexCount() { return n; }
	float posAt(int i, int axis) { return pos[3 * i + axis]; }
	int colorAt(int i) { return col[i]; }

	static int argb(double alpha, int rgb) {
		int a = (int) Math.round(Math.max(0.0, Math.min(1.0, alpha)) * 255.0);
		return (a << 24) | (rgb & 0xFFFFFF);
	}

	private void vtx(V p, int c) {
		if (n == col.length) {
			int nl = col.length * 2;
			col = Arrays.copyOf(col, nl);
			pos = Arrays.copyOf(pos, nl * 3);
		}
		pos[3 * n] = (float) p.x();
		pos[3 * n + 1] = (float) p.y();
		pos[3 * n + 2] = (float) p.z();
		col[n] = c;
		n++;
	}

	void quad(V a, int ca, V b, int cb, V c, int cc, V d, int cd) {
		// Area vector of the quad = (c - a) x (d - b). Front-facing (counter-clockwise seen from the
		// camera at the origin) means it points back toward the camera, i.e. against the position.
		V area = c.sub(a).cross(d.sub(b));
		V centre = a.add(b).add(c).add(d).mul(0.25);
		if (area.dot(centre) > 0) {
			vtx(d, cd);
			vtx(c, cc);
			vtx(b, cb);
			vtx(a, ca);
		} else {
			vtx(a, ca);
			vtx(b, cb);
			vtx(c, cc);
			vtx(d, cd);
		}
	}

	private static final double[] OFF = {-1.0, -0.5, 0.0, 0.5, 1.0};
	private static final double[] PROFILE = {0.0, 0.4, 1.0, 0.4, 0.0};

	/**
	 * A soft-edged ribbon along a path on the sky sphere.
	 *
	 * @param dirs   unit directions along the path
	 * @param halfW  half width at each sample, radians
	 * @param alpha  centre-line alpha at each sample
	 * @param rgb    colour at each sample (0xRRGGBB)
	 * @param radius distance from the camera
	 */
	void ribbon(V[] dirs, double[] halfW, double[] alpha, int[] rgb, double radius) {
		int cnt = dirs.length;
		if (cnt < 2) return;
		V[][] grid = new V[cnt][OFF.length];
		for (int i = 0; i < cnt; i++) {
			V t = dirs[Math.min(cnt - 1, i + 1)].sub(dirs[Math.max(0, i - 1)]);
			V side = dirs[i].cross(t);
			side = side.len() < 1e-9 ? dirs[i].anyPerp() : side.norm();
			for (int j = 0; j < OFF.length; j++) {
				grid[i][j] = dirs[i].add(side.mul(halfW[i] * OFF[j])).norm().mul(radius);
			}
		}
		for (int i = 0; i < cnt - 1; i++) {
			if (alpha[i] < 0.003 && alpha[i + 1] < 0.003) continue;
			for (int j = 0; j < OFF.length - 1; j++) {
				quad(grid[i][j], argb(alpha[i] * PROFILE[j], rgb[i]),
						grid[i][j + 1], argb(alpha[i] * PROFILE[j + 1], rgb[i]),
						grid[i + 1][j + 1], argb(alpha[i + 1] * PROFILE[j + 1], rgb[i + 1]),
						grid[i + 1][j], argb(alpha[i + 1] * PROFILE[j], rgb[i + 1]));
			}
		}
	}

	/** A round, soft-edged glow made of concentric rings. frac[0] should be 0 (the centre). */
	void disc(V dir, double radiusRad, double[] frac, double[] alpha, int rgb, double radius, int segs) {
		if (alpha.length != frac.length) throw new IllegalArgumentException("ring arrays differ");
		V e1 = dir.anyPerp();
		V e2 = dir.cross(e1).norm();
		int rings = frac.length;
		V[][] pts = new V[rings][segs + 1];
		for (int k = 0; k < rings; k++) {
			for (int s = 0; s <= segs; s++) {
				double th = 2.0 * Math.PI * s / segs;
				V off = e1.mul(Math.cos(th)).add(e2.mul(Math.sin(th))).mul(radiusRad * frac[k]);
				pts[k][s] = dir.add(off).norm().mul(radius);
			}
		}
		for (int k = 0; k < rings - 1; k++) {
			if (alpha[k] < 0.003 && alpha[k + 1] < 0.003) continue;
			int c0 = argb(alpha[k], rgb), c1 = argb(alpha[k + 1], rgb);
			for (int s = 0; s < segs; s++) {
				quad(pts[k][s], c0, pts[k][s + 1], c0, pts[k + 1][s + 1], c1, pts[k + 1][s], c1);
			}
		}
	}


	// ------------------------------------------------------------------------------------------
	// 3D volumes
	// ------------------------------------------------------------------------------------------

	static int mixRgb(int a, int b, double t) {
		t = Math.max(0, Math.min(1, t));
		int r = (int) Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
		int g = (int) Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
		int bl = (int) Math.round((a & 255) * (1 - t) + (b & 255) * t);
		return (r << 16) | (g << 8) | bl;
	}

	int quadCount() { return n / 4; }

	/**
	 * A soft glowing column around a 3D path. Each ring vertex fades out toward the silhouette (as seen
	 * from the camera), so from any angle it reads as a fuzzy volume rather than a flat ribbon, and the
	 * middle is whiter/hotter than the rim.
	 *
	 * @param c       centre points, camera-relative
	 * @param radius  radius at each point (blocks)
	 * @param alpha   density at each point
	 * @param core    colour toward the middle of the column (0xRRGGBB)
	 * @param edge    colour toward the rim
	 * @param power   higher = tighter, denser middle
	 * @param floorA  minimum rim opacity (1 = no fade, 0 = fully fades at the rim)
	 */
	void tube(V[] c, double[] radius, double[] alpha, int[] core, int[] edge, int sides, double power, double floorA,
			  long noiseSeed, double noiseAmp) {
		int cnt = c.length;
		if (cnt < 2 || sides < 3) return;
		V[] tan = new V[cnt];
		for (int i = 0; i < cnt; i++) {
			V t = c[Math.min(cnt - 1, i + 1)].sub(c[Math.max(0, i - 1)]);
			tan[i] = t.len() < 1e-9 ? (i > 0 ? tan[i - 1] : V.UP) : t.norm();
		}
		V[][] pos = new V[cnt][sides];
		double[][] al = new double[cnt][sides];
		int[][] col = new int[cnt][sides];
		V u = tan[0].anyPerp();
		for (int i = 0; i < cnt; i++) {
			if (i > 0) {
				V nu = u.sub(tan[i].mul(u.dot(tan[i])));
				u = nu.len() < 1e-6 ? tan[i].anyPerp() : nu.norm();
			}
			V w = tan[i].cross(u).norm();
			for (int j = 0; j < sides; j++) {
				double th = 2.0 * Math.PI * j / sides;
				double cs = Math.cos(th), sn = Math.sin(th);
				V d = u.mul(cs).add(w.mul(sn));
				double rr = radius[i];
				if (noiseAmp > 0) rr *= 1.0 + noiseAmp * (2.0 * Atmos.vnoise3(noiseSeed, i * 0.22, cs * 1.4, sn * 1.4) - 1.0);
				V p = c[i].add(d.mul(rr));
				pos[i][j] = p;
				V view = p.mul(-1).norm();
				double facing = Math.abs(d.dot(view));
				double fb = Math.max(0.0, (facing - 0.1) / 0.9);
				al[i][j] = alpha[i] * (floorA * Math.min(1.0, facing / 0.3) + (1 - floorA) * Math.pow(fb, power));
				col[i][j] = mixRgb(edge[i], core[i], Math.pow(facing, 1.4));
			}
		}
		for (int i = 0; i < cnt - 1; i++) {
			double amax = 0;
			for (int j = 0; j < sides; j++) amax = Math.max(amax, Math.max(al[i][j], al[i + 1][j]));
			if (amax < 0.003) continue;
			for (int j = 0; j < sides; j++) {
				int k = (j + 1) % sides;
				quad(pos[i][j], argb(al[i][j], col[i][j]), pos[i][k], argb(al[i][k], col[i][k]),
						pos[i + 1][k], argb(al[i + 1][k], col[i + 1][k]), pos[i + 1][j], argb(al[i + 1][j], col[i + 1][j]));
			}
		}
	}

	/**
	 * A glowing ball (or teardrop) with a soft edge. ring = true makes the rim bright instead, for shock
	 * fronts. noiseAmp roughens the surface into a billowing cloud.
	 */
	void blob(V centre, V axis, double rFront, double rRear, double rRad, int core, int edge, double alpha,
			  double power, boolean ring, int lat, int lon, long seed, double noiseAmp) {
		blob(centre, axis, rFront, rRear, rRad, core, edge, alpha, power, 0.0, ring, lat, lon, seed, noiseAmp);
	}

	/** hole > 0 thins the middle of the ball, so a brighter, smaller ball inside still shows through (white-hot centre). */
	void blob(V centre, V axis, double rFront, double rRear, double rRad, int core, int edge, double alpha,
			  double power, double hole, boolean ring, int lat, int lon, long seed, double noiseAmp) {
		if (alpha < 0.003 || rRad <= 0 || lat < 2 || lon < 3) return;
		V e1 = axis.anyPerp();
		V e2 = axis.cross(e1).norm();
		V[][] pos = new V[lat + 1][lon];
		double[][] al = new double[lat + 1][lon];
		int[][] col = new int[lat + 1][lon];
		for (int i = 0; i <= lat; i++) {
			double a = Math.PI * i / lat;
			double ca = Math.cos(a), sa = Math.sin(a);
			double rAx = ca >= 0 ? rFront : rRear;
			double axial = ca * rAx, radial = sa * rRad;
			for (int j = 0; j < lon; j++) {
				double ph = 2.0 * Math.PI * j / lon;
				V rad = e1.mul(Math.cos(ph)).add(e2.mul(Math.sin(ph)));
				V off = axis.mul(axial).add(rad.mul(radial));
				if (noiseAmp > 0 && off.len() > 1e-9) {
					V dn = off.norm();
					off = off.mul(1.0 + noiseAmp * (2.0 * Atmos.vnoise3(seed, dn.x() * 1.9, dn.y() * 1.9, dn.z() * 1.9) - 1.0));
				}
				V p = centre.add(off);
				pos[i][j] = p;
				V nrm = axis.mul(ca * (rAx > 0 ? 1.0 / rAx : 0)).add(rad.mul(sa * (1.0 / rRad))).norm();
				V view = p.mul(-1).norm();
				double facing = Math.abs(nrm.dot(view));
				double f;
				if (ring) {
					double e = Math.max(0, Math.min(1, facing / 0.22));
					f = Math.pow(1.0 - facing, power) * e * e * (3 - 2 * e);
				} else {
					double fb = Math.max(0.0, (facing - 0.15) / 0.85);
					f = Math.pow(fb, power) * (1.0 - hole * facing * facing * facing);
				}
				al[i][j] = alpha * f;
				col[i][j] = mixRgb(edge, core, Math.pow(facing, 1.2));
			}
		}
		for (int i = 0; i < lat; i++) {
			for (int j = 0; j < lon; j++) {
				int k = (j + 1) % lon;
				if (Math.max(Math.max(al[i][j], al[i][k]), Math.max(al[i + 1][j], al[i + 1][k])) < 0.003) continue;
				quad(pos[i][j], argb(al[i][j], col[i][j]), pos[i][k], argb(al[i][k], col[i][k]),
						pos[i + 1][k], argb(al[i + 1][k], col[i + 1][k]), pos[i + 1][j], argb(al[i + 1][j], col[i + 1][j]));
			}
		}
	}

	/** Orders every quad from far to near so translucent layers blend correctly. */
	void sortBackToFront() {
		int q = n / 4;
		if (q < 2) return;
		long[] keys = new long[q];
		for (int k = 0; k < q; k++) {
			double cx = 0, cy = 0, cz = 0;
			for (int v = 0; v < 4; v++) {
				cx += pos[3 * (4 * k + v)];
				cy += pos[3 * (4 * k + v) + 1];
				cz += pos[3 * (4 * k + v) + 2];
			}
			double d2 = (cx * cx + cy * cy + cz * cz) / 16.0;
			int bits = Float.floatToIntBits((float) d2);
			keys[k] = (((long) ~bits) & 0xFFFFFFFFL) << 32 | k;
		}
		java.util.Arrays.sort(keys);
		float[] np = new float[pos.length];
		int[] nc = new int[col.length];
		for (int i = 0; i < q; i++) {
			int k = (int) (keys[i] & 0xFFFFFFFFL);
			System.arraycopy(pos, 12 * k, np, 12 * i, 12);
			System.arraycopy(col, 4 * k, nc, 4 * i, 4);
		}
		pos = np;
		col = nc;
	}

	/** Writes everything into the vertex consumer handed to us by Minecraft's submit system. */
	void emit(PoseStack.Pose pose, VertexConsumer buffer) {
		for (int i = 0; i < n; i++) {
			buffer.addVertex(pose, pos[3 * i], pos[3 * i + 1], pos[3 * i + 2]).setColor(col[i]);
		}
	}
}
