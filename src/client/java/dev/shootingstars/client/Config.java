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

/**
 * Every tunable value, saved to config/shootingstars.json. Percent values are plain numbers
 * (100 = normal). Field initialisers are the defaults.
 */
final class Config {
	static final String[] PRESETS = {"Realistic", "Subtle", "Cinematic", "Meteor storm", "Minimal", "Showcase", "Custom"};
	static final int CUSTOM = 6;

	static final String[] QUALITY = {"Low", "Medium", "High", "Ultra"};
	static final String[] SHOWER_KINDS = {"Random", "Perseids", "Geminids", "Leonids", "Lyrids", "Orionids", "Quadrantids"};

	static final String[] TIME_MODE = {"Automatic", "Always night", "Always day"};
	static final String[] METEOR_COLORS = {"Realistic mix", "White", "Blue", "Green", "Orange", "Rainbow"};
	static final String[] ION_COLORS = {"Blue", "Cyan", "Green", "Violet", "White"};
	static final int[] ION_RGB = {0x8CBEFF, 0x8CF0FF, 0x9CFFB4, 0xB89CFF, 0xF2F6FF};
	static final String[] DUST_COLORS = {"Gold", "White", "Pink", "Orange"};
	static final int[] DUST_RGB = {0xFFECCB, 0xF2F2F2, 0xFFC8DC, 0xFFC08C};

	// --- general -------------------------------------------------------------------------------
	public boolean enabled = true;
	public boolean hintShown = false;
	public int preset = 0;
	public int timeMode = 0;
	public boolean daytimeEvents = true;
	public double dayVisibility = 100;
	public double rainHide = 92;
	public double horizonFade = 8;
	public int quality = 2;
	public boolean sounds = true;
	public double soundVolume = 100;
	public double screenFlash = 60;

	// --- global look ---------------------------------------------------------------------------
	public double gBrightness = 100;
	public double gSize = 100;
	public double gGlow = 100;
	public double gTrail = 100;
	public double gTwinkle = 100;
	public double gColor = 100;
	public boolean reddening = true;

	// --- shooting stars ------------------------------------------------------------------------
	public boolean stars = true;
	public double starRate = 2.2;
	public double starBrightness = 100;
	public double starSize = 100;
	public double starLength = 100;
	public double starSpeed = 100;
	public double starAfterglow = 100;
	public double starFlicker = 100;
	public double starBrightChance = 14;
	public double starGrazers = 4;
	public int starColors = 0;

	// --- meteor showers ------------------------------------------------------------------------
	public boolean showers = true;
	public double showerGap = 9;
	public double showerDuration = 100;
	public double showerIntensity = 7;
	public int showerKind = 0;
	public boolean announceShowers = true;

	// --- fireballs -----------------------------------------------------------------------------
	public boolean fireballs = true;
	public double fbNight = 0.30;
	public double fbDay = 0.22;
	public double fbBrightness = 100;
	public double fbSize = 100;
	public double fbLength = 100;
	public double fbSpeed = 100;
	public double fbSmoke = 100;
	public double fbFragChance = 55;
	public double fbSparks = 100;
	public double fbSkyGlow = 100;
	public boolean fbFlares = true;
	public int fbColors = 0;
	public double processionChance = 6;
	public double crumbleChance = 30;
	public double trainChance = 100;
	public double trainWind = 100;

	// --- airbursts -----------------------------------------------------------------------------
	public double airburstChance = 22;
	public double airburstSize = 100;
	public double debris = 100;
	public double dustCloud = 100;
	public boolean shockRing = true;

	// --- comets --------------------------------------------------------------------------------
	public boolean comets = true;
	public double cometPerHour = 4;
	public double cometMinutes = 6;
	public double cometBrightness = 100;
	public double cometTail = 100;
	public double cometComa = 100;
	public double cometGreatChance = 20;
	public double cometDrift = 100;
	public double cometDay = 7;
	public double cometStreamers = 3;
	public double cometMax = 1;
	public boolean ionTail = true;
	public boolean dustTail = true;
	public boolean cometRotate = true;
	public int ionColor = 0;
	public int dustColor = 0;

