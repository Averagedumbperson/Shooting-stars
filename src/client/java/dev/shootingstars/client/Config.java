package dev.shootingstars.client;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import net.fabricmc.loader.api.FabricLoader;

/** User settings, saved to config/shootingstars.json. */
final class Config {
	static final String[] FREQUENCY = {"Rare", "Normal", "Frequent", "Meteor storm"};
	static final double[] FREQUENCY_MUL = {0.4, 1.0, 2.5, 7.0};

	static final String[] COMET_RATE = {"Rare", "Normal", "Often"};
	/** Average comets per real-time minute while it is dark. */
	static final double[] COMET_PER_MIN = {1.0 / 30.0, 1.0 / 15.0, 1.0 / 6.0};

	static final String[] BRIGHTNESS = {"50%", "75%", "100%", "130%", "170%", "220%"};
	static final double[] BRIGHTNESS_MUL = {0.5, 0.75, 1.0, 1.3, 1.7, 2.2};

	static final String[] SIZE = {"Small", "Normal", "Large"};
	static final double[] SIZE_MUL = {0.7, 1.0, 1.5};

	static final String[] TRAIL = {"Short", "Normal", "Long"};
	static final double[] TRAIL_MUL = {0.6, 1.0, 1.7};

	static final String[] COMET_LIFE = {"3 min", "6 min", "10 min", "20 min"};
	static final int[] COMET_LIFE_MIN = {3, 6, 10, 20};

	static final String[] TIME_MODE = {"Automatic", "Always night", "Always day"};

	public boolean enabled = true;
	public boolean shootingStars = true;
	public boolean fireballs = true;
	public boolean comets = true;
	public boolean showers = true;
	public boolean daytime = true;
	public boolean hideInRain = true;
	public boolean hintShown = false;

	public int frequency = 1;
	public int cometRate = 1;
	public int brightness = 2;
	public int size = 1;
	public int trail = 1;
	public int cometLife = 1;
	public int timeMode = 0;

	private static Config instance = new Config();
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	static Config get() { return instance; }

	private static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve("shootingstars.json");
	}

	static void load() {
		try {
			Path p = file();
			if (Files.exists(p)) {
				try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
					Config c = GSON.fromJson(r, Config.class);
					if (c != null) instance = c;
				}
			}
		} catch (Throwable t) {
			ShootingStarsClient.LOGGER.warn("[Shooting Stars] could not read config, using defaults", t);
			instance = new Config();
		}
		instance.clamp();
		save();
	}

	static void save() {
		try {
			Path p = file();
			Files.createDirectories(p.getParent());
			try (Writer w = Files.newBufferedWriter(p, StandardCharsets.UTF_8)) {
				GSON.toJson(instance, w);
			}
		} catch (IOException | RuntimeException t) {
			ShootingStarsClient.LOGGER.warn("[Shooting Stars] could not save config", t);
		}
	}

	private static int fit(int v, int len) { return Math.max(0, Math.min(len - 1, v)); }

	private void clamp() {
		frequency = fit(frequency, FREQUENCY.length);
		cometRate = fit(cometRate, COMET_RATE.length);
		brightness = fit(brightness, BRIGHTNESS.length);
		size = fit(size, SIZE.length);
		trail = fit(trail, TRAIL.length);
		cometLife = fit(cometLife, COMET_LIFE.length);
		timeMode = fit(timeMode, TIME_MODE.length);
	}
}
