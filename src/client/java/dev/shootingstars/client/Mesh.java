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

	/** Writes everything into the vertex consumer handed to us by Minecraft's submit system. */
	void emit(PoseStack.Pose pose, VertexConsumer buffer) {
		for (int i = 0; i < n; i++) {
			buffer.addVertex(pose, pos[3 * i], pos[3 * i + 1], pos[3 * i + 2]).setColor(col[i]);
		}
	}
}
