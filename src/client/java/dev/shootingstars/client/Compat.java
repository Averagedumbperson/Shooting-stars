package dev.shootingstars.client;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Reads a few world values through reflection. Minecraft 26.x moved time handling to "world clocks",
 * so instead of hard-wiring a method name that may not exist, we look for it at runtime and fall back
 * to safe defaults. Nothing in here can crash the game.
 */
final class Compat {
	private Compat() { }

	private static final Map<String, Optional<Method>> CACHE = new HashMap<>();

	private static Optional<Method> find(Class<?> c, String name, int argc) {
		String key = c.getName() + "#" + name + "/" + argc;
		return CACHE.computeIfAbsent(key, k -> {
			for (Method m : c.getMethods()) {
				if (m.getName().equals(name) && m.getParameterCount() == argc) {
					try { m.setAccessible(true); } catch (Throwable ignored) { }
					return Optional.of(m);
				}
			}
			return Optional.empty();
		});
	}

	static Object invoke(Object target, String name, Object... args) {
		if (target == null) return null;
		Optional<Method> m = find(target.getClass(), name, args.length);
		if (m.isEmpty()) return null;
		try {
			return m.get().invoke(target, args);
		} catch (Throwable t) {
			return null;
		}
	}

	private static Object field(Object target, String name) {
		if (target == null) return null;
		try {
			Field f = target.getClass().getField(name);
			return f.get(target);
		} catch (Throwable t) {
			return null;
		}
	}

	// ---- game state -------------------------------------------------------------------------

	/** The client world, found without depending on how Minecraft exposes it. */
	static Object level(Object minecraft, Object player) {
		Object l = field(minecraft, "level");
		if (l == null) l = invoke(minecraft, "level");
		if (l == null) l = invoke(player, "level");
		return l;
	}

	/** @return TRUE/FALSE if the game can tell us, null if it can't. */
	static Boolean isPaused(Object minecraft) {
		Object o = invoke(minecraft, "isPaused");
		return o instanceof Boolean b ? b : null;
	}

	static long gameTime(Object level) {
		Object o = invoke(level, "getGameTime");
		return o instanceof Number n ? n.longValue() : Long.MIN_VALUE;
	}

	static boolean isOverworld(Object level) {
		Object key = invoke(level, "dimension");
		if (key == null) return true; // unknown: assume yes
		return String.valueOf(key).contains("overworld");
	}

	static int renderDistance(Object minecraft) {
		try {
			Object opts = field(minecraft, "options");
			Object inst = invoke(opts, "renderDistance");
			Object v = invoke(inst, "get");
			if (v instanceof Number n && n.intValue() > 0) return n.intValue();
		} catch (Throwable ignored) { }
		return 12;
	}

	/** Rain strength 0..1 (thunder counts as rain). */
	static double rain(Object level) {
		Object o = invoke(level, "getRainLevel", 1.0f);
		if (o == null) o = invoke(level, "getRainLevel");
		if (o instanceof Number n) return Math.max(0, Math.min(1, n.doubleValue()));
		Object b = invoke(level, "isRaining");
		return b instanceof Boolean r && r ? 1.0 : 0.0;
	}

	/** {yaw, pitch} in degrees, or null. */
	static double[] look(Object player) {
		Object yaw = invoke(player, "getYRot");
		Object pitch = invoke(player, "getXRot");
		if (yaw instanceof Number y && pitch instanceof Number p) return new double[] {y.doubleValue(), p.doubleValue()};
		return null;
	}

	// ---- time of day ------------------------------------------------------------------------

	private static boolean probed;
	private static Method dayMethod;
	private static String daySource = "none";

	static String timeSource() { return daySource; }

	private static boolean isLongLike(Class<?> t) {
		return t == long.class || t == Long.class || t == int.class || t == Integer.class;
	}

