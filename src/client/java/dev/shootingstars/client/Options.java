package dev.shootingstars.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import java.util.function.DoubleSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/** Describes every row of the settings screen. Rows always read and write Config.get(), never a cached copy. */
final class Options {
	private Options() { }

	enum Type { TOGGLE, SLIDER, CYCLE, ACTION }

	static final class Opt {
		final Type type;
		final String label;
		final String hint;

		BooleanSupplier getB;
		Consumer<Boolean> setB;
		boolean defB;

		DoubleSupplier getD;
		DoubleConsumer setD;
		double min, max, step, defD;
		DoubleFunction<String> fmt;

		String[] names;
		IntSupplier getI;
		IntConsumer setI;
		int defI;

		String actionText;
		Runnable run;

		BooleanSupplier enabledIf = () -> true;
		boolean affectsPreset = true;
		boolean peek;            // hide the menu after this button, so the result can be watched
		int cycleMax;

		private Opt(Type type, String label, String hint) {
			this.type = type;
			this.label = label;
			this.hint = hint;
		}

		Opt when(BooleanSupplier cond) { this.enabledIf = cond; return this; }
		Opt peek() { this.peek = true; return this; }
		Opt noPreset() { this.affectsPreset = false; return this; }
		Opt cycleLimit(int n) { this.cycleMax = n; return this; }
		int cycleCount() { return cycleMax > 0 ? cycleMax : names.length; }
		boolean enabled() { return enabledIf.getAsBoolean(); }

		void reset() {
			switch (type) {
				case TOGGLE -> setB.accept(defB);
				case SLIDER -> setD.accept(defD);
				case CYCLE -> setI.accept(defI);
				default -> { }
			}
		}

		double fraction() {
			return Math.max(0, Math.min(1, (getD.getAsDouble() - min) / (max - min)));
		}

		void setFromFraction(double f) {
			double v = min + Math.max(0, Math.min(1, f)) * (max - min);
			v = Math.round(v / step) * step;
			setD.accept(Math.max(min, Math.min(max, v)));
		}
	}

	record Tab(String name, List<Opt> opts) { }

	// ---- factories --------------------------------------------------------------------------

	static Opt toggle(String label, String hint, BooleanSupplier get, Consumer<Boolean> set, boolean def) {
		Opt o = new Opt(Type.TOGGLE, label, hint);
		o.getB = get;
		o.setB = set;
		o.defB = def;
		return o;
	}

	static Opt slider(String label, String hint, DoubleSupplier get, DoubleConsumer set,
					  double min, double max, double step, double def, DoubleFunction<String> fmt) {
		Opt o = new Opt(Type.SLIDER, label, hint);
		o.getD = get;
		o.setD = set;
		o.min = min;
		o.max = max;
		o.step = step;
		o.defD = def;
		o.fmt = fmt;
		return o;
	}

	static Opt cycle(String label, String hint, String[] names, IntSupplier get, IntConsumer set, int def) {
		Opt o = new Opt(Type.CYCLE, label, hint);
		o.names = names;
		o.getI = get;
		o.setI = set;
		o.defI = def;
		return o;
	}

	static Opt action(String label, String hint, String buttonText, Runnable run) {
		Opt o = new Opt(Type.ACTION, label, hint);
		o.actionText = buttonText;
		o.run = run;
		o.affectsPreset = false;
		return o;
	}

	// ---- number formats ---------------------------------------------------------------------

	private static String f(String pattern, double v) { return String.format(Locale.ROOT, pattern, v); }
	static final DoubleFunction<String> PCT = v -> f("%.0f%%", v);
	static final DoubleFunction<String> PER_MIN = v -> f("%.1f/min", v);
	static final DoubleFunction<String> PER_MIN2 = v -> f("%.2f/min", v);
	static final DoubleFunction<String> PER_HOUR = v -> f("%.0f/hr", v);
	static final DoubleFunction<String> DEGREES = v -> f("%.0f\u00B0", v);
	static final DoubleFunction<String> MINUTES = v -> f("%.0f min", v);
	static final DoubleFunction<String> SECONDS = v -> f("%.0f s", v);
	static final DoubleFunction<String> TIMES = v -> f("x%.1f", v);
	static final DoubleFunction<String> COUNT = v -> f("%.0f", v);