	// --- satellites ----------------------------------------------------------------------------
	public boolean satellites = true;
	public double satCount = 90;
	public double satBrightness = 100;
	public double satSize = 100;
	public double satSpeed = 100;
	public double satTrails = 70;
	public boolean satTrains = true;
	public double trainGap = 3;
	public double trainLength = 28;
	public boolean satStations = true;
	public double stationGap = 4;
	public boolean satOddities = true;
	public boolean satFlares = true;
	public boolean satShadow = false;
	public double satDay = 0;
	public boolean satAnnounce = true;

	// --- advanced ------------------------------------------------------------------------------
	public double skyDistance = 1.75;
	public double maxEvents = 16;
	public boolean showStatus = true;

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
		preset = fit(preset, PRESETS.length);
		quality = fit(quality, QUALITY.length);
		showerKind = fit(showerKind, SHOWER_KINDS.length);
		timeMode = fit(timeMode, TIME_MODE.length);
		starColors = fit(starColors, METEOR_COLORS.length);
		fbColors = fit(fbColors, METEOR_COLORS.length);
		ionColor = fit(ionColor, ION_COLORS.length);
		dustColor = fit(dustColor, DUST_COLORS.length);
		skyDistance = Math.max(1.2, Math.min(3.5, skyDistance));
		maxEvents = Math.max(4, Math.min(40, maxEvents));
		cometMax = Math.max(1, Math.min(3, cometMax));
		cometStreamers = Math.max(0, Math.min(6, cometStreamers));
		satCount = Math.max(0, Math.min(200, satCount));
		trainLength = Math.max(8, Math.min(60, trainLength));
		trainGap = Math.max(0.5, Math.min(30, trainGap));
		stationGap = Math.max(1, Math.min(30, stationGap));
	}

	/** Back to factory settings (the welcome-hint flag is kept). */
	static void resetAll() {
		Config fresh = new Config();
		fresh.hintShown = instance.hintShown;
		instance = fresh;
		save();
	}

	/** Applies a named preset on top of the factory defaults (on/off switch, time mode and advanced values are kept). */
	static void applyPreset(int index) {
		Config old = instance;
		Config c = new Config();
		c.hintShown = old.hintShown;
		c.enabled = old.enabled;
		c.timeMode = old.timeMode;
		c.skyDistance = old.skyDistance;
		c.maxEvents = old.maxEvents;
		c.showStatus = old.showStatus;
		c.preset = index;
		switch (index) {
			case 1 -> { // Subtle
				c.starRate = 1.2; c.fbNight = 0.15; c.fbDay = 0.10; c.cometPerHour = 2;
				c.gBrightness = 75; c.gSize = 85; c.satCount = 30; c.fbSkyGlow = 50; c.fbSmoke = 70; c.cometBrightness = 80;
			}
			case 2 -> { // Cinematic
				c.starRate = 2.8; c.gBrightness = 125; c.gSize = 130; c.gGlow = 130; c.gTrail = 150;
				c.fbSmoke = 160; c.fbSparks = 160; c.fbSkyGlow = 150; c.cometPerHour = 6;
				c.satCount = 120; c.satTrails = 130; c.cometTail = 140; c.cometBrightness = 120; c.starAfterglow = 150; c.fbNight = 0.4;
			}
			case 3 -> { // Meteor storm
				c.starRate = 14; c.showerGap = 5; c.showerDuration = 180; c.showerIntensity = 10;
				c.fbNight = 0.8; c.fbDay = 0.5; c.cometPerHour = 8; c.maxEvents = Math.max(old.maxEvents, 26);
			}
			case 4 -> { // Minimal
				c.starRate = 0.6; c.fbNight = 0.10; c.fbDay = 0.06; c.cometPerHour = 1; c.showers = false;
				c.gBrightness = 85; c.satCount = 15; c.satOddities = false;
			}
			case 5 -> { // Showcase (handy for screenshots)
				c.starRate = 6; c.showerGap = 4; c.fbNight = 1.0; c.fbDay = 0.8; c.cometPerHour = 20;
				c.cometMinutes = 10; c.cometGreatChance = 50; c.gBrightness = 120; c.gTrail = 130;
				c.starBrightChance = 30; c.satCount = 150; c.trainGap = 1.5; c.stationGap = 1.5; c.maxEvents = Math.max(old.maxEvents, 24);
			}
			default -> { }
		}
		instance = c;
		save();
	}
}