	private static void probe(Class<?> levelClass) {
		probed = true;
		String[] preferred = {"getDayTime", "getOverworldClockTime", "getDefaultClockTime", "getClockTime"};
		for (String name : preferred) {
			for (Method m : levelClass.getMethods()) {
				if (m.getName().equals(name) && m.getParameterCount() == 0 && isLongLike(m.getReturnType())) {
					dayMethod = m;
					daySource = name;
					break;
				}
			}
			if (dayMethod != null) break;
		}
		if (dayMethod == null) {
			Pattern p = Pattern.compile("(?i).*(day.?time|clock.?time|time.?of.?day).*");
			List<Method> candidates = new ArrayList<>();
			for (Method m : levelClass.getMethods()) {
				if (m.getParameterCount() == 0 && isLongLike(m.getReturnType()) && p.matcher(m.getName()).matches()) {
					candidates.add(m);
				}
			}
			if (!candidates.isEmpty()) {
				dayMethod = candidates.get(0);
				daySource = dayMethod.getName() + " (guessed from " + candidates.size() + " candidates)";
			}
		}
		if (dayMethod != null) {
			try { dayMethod.setAccessible(true); } catch (Throwable ignored) { }
		}
		ShootingStarsClient.LOGGER.info("[Shooting Stars] time-of-day source: {}", daySource);
		if (dayMethod == null) {
			ShootingStarsClient.LOGGER.warn("[Shooting Stars] could not find a time-of-day method; assuming night. "
					+ "Use Settings > Time of day to force day or night.");
		}
	}

	/** Ticks of the current day clock, or Long.MIN_VALUE if the game offers no way to read it. */
	static long dayTime(Object level) {
		if (level == null) return Long.MIN_VALUE;
		if (!probed) probe(level.getClass());
		if (dayMethod == null) return Long.MIN_VALUE;
		try {
			Object o = dayMethod.invoke(level);
			if (o instanceof Number n) return n.longValue();
		} catch (Throwable ignored) { }
		return Long.MIN_VALUE;
	}

	/** Coarse fallback when no clock is readable. null = unknown. */
	static Boolean brightOutside(Object level) {
		Object o = invoke(level, "isBrightOutside");
		return o instanceof Boolean b ? b : null;
	}

	// ---- sound ------------------------------------------------------------------------------

	private static boolean soundWarned;

	/**
	 * Plays one of the named vanilla sounds as a non-positional sound. Tries each name until one exists.
	 * Everything is looked up by reflection, so a rename in the game can never crash anything.
	 */
	static boolean playSound(Object minecraft, String[] names, float volume, float pitch) {
		try {
			Class<?> se = Class.forName("net.minecraft.sounds.SoundEvents");
			Object ev = null;
			for (String n : names) {
				try {
					ev = se.getField(n).get(null);
				} catch (Throwable ignored) { }
				if (ev != null) break;
			}
			if (ev == null) throw new IllegalStateException("no sound event found among " + String.join(",", names));
			Object real = invoke(ev, "value");
			if (real == null) real = ev;
			Class<?> ssi = Class.forName("net.minecraft.client.resources.sounds.SimpleSoundInstance");
			Object inst = null;
			for (Method m : ssi.getMethods()) {
				if (m.getName().equals("forUI") && java.lang.reflect.Modifier.isStatic(m.getModifiers())
						&& m.getParameterCount() == 3 && m.getParameterTypes()[0].isInstance(real)) {
					inst = m.invoke(null, real, pitch, volume);
					break;
				}
			}
			if (inst == null) throw new IllegalStateException("no SimpleSoundInstance.forUI(event, pitch, volume)");
			Object manager = invoke(minecraft, "getSoundManager");
			if (manager == null) throw new IllegalStateException("no sound manager");
			invoke(manager, "play", inst);
			return true;
		} catch (Throwable t) {
			if (!soundWarned) {
				soundWarned = true;
				ShootingStarsClient.LOGGER.warn("[Shooting Stars] could not play meteor sounds: {}", String.valueOf(t));
			}
			return false;
		}
	}
}