	private static Config c() { return Config.get(); }

	private static final Config D = new Config();

	// ---- the tabs ---------------------------------------------------------------------------

	static List<Tab> build() {
		List<Tab> tabs = new ArrayList<>();

		tabs.add(new Tab("General", List.of(
				toggle("Mod enabled", "Turns every sky effect on or off.", () -> c().enabled, v -> c().enabled = v, D.enabled),
				cycle("Preset", "Click to apply a ready-made look. Changing any setting switches this to Custom.",
						Config.PRESETS, () -> c().preset, v -> { if (v >= 0 && v < Config.CUSTOM) Config.applyPreset(v); else c().preset = v; }, 0)
						.noPreset().cycleLimit(Config.CUSTOM),
				cycle("Time of day", "Automatic reads the game clock. Force night or day if it looks wrong.",
						Config.TIME_MODE, () -> c().timeMode, v -> c().timeMode = v, D.timeMode),
				cycle("Detail", "3D detail. Raise for smoother glows; lower if your frame rate drops.",
						Config.QUALITY, () -> c().quality, v -> c().quality = v, D.quality),
				toggle("Sounds", "Distant rumbles and booms after bright fireballs and airbursts.", () -> c().sounds, v -> c().sounds = v, D.sounds),
				slider("Sound volume", "Loudness of meteor booms.", () -> c().soundVolume, v -> c().soundVolume = v, 0, 200, 5, D.soundVolume, PCT).when(() -> c().sounds),
				slider("Screen flash", "A gentle, single brightening when a big airburst goes off. 0 = none.", () -> c().screenFlash, v -> c().screenFlash = v, 0, 100, 5, D.screenFlash, PCT),
				toggle("Daytime events", "Allow fireballs and bright comets while the sun is up.", () -> c().daytimeEvents, v -> c().daytimeEvents = v, D.daytimeEvents),
				slider("Daytime visibility", "How well daytime events show against the bright sky.", () -> c().dayVisibility, v -> c().dayVisibility = v, 0, 200, 5, D.dayVisibility, PCT)
						.when(() -> c().daytimeEvents),
				slider("Rain hides events", "How much rain and storms hide the sky.", () -> c().rainHide, v -> c().rainHide = v, 0, 100, 2, D.rainHide, PCT),
				slider("Horizon fade", "Events dim as they sink toward the horizon. 0 = no fade.", () -> c().horizonFade, v -> c().horizonFade = v, 0, 25, 1, D.horizonFade, DEGREES)
		)));

		tabs.add(new Tab("Shooting stars", List.of(
				toggle("Shooting stars", "Fast, thin streaks. Night only (bright ones can show by day).", () -> c().stars, v -> c().stars = v, D.stars),
				slider("Rate at night", "Average number per real-time minute when it is fully dark.", () -> c().starRate, v -> c().starRate = v, 0, 20, 0.1, D.starRate, PER_MIN)
						.when(() -> c().stars),
				slider("Brightness", "Brightness of shooting stars only.", () -> c().starBrightness, v -> c().starBrightness = v, 25, 300, 5, D.starBrightness, PCT).when(() -> c().stars),
				slider("Size", "Thickness and head size.", () -> c().starSize, v -> c().starSize = v, 25, 300, 5, D.starSize, PCT).when(() -> c().stars),
				slider("Length", "How far across the sky each one travels.", () -> c().starLength, v -> c().starLength = v, 25, 250, 5, D.starLength, PCT).when(() -> c().stars),
				slider("Speed", "Higher = quicker streaks.", () -> c().starSpeed, v -> c().starSpeed = v, 25, 250, 5, D.starSpeed, PCT).when(() -> c().stars),
				slider("Afterglow", "The faint glowing trail left behind.", () -> c().starAfterglow, v -> c().starAfterglow = v, 0, 300, 5, D.starAfterglow, PCT).when(() -> c().stars),
				slider("Flicker", "Beaded, ragged brightness along the trail.", () -> c().starFlicker, v -> c().starFlicker = v, 0, 200, 5, D.starFlicker, PCT).when(() -> c().stars),
				slider("Bright meteor chance", "Chance a shooting star is a brilliant one with a long train.", () -> c().starBrightChance, v -> c().starBrightChance = v, 0, 60, 1, D.starBrightChance, PCT).when(() -> c().stars),
				slider("Earthgrazer chance", "Rare long, slow streaks that skim low across the sky.", () -> c().starGrazers, v -> c().starGrazers = v, 0, 20, 1, D.starGrazers, PCT).when(() -> c().stars),
				cycle("Colours", "Realistic mixes white, blue, yellow, green and red.", Config.METEOR_COLORS, () -> c().starColors, v -> c().starColors = v, D.starColors).when(() -> c().stars)
		)));

		tabs.add(new Tab("Meteor showers", List.of(
				toggle("Meteor showers", "A burst of meteors on parallel tracks: seen in perspective they fan out from one point.", () -> c().showers, v -> c().showers = v, D.showers),
				slider("Average gap", "Typical time between showers while it is dark.", () -> c().showerGap, v -> c().showerGap = v, 2, 60, 1, D.showerGap, MINUTES).when(() -> c().showers),
				slider("Duration", "How long a shower lasts.", () -> c().showerDuration, v -> c().showerDuration = v, 20, 300, 5, D.showerDuration, SECONDS).when(() -> c().showers),
				slider("Intensity", "Rate multiplier during a shower.", () -> c().showerIntensity, v -> c().showerIntensity = v, 1, 20, 0.5, D.showerIntensity, TIMES).when(() -> c().showers),
				cycle("Which shower", "Random, or pick one. Each has its own speed, colour and trains.", Config.SHOWER_KINDS, () -> c().showerKind, v -> c().showerKind = v, D.showerKind).when(() -> c().showers),
				toggle("Announce in chat", "A chat message when a shower begins.", () -> c().announceShowers, v -> c().announceShowers = v, D.announceShowers).when(() -> c().showers),
				action("Start a shower", "Begins a shower right now (it also works at noon). Meteors near the radiant look short and slow.", "Start now", () -> SkyManager.I.queueTest(SkyManager.TEST_SHOWER))
		)));

		tabs.add(new Tab("Fireballs", List.of(
				toggle("Fireballs", "Bright, slow meteors with flares, sparks and a smoke trail.", () -> c().fireballs, v -> c().fireballs = v, D.fireballs),
				slider("Rate at night", "Average number per real-time minute.", () -> c().fbNight, v -> c().fbNight = v, 0, 3, 0.05, D.fbNight, PER_MIN2).when(() -> c().fireballs),
				slider("Rate by day", "Average number per minute in daylight.", () -> c().fbDay, v -> c().fbDay = v, 0, 3, 0.05, D.fbDay, PER_MIN2).when(() -> c().fireballs && c().daytimeEvents),
				slider("Brightness", "Brightness of fireballs only.", () -> c().fbBrightness, v -> c().fbBrightness = v, 25, 300, 5, D.fbBrightness, PCT).when(() -> c().fireballs),
				slider("Size", "Head and tail thickness.", () -> c().fbSize, v -> c().fbSize = v, 25, 300, 5, D.fbSize, PCT).when(() -> c().fireballs),
				slider("Length", "How far across the sky they travel.", () -> c().fbLength, v -> c().fbLength = v, 25, 250, 5, D.fbLength, PCT).when(() -> c().fireballs),
				slider("Speed", "Higher = quicker fireballs.", () -> c().fbSpeed, v -> c().fbSpeed = v, 25, 250, 5, D.fbSpeed, PCT).when(() -> c().fireballs),
				slider("Smoke trail", "Strength of the lingering, wind-twisted smoke train.", () -> c().fbSmoke, v -> c().fbSmoke = v, 0, 300, 5, D.fbSmoke, PCT).when(() -> c().fireballs),
				slider("Break-up chance", "Chance a fireball breaks into glowing fragments.", () -> c().fbFragChance, v -> c().fbFragChance = v, 0, 100, 5, D.fbFragChance, PCT).when(() -> c().fireballs),
				slider("Sparks", "Glowing embers thrown off at break-ups. 0 = none.", () -> c().fbSparks, v -> c().fbSparks = v, 0, 160, 10, D.fbSparks, PCT).when(() -> c().fireballs),
				slider("Sky glow", "Soft light that spreads across the sky around a bright fireball.", () -> c().fbSkyGlow, v -> c().fbSkyGlow = v, 0, 200, 5, D.fbSkyGlow, PCT).when(() -> c().fireballs),
				slider("Crumble chance", "Chance that fragments keep breaking into smaller pieces.", () -> c().crumbleChance, v -> c().crumbleChance = v, 0, 100, 5, D.crumbleChance, PCT).when(() -> c().fireballs),
				slider("Procession chance", "Chance of a rare 'string of pearls' of many bodies in formation.", () -> c().processionChance, v -> c().processionChance = v, 0, 30, 1, D.processionChance, PCT).when(() -> c().fireballs),
				toggle("Flares", "Sudden brightening bursts mid-flight.", () -> c().fbFlares, v -> c().fbFlares = v, D.fbFlares).when(() -> c().fireballs),
				cycle("Colours", "Realistic mixes orange, green and blue-white.", Config.METEOR_COLORS, () -> c().fbColors, v -> c().fbColors = v, D.fbColors).when(() -> c().fireballs)
		)));

		tabs.add(new Tab("Airbursts", List.of(
				slider("Chance", "Share of fireballs that are big bodies and explode in mid-air.", () -> c().airburstChance, v -> c().airburstChance = v, 0, 100, 1, D.airburstChance, PCT).when(() -> c().fireballs),
				slider("Explosion size", "Size of the fireball and shock ring.", () -> c().airburstSize, v -> c().airburstSize = v, 25, 300, 5, D.airburstSize, PCT),
				slider("Debris", "How many glowing fragments fly out of the explosion.", () -> c().debris, v -> c().debris = v, 0, 300, 10, D.debris, PCT),
				slider("Dust cloud", "How much dust and vapour hangs in the sky afterwards.", () -> c().dustCloud, v -> c().dustCloud = v, 0, 300, 10, D.dustCloud, PCT),
				toggle("Shock ring", "A bright expanding ring around the burst.", () -> c().shockRing, v -> c().shockRing = v, D.shockRing),
				action("Set one off", "Triggers an airburst in front of you.", "Boom", () -> SkyManager.I.queueTest(SkyManager.TEST_BURST))
		)));

		tabs.add(new Tab("Comets", List.of(
				toggle("Comets", "Slow, long-lived comets with a glowing head and two tails.", () -> c().comets, v -> c().comets = v, D.comets),
				slider("How often", "Average comets per real-time hour while it is dark.", () -> c().cometPerHour, v -> c().cometPerHour = v, 0, 30, 1, D.cometPerHour, PER_HOUR).when(() -> c().comets),
				slider("Stays for", "How long each comet hangs in the sky.", () -> c().cometMinutes, v -> c().cometMinutes = v, 1, 30, 1, D.cometMinutes, MINUTES).when(() -> c().comets),
				slider("At the same time", "Most comets visible at once.", () -> c().cometMax, v -> c().cometMax = v, 1, 3, 1, D.cometMax, COUNT).when(() -> c().comets),
				slider("Brightness", "Brightness of comets only.", () -> c().cometBrightness, v -> c().cometBrightness = v, 25, 300, 5, D.cometBrightness, PCT).when(() -> c().comets),
				slider("Tail length", "Length of both tails.", () -> c().cometTail, v -> c().cometTail = v, 25, 250, 5, D.cometTail, PCT).when(() -> c().comets),
				slider("Head size", "Size of the glowing coma around the nucleus.", () -> c().cometComa, v -> c().cometComa = v, 25, 300, 5, D.cometComa, PCT).when(() -> c().comets),
				toggle("Ion tail", "The thin, straight blue tail.", () -> c().ionTail, v -> c().ionTail = v, D.ionTail).when(() -> c().comets),
				toggle("Dust tail", "The broad, curved, pale tail.", () -> c().dustTail, v -> c().dustTail = v, D.dustTail).when(() -> c().comets),
				slider("Streamers", "Fine rays in the ion tail.", () -> c().cometStreamers, v -> c().cometStreamers = v, 0, 6, 1, D.cometStreamers, COUNT).when(() -> c().comets && c().ionTail),
				cycle("Ion tail colour", "Colour of the ion tail.", Config.ION_COLORS, () -> c().ionColor, v -> c().ionColor = v, D.ionColor).when(() -> c().comets && c().ionTail),
				cycle("Dust tail colour", "Colour of the dust tail.", Config.DUST_COLORS, () -> c().dustColor, v -> c().dustColor = v, D.dustColor).when(() -> c().comets && c().dustTail),
				slider("Great comet chance", "Chance of an extra-bright comet with longer tails.", () -> c().cometGreatChance, v -> c().cometGreatChance = v, 0, 100, 5, D.cometGreatChance, PCT).when(() -> c().comets),
				slider("Daytime visibility", "How visible a normal comet is in daylight.", () -> c().cometDay, v -> c().cometDay = v, 0, 100, 1, D.cometDay, PCT).when(() -> c().comets),
				slider("Drift speed", "How fast it creeps across the stars.", () -> c().cometDrift, v -> c().cometDrift = v, 0, 500, 10, D.cometDrift, PCT).when(() -> c().comets),
				toggle("Turn with the stars", "Keeps the comet fixed among the stars as the sky rotates.", () -> c().cometRotate, v -> c().cometRotate = v, D.cometRotate).when(() -> c().comets)
		)));

		tabs.add(new Tab("Satellites", List.of(
				toggle("Satellites", "Objects in orbit that cross the night sky.", () -> c().satellites, v -> c().satellites = v, D.satellites),
				slider("How many", "Satellites in the sky at once. Trains and clusters come on top.", () -> c().satCount, v -> c().satCount = v, 0, 200, 5, D.satCount, COUNT).when(() -> c().satellites),
				action("Send a train", "A Starlink-style train crosses where you are looking.", "Send", () -> SkyManager.I.queueTest(SkyManager.TEST_TRAIN)).when(() -> c().satellites).peek(),
				action("Send a visitor", "Takes turns: space station, Tiangong, Hubble, crew capsule.", "Send", () -> SkyManager.I.queueTest(SkyManager.TEST_STATION)).when(() -> c().satellites).peek(),
				action("Satellite flare", "One satellite catches the sun and flashes.", "Flash", () -> SkyManager.I.queueTest(SkyManager.TEST_FLARE)).when(() -> c().satellites).peek(),
				toggle("Starlink trains", "Long lines of satellites following each other.", () -> c().satTrains, v -> c().satTrains = v, D.satTrains).when(() -> c().satellites),
				slider("Time between trains", "Average gap while it is dark.", () -> c().trainGap, v -> c().trainGap = v, 0.5, 30, 0.5, D.trainGap, v -> f("%.1f min", v)).when(() -> c().satellites && c().satTrains),
				slider("Train length", "Satellites in each train.", () -> c().trainLength, v -> c().trainLength = v, 8, 60, 1, D.trainLength, COUNT).when(() -> c().satellites && c().satTrains),
				toggle("Stations and visitors", "Space stations, the Hubble telescope and crew capsules.", () -> c().satStations, v -> c().satStations = v, D.satStations).when(() -> c().satellites),
				slider("Time between visitors", "Average gap while it is dark.", () -> c().stationGap, v -> c().stationGap = v, 1, 30, 1, D.stationGap, MINUTES).when(() -> c().satellites && c().satStations),
				toggle("Space junk and rocks", "Tumbling rocket stages, debris clouds, mini-satellite swarms and tiny asteroids.", () -> c().satOddities, v -> c().satOddities = v, D.satOddities).when(() -> c().satellites),
				toggle("Flares", "Some satellites flash brightly as they pass.", () -> c().satFlares, v -> c().satFlares = v, D.satFlares).when(() -> c().satellites),
				slider("Brightness", "Brightness of orbiting objects.", () -> c().satBrightness, v -> c().satBrightness = v, 25, 300, 5, D.satBrightness, PCT).when(() -> c().satellites),
				slider("Size", "Size of orbiting objects.", () -> c().satSize, v -> c().satSize = v, 25, 300, 5, D.satSize, PCT).when(() -> c().satellites),
				slider("Speed", "How fast they orbit.", () -> c().satSpeed, v -> c().satSpeed = v, 25, 400, 5, D.satSpeed, PCT).when(() -> c().satellites),
				slider("Streaks", "Faint trail behind each one. 0 = plain dots, like real life.", () -> c().satTrails, v -> c().satTrails = v, 0, 300, 10, D.satTrails, PCT).when(() -> c().satellites),
				slider("Daytime visibility", "0 = night only.", () -> c().satDay, v -> c().satDay = v, 0, 100, 5, D.satDay, PCT).when(() -> c().satellites),
				toggle("Planet shadow", "Realistic: they fade out inside the shadow. Hides many around midnight.", () -> c().satShadow, v -> c().satShadow = v, D.satShadow).when(() -> c().satellites),
				toggle("Announce in chat", "A message when a train or station is rising.", () -> c().satAnnounce, v -> c().satAnnounce = v, D.satAnnounce).when(() -> c().satellites)
		)));

		tabs.add(new Tab("Look", List.of(
				slider("Brightness", "Overall brightness of everything.", () -> c().gBrightness, v -> c().gBrightness = v, 25, 300, 5, D.gBrightness, PCT),
				slider("Size", "Overall size of heads, tails and glows.", () -> c().gSize, v -> c().gSize = v, 25, 250, 5, D.gSize, PCT),
				slider("Glow", "Strength of the soft halos.", () -> c().gGlow, v -> c().gGlow = v, 0, 200, 5, D.gGlow, PCT),
				slider("Trail length", "How long trails and smoke linger.", () -> c().gTrail, v -> c().gTrail = v, 25, 250, 5, D.gTrail, PCT),
				slider("Twinkle", "Slight shimmer of heads, like looking through air.", () -> c().gTwinkle, v -> c().gTwinkle = v, 0, 200, 5, D.gTwinkle, PCT),
				slider("Colour strength", "0 = everything turns white.", () -> c().gColor, v -> c().gColor = v, 0, 100, 5, D.gColor, PCT),
				slider("Persistent trains", "How often meteors leave a glowing train that lingers for minutes.", () -> c().trainChance, v -> c().trainChance = v, 0, 300, 10, D.trainChance, PCT),
				slider("Wind twist", "How strongly high-altitude wind bends and twists lingering trains.", () -> c().trainWind, v -> c().trainWind = v, 0, 300, 10, D.trainWind, PCT),
				toggle("Horizon reddening", "Low events turn warmer, like a real sunset sky.", () -> c().reddening, v -> c().reddening = v, D.reddening)
		)));

		tabs.add(new Tab("Advanced", List.of(
				slider("Sky distance", "Raise if the sky shows through hills. Lower if events vanish.", () -> c().skyDistance, v -> c().skyDistance = v, 1.2, 3.5, 0.05, D.skyDistance, TIMES),
				slider("Max events", "Most meteors drawn at once.", () -> c().maxEvents, v -> c().maxEvents = v, 4, 40, 1, D.maxEvents, COUNT),
				toggle("Show status line", "Shows the time source and event count at the bottom.", () -> c().showStatus, v -> c().showStatus = v, D.showStatus),
				action("Reset everything", "Puts every setting back to its default.", "Reset all", Config::resetAll)
		)));

		return tabs;
	}
}
