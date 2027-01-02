package dev.radiation.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.radiation.RadiationMod;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Server-side gameplay configuration, stored in config/radiation.json.
 * Reload in-game with /radiation reload.
 */
public class RadiationConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final Path PATH = FabricLoader.getInstance().getConfigDir().resolve("radiation.json");

	private static RadiationConfig instance = new RadiationConfig();

	public static RadiationConfig get() {
		return instance;
	}

	/** Format of this file; older files (without it: 0) are upgraded on load (see {@link #migrate}). */
	public int configVersion = 0;
	static final int CURRENT_VERSION = 5;

	// --- core ---
	/** Accumulated rads at which the player dies. */
	public float maxRads = 1000f;
	/** Sickness stages, ordered by threshold. */
	public List<Stage> stages = defaultStages();
	/** Rads removed per second without any treatment (0 = rads never wear off, like in Fallout). */
	public float naturalDecayPerSecond = 0f;
	/** How often (in ticks) radiation is evaluated for each player. 20 ticks = 1 second. */
	public int updateIntervalTicks = 10;
	/** Whether players in creative or spectator mode accumulate rads. */
	public boolean affectCreativeAndSpectator = false;

	// --- environment ---
	/** Each solid block between a point source and the player removes this fraction of the remaining radiation. */
	public float shieldingPerBlock = 0.35f;
	/**
	 * Fraction absorbed per block of concrete (tag radiation:shielding_concrete: all concrete, reinforced concrete). One
	 * block lets 10 % through, two 1 %, three 0.1 %: a few blocks of concrete reliably shield even a reactor core. (Real
	 * concrete is better still: a metre of it stops all but about 1/10,000 of the gamma rays from fission products.)
	 */
	public float concreteShielding = 0.90f;
	/** Fraction absorbed per block of heavy shielding (tag radiation:shielding_heavy: heavy concrete, iron blocks...). */
	public float heavyShielding = 0.97f;
	/** Fraction absorbed by a closed vault door and its frame (a thick steel sandwich); an open door absorbs nothing. */
	public float vaultDoorShielding = 0.999f;
	/** Fraction absorbed per block of water. */
	public float waterShielding = 0.30f;
	/** Rads per second at the centre of a Nuclear Waste Barrel. */
	public float barrelRads = 6f;
	/** Radius in blocks of a Nuclear Waste Barrel's radiation. */
	public float barrelRadius = 6f;

	// --- what radiation does to the land ---
	public Ecology ecology = new Ecology();

	// --- contaminated food ---
	public Food food = new Food();

	// --- radioactive clouds (burning reactors, nuclear detonations) ---
	public Clouds clouds = new Clouds();

	// --- contaminated ground and water, decontamination ---
	public Contamination contamination = new Contamination();

	// --- thirst, drinking water, the water purifier ---
	public Thirst thirst = new Thirst();
	public Purifier purifier = new Purifier();

	// --- protection ---
	/** Fraction of incoming radiation blocked by each worn item. Combined additively, capped by maxProtection. */
	public Map<String, Float> protectiveItems = defaultProtectiveItems();
	/** Fraction of incoming radiation blocked by Rad-X (per effect level). */
	public float radXResistance = 0.5f;
	/** Upper limit for the total protection from all sources (1.0 = full immunity possible). */
	public float maxProtection = 0.95f;

	// --- medicine (durations require a restart, amounts apply immediately) ---
	/** Total rads removed by one RadAway. */
	public float radAwayTotalRads = 150f;
	public int radAwayDurationSeconds = 10;
	public int radXDurationSeconds = 240;

	// --- client/HUD behaviour enforced by the server ---
	/** If true, the RAD/s readout and Geiger clicks are only available while carrying a Geiger counter. */
	public boolean requireGeigerCounter = false;

	public static class Stage {
		public float threshold;
		public String name;
		/** ARGB colour of the stage label on the HUD. */
		public String color = "#FFE0A030";
		/** Change of max health in half-hearts (negative = fewer hearts). */
		public double maxHealthModifier = 0;
		public List<EffectEntry> effects = new ArrayList<>();

		public Stage() {
		}

		Stage(float threshold, String name, String color, double maxHealthModifier, EffectEntry... effects) {
			this.threshold = threshold;
			this.name = name;
			this.color = color;
			this.maxHealthModifier = maxHealthModifier;
			this.effects = new ArrayList<>(List.of(effects));
		}

		/** The stage name for players: the built-in names are translated, names set in the config are shown as they are. */
		public net.minecraft.network.chat.Component displayName() {
			return RadiationConfig.stageName(this.name);
		}

		public int argb() {
			try {
				String hex = color.startsWith("#") ? color.substring(1) : color;
				long value = Long.parseLong(hex, 16);
				return hex.length() <= 6 ? (int) (0xFF000000L | value) : (int) value;
			} catch (NumberFormatException e) {
				return 0xFFE0A030;
			}
		}
	}

	/**
	 * Radiation damages plants, soil and animals. All thresholds are dose rates in rad/s at the block (or the animal).
	 * Plants are far more robust than people, but not endlessly: grain stops growing at a few gray per day, pines die at a
	 * few hundred gray in total (the Red Forest at Chernobyl), grass and herbs take more. 0.01 rad/s is 8.6 Gy a day.
	 */
	public static class Ecology {
		public boolean enabled = true;
		/** Below this dose rate animals are not looked at (a lethal dose would take more than a day). */
		public static final float ANIMAL_FLOOR = 0.01f;
		/** Crops, saplings, stems, berries, cane and cactus grow at {@link #cropGrowthAtSlowdown} of their normal speed from here. */
		public float cropSlowdownRads = 0.01f;
		public float cropGrowthAtSlowdown = 0.5f;
		/** ...and at {@link #cropGrowthWhenStunted} from here (in between it is interpolated). */
		public float cropStuntRads = 0.1f;
		public float cropGrowthWhenStunted = 0.1f;
		/** Leaves die and fall: the forest turns into bare trunks. */
		public float leafDeathRads = 0.3f;
		/** Crops, flowers, grass, ferns and saplings die (dead bushes where they can stand). */
		public float plantDeathRads = 1.0f;
		/** Grass, podzol and farmland die back to bare dirt. */
		public float grassToDirtRads = 2.0f;
		/** Dirt of every kind turns to sand: nothing lives in the soil any more and it crumbles. Activation by neutrons does not count. */
		public float soilToSandRads = 25.0f;
		/** What has withered comes back once the place is completely free of radiation. */
		public boolean regrows = true;
		/**
		 * Animals and villagers (not undead) take up rads exactly like players: from any dose rate (where it is at least
		 * 0.01 rad/s), with the same sickness stages and effects, losing the same share of their health, and dying at
		 * {@code maxRads}. false = they are immune.
		 */
		public boolean animalsTakeRads = true;
		/** How often the land near radiation is looked at, in ticks, and how many surface blocks per chunk each time. */
		public int intervalTicks = 20;
		public int samplesPerChunk = 4;
		/**
		 * Server time per tick the land, the animals and stored food may take, in milliseconds. A sweep that needs more
		 * (thousands of radiating blocks after a meltdown, a wide fallout area) carries on in the next ticks instead of
		 * freezing the server; the next sweep starts {@code intervalTicks} after the last one began, or when it ends.
		 */
		public float tickBudgetMillis = 5;
		/** Chance that a sampled block above a threshold actually changes this time. */
		public float changeChance = 0.5f;

		/** Fraction of the normal growth that still happens at this dose rate (1 = unaffected). */
		public float cropGrowth(float rads) {
			if (rads < cropSlowdownRads) {
				return 1;
			}
			if (rads >= cropStuntRads) {
				return cropGrowthWhenStunted;
			}
			double t = Math.log(rads / cropSlowdownRads) / Math.log(cropStuntRads / cropSlowdownRads);
			return (float) (cropGrowthAtSlowdown + (cropGrowthWhenStunted - cropGrowthAtSlowdown) * t);
		}

		/** The lowest dose rate that does anything. */
		public float lowestThreshold() {
			float low = Float.MAX_VALUE;
			for (float t : new float[] {cropSlowdownRads, leafDeathRads, plantDeathRads, grassToDirtRads, soilToSandRads, animalsTakeRads ? ANIMAL_FLOOR : 0}) {
				if (t > 0) {
					low = Math.min(low, t);
				}
			}
			return low;
		}

		void sanitize() {
			cropGrowthAtSlowdown = Math.clamp(cropGrowthAtSlowdown, 0f, 1f);
			cropGrowthWhenStunted = Math.clamp(cropGrowthWhenStunted, 0f, 1f);
			if (cropSlowdownRads <= 0) cropSlowdownRads = 0.01f;
			if (cropStuntRads <= cropSlowdownRads) cropStuntRads = cropSlowdownRads * 10;
			intervalTicks = Math.max(1, intervalTicks);
			samplesPerChunk = Math.clamp(samplesPerChunk, 0, 256);
			if (!(tickBudgetMillis > 0)) tickBudgetMillis = 5;
			tickBudgetMillis = Math.min(tickBudgetMillis, 50);
			changeChance = Math.clamp(changeChance, 0f, 1f);
		}
	}

	/**
	 * Contaminated food: every food carries the rads you take up when you eat it (see FoodContamination). The ground's
	 * radiation goes into crops, an animal's into its meat, a store's into the food kept in it.
	 */
	public static class Food {
		public boolean enabled = true;
		/** Rad per harvested item for each rad/s at the plant (wheat from a field at 0.5 rad/s: 10 rad). */
		public float cropUptake = 20f;
		/** Share of an animal's rads in each piece of meat (or egg...) it gives (a cow at 400 rads: 40 rad a steak). */
		public float animalShare = 0.1f;
		/** Rad per item for each rad of exposure in a container or on the ground (an hour at 1 rad/s: 18 rad). */
		public float storageUptake = 0.005f;
		/** How often stored food is looked at, in ticks. */
		public int storageIntervalTicks = 100;
		/**
		 * Point sources (by name prefix) whose radiation does not get into food, e.g. "radioactive_cloud", "fission_cloud",
		 * "fission_release" (clouds overhead and Fission's open core). Empty since 1.8.0: everything counts.
		 */
		public List<String> notContaminating = new ArrayList<>();
		/**
		 * Whether the gamma rays of radiating blocks (corium, debris, fuel, spent fuel) and waste barrels get into food
		 * too. True since 1.8.0; false is the 1.7.2 rule (only radioactivity lying there counts).
		 */
		public boolean gammaContaminates = true;
		/**
		 * The most a food can carry, per point of its nutrition (half a drumstick): bread (5) at most 20 rad. What has no
		 * nutrition of its own (wheat, sugar, eggs, milk...) counts with its share in what it is made into, see
		 * FoodContamination#nutrition. 0: no cap.
		 */
		public float radsPerNutrition = 4f;

		void sanitize() {
			cropUptake = Math.max(0, cropUptake);
			animalShare = Math.max(0, animalShare);
			storageUptake = Math.max(0, storageUptake);
			radsPerNutrition = Math.max(0, radsPerNutrition);
			storageIntervalTicks = Math.clamp(storageIntervalTicks, 20, 24000);
			if (notContaminating == null) notContaminating = new ArrayList<>();
		}
	}

	/**
	 * Radioactivity lying in the ground and in water (fallout, spilled fission products), and washing it off with the
	 * decontamination sprayer.
	 */
	public static class Contamination {
		/** Half-life of lasting contamination (spilled fission products: caesium-137 and the like), in Minecraft days. */
		public float lastingHalfLifeDays = 3650;
		/** Share of the contamination one burst of the sprayer washes off the patches it hits. */
		public float sprayWashes = 0.25f;
		/** Of what is washed off, this share runs into the nearest water within 16 blocks (if there is any). */
		public float runoffToWater = 0.3f;
		/** Water in the sprayer's tank (bursts), and how far around the spot it reaches (blocks). */
		public int sprayerTank = 32;
		public float sprayRadius = 2.5f;
		/** Every 20 seconds contaminated water gives this share of its excess to each neighbouring water column. */
		public float waterMixing = 0.1f;
		/** Swimming with the head under contaminated water: this much more again (swallowed water). */
		public float swallowedFactor = 1.0f;

		void sanitize() {
			if (!(lastingHalfLifeDays >= 0)) lastingHalfLifeDays = 3650;
			sprayWashes = Math.clamp(sprayWashes, 0f, 1f);
			runoffToWater = Math.clamp(runoffToWater, 0f, 1f);
			sprayerTank = Math.clamp(sprayerTank, 1, 10000);
			sprayRadius = Math.clamp(sprayRadius, 0.5f, 16f);
			waterMixing = Math.clamp(waterMixing, 0f, 0.25f);
			swallowedFactor = Math.max(0, swallowedFactor);
		}
	}

	/**
	 * Thirst: a bar of 20 points (ten droplets) next to the hunger bar. It goes down over time and faster with everything
	 * that makes you hungry (running, jumping, swimming, fighting), and faster still in hot places. Water from a water
	 * block, a bottle or a canteen fills it up again - and takes the radiation of the water it came from with it.
	 */
	public static class Thirst {
		public boolean enabled = true;
		/** Seconds per point lost doing nothing (90: a full bar lasts 30 minutes standing around). */
		public float idleSecondsPerPoint = 90f;
		/** Hunger exhaustion per point of thirst (vanilla: 4 exhaustion per point of hunger); 0 = activity does not matter. */
		public float exhaustionPerPoint = 6f;
		/** Thirst goes this much faster in hot biomes (desert, savanna, badlands, the Nether). */
		public float hotBiomeFactor = 1.5f;
		/** At or below this many points you can no longer sprint (like hunger at 6). */
		public float sprintThreshold = 6f;
		/** At 0 points: this much damage (half hearts) every {@code damageIntervalSeconds}. Easy stops at 5 hearts, normal at half a heart, hard kills. */
		public float damage = 1f;
		public float damageIntervalSeconds = 4f;
		/** Points one serving gives: a water bottle, one of the canteen's servings. */
		public float servingPoints = 6f;
		/** Servings in a full canteen. */
		public int canteenServings = 5;
		/** Points per sip straight from a water block (right-click water with an empty hand). */
		public float sipPoints = 2f;
		/**
		 * Rad per serving for each rad/s of radiation where the water was taken (like food.cropUptake for crops): a bottle
		 * from a pond at 0.5 rad/s carries 5 rad. A sip from a water block counts by its points.
		 */
		public float waterUptake = 10f;
		/** The most one serving can carry, in rad. */
		public float maxRadsPerServing = 50f;

		void sanitize() {
			idleSecondsPerPoint = Math.max(1, idleSecondsPerPoint);
			exhaustionPerPoint = Math.max(0, exhaustionPerPoint);
			hotBiomeFactor = Math.max(0, hotBiomeFactor);
			sprintThreshold = Math.clamp(sprintThreshold, 0f, 20f);
			damage = Math.max(0, damage);
			damageIntervalSeconds = Math.max(0.5f, damageIntervalSeconds);
			servingPoints = Math.clamp(servingPoints, 0.5f, 20f);
			canteenServings = Math.clamp(canteenServings, 1, 64);
			sipPoints = Math.clamp(sipPoints, 0.5f, 20f);
			waterUptake = Math.max(0, waterUptake);
			maxRadsPerServing = Math.max(0, maxRadsPerServing);
		}
	}

	/**
	 * The water purifier: takes water from bottles and canteens or pumps it from a water block next to it, and fills bottles
	 * and canteens with clean water. On a Gridworks 230 V grid it needs 300 W while it works.
	 */
	public static class Purifier {
		/** Power while purifying, in watts (230 V). */
		public double watts = 300;
		/** Power when idle, in watts. */
		public double standbyWatts = 8;
		/** Seconds per serving at full power (less power, slower). 300 W for 1.5 s: 0.125 Wh a bottle. */
		public float secondsPerServing = 1.5f;
		/** Seconds to pump one serving from a water block touching it. */
		public float pumpSecondsPerServing = 0.3f;
		/** Raw water it holds, in servings. */
		public int tankServings = 8;
		/** With Gridworks installed: whether it needs grid power (without Gridworks it always runs). */
		public boolean requireGridPower = true;

		void sanitize() {
			watts = Math.max(0, watts);
			standbyWatts = Math.max(0, standbyWatts);
			secondsPerServing = Math.max(0.5f, secondsPerServing);
			pumpSecondsPerServing = Math.max(0.1f, pumpSecondsPerServing);
			tankServings = Math.clamp(tankServings, 1, 1000);
		}
	}

	/** Radioactive clouds: how long they last and how much fallout they leave. */
	public static class Clouds {
		/** The longest a cloud drifts, in minutes (of play at 20 ticks per second), before it is gone. */
		public int maxAgeMinutes = 40;
		/** The farthest a cloud drifts, in blocks; it thins out over the last quarter and is gone there. */
		public int maxTravelBlocks = 2000;
		/** Half-life of the long-lived part of fallout (caesium), in Minecraft days. 0 = it never decays. */
		public float falloutLongHalfLifeDays = 20;
		/** Fallout is gone completely this many Minecraft days after it last fell (fading out over the last fifth). 0 = never. */
		public float falloutLifetimeDays = 40;
		/**
		 * How long a nuclear detonation's ground zero (RedButton's {@code nuke_<warhead>_...} sources) stays radioactive,
		 * in Minecraft days, per warhead; the smaller the warhead, the sooner it is gone. Others: falloutLifetimeDays.
		 */
		public Map<String, Float> groundZeroDays = defaultGroundZeroDays();

		static Map<String, Float> defaultGroundZeroDays() {
			Map<String, Float> m = new LinkedHashMap<>();
			m.put("tactical", 1f);
			m.put("fission", 5f);
			m.put("thermonuclear", 15f);
			m.put("tsar", 40f);
			// RedButton's fusion pulse: hardly any fission products, gone in a few days
			m.put("fusion", 3f);
			return m;
		}
		/** How much wider a cloud gets per block it drifts: the faster it spreads, the sooner it is too thin to matter. */
		public float spreadPerBlock = 0.012f;
		/** A cloud is gone when the dose rate under it falls below this (rad/s). */
		public float fadedRads = 0.001f;
		/** All fallout a cloud leaves behind is multiplied by this. 1 = Radiation 1.5.0/1.5.1. */
		public float falloutFactor = 5.0f;
		/** Where it rains under a cloud, it drops fallout this many times as heavily per block (and is used up sooner). */
		public float rainFactor = 5.0f;
		/** Rain also washes a cloud out: it loses this many times as much per block as in dry weather. 1 = rain does not wash it out faster. */
		public float rainWashout = 20.0f;

		void sanitize() {
			maxAgeMinutes = Math.clamp(maxAgeMinutes, 1, 24 * 60);
			spreadPerBlock = Math.clamp(spreadPerBlock, 0f, 1f);
			maxTravelBlocks = Math.max(100, maxTravelBlocks);
			falloutLongHalfLifeDays = Math.max(0, falloutLongHalfLifeDays);
			falloutLifetimeDays = Math.max(0, falloutLifetimeDays);
			if (groundZeroDays == null) {
				groundZeroDays = defaultGroundZeroDays();
			}
			// warheads added since the config was written get their default lifetime
			defaultGroundZeroDays().forEach(groundZeroDays::putIfAbsent);
			groundZeroDays.replaceAll((k, v) -> v == null ? falloutLifetimeDays : Math.max(0, v));
			fadedRads = Math.max(0.0001f, fadedRads);
			falloutFactor = Math.clamp(falloutFactor, 0f, 1000f);
			rainFactor = Math.clamp(rainFactor, 0f, 100f);
			rainWashout = Math.clamp(rainWashout, 1f, 100f);
		}
	}

	public static class EffectEntry {
		/** Mob effect id, e.g. "minecraft:hunger". */
		public String effect;
		/** 0 = level I, 1 = level II, ... */
		public int amplifier;

		public EffectEntry() {
		}

		EffectEntry(String effect, int amplifier) {
			this.effect = effect;
			this.amplifier = amplifier;
		}
	}

	/** Translation keys of the built-in stage names. */
	private static final Map<String, String> STAGE_KEYS = Map.of(
			"Mild Radiation Sickness", "radiation.stage.mild",
			"Radiation Sickness", "radiation.stage.moderate",
			"Severe Radiation Sickness", "radiation.stage.severe");

	/** A stage name as shown to players: translated when it is one of the built-in names, else as written in the config. */
	public static net.minecraft.network.chat.Component stageName(String name) {
		String key = name == null ? null : STAGE_KEYS.get(name);
		return key == null ? net.minecraft.network.chat.Component.literal(name == null ? "" : name)
				: net.minecraft.network.chat.Component.translatableWithFallback(key, name);
	}

	private static List<Stage> defaultStages() {
		List<Stage> stages = new ArrayList<>();
		stages.add(new Stage(250, "Mild Radiation Sickness", "#FFE8C020", -2,
				new EffectEntry("minecraft:hunger", 0)));
		stages.add(new Stage(500, "Radiation Sickness", "#FFF08020", -4,
				new EffectEntry("minecraft:hunger", 0),
				new EffectEntry("minecraft:weakness", 0)));
		stages.add(new Stage(750, "Severe Radiation Sickness", "#FFFF3030", -8,
				new EffectEntry("minecraft:hunger", 1),
				new EffectEntry("minecraft:weakness", 1),
				new EffectEntry("minecraft:slowness", 0),
				new EffectEntry("minecraft:mining_fatigue", 0)));
		return stages;
	}

	private static Map<String, Float> defaultProtectiveItems() {
		Map<String, Float> items = new LinkedHashMap<>();
		items.put("radiation:hazmat_helmet", 0.225f);
		items.put("radiation:hazmat_chestplate", 0.225f);
		items.put("radiation:hazmat_leggings", 0.225f);
		items.put("radiation:hazmat_boots", 0.225f);
		return items;
	}

	/** The highest stage whose threshold has been reached, or -1 if none. */
	public int stageIndexFor(float rads) {
		int index = -1;
		for (int i = 0; i < stages.size(); i++) {
			if (rads >= stages.get(i).threshold) {
				index = i;
			}
		}
		return index;
	}

	private void sanitize() {
		if (maxRads <= 0) maxRads = 1000f;
		if (updateIntervalTicks < 1) updateIntervalTicks = 1;
		if (stages == null) stages = new ArrayList<>();
		stages.removeIf(s -> s == null || s.name == null);
		stages.sort(Comparator.comparingDouble(s -> s.threshold));
		for (Stage stage : stages) {
			if (stage.effects == null) stage.effects = new ArrayList<>();
			stage.effects.removeIf(e -> e == null || e.effect == null);
		}
		if (protectiveItems == null) protectiveItems = new LinkedHashMap<>();
		if (ecology == null) ecology = new Ecology();
		ecology.sanitize();
		if (food == null) food = new Food();
		food.sanitize();
		if (clouds == null) clouds = new Clouds();
		clouds.sanitize();
		if (contamination == null) contamination = new Contamination();
		contamination.sanitize();
		if (thirst == null) thirst = new Thirst();
		thirst.sanitize();
		if (purifier == null) purifier = new Purifier();
		purifier.sanitize();
		shieldingPerBlock = Math.clamp(shieldingPerBlock, 0f, 1f);
		concreteShielding = Math.clamp(concreteShielding, 0f, 1f);
		heavyShielding = Math.clamp(heavyShielding, 0f, 1f);
		waterShielding = Math.clamp(waterShielding, 0f, 1f);
		vaultDoorShielding = Math.clamp(vaultDoorShielding, 0f, 1f);
		maxProtection = Math.clamp(maxProtection, 0f, 1f);
		radAwayDurationSeconds = Math.max(1, radAwayDurationSeconds);
		radXDurationSeconds = Math.max(1, radXDurationSeconds);
	}

	/**
	 * Files written by older versions keep their values, except defaults that changed: concrete used to let almost half
	 * of the radiation through every block (1.3), now it shields properly. Values someone changed by hand stay as they are.
	 */
	private void migrate() {
		if (configVersion < 2) {
			if (concreteShielding == 0.55f) concreteShielding = 0.90f;
			if (heavyShielding == 0.75f) heavyShielding = 0.97f;
			RadiationMod.LOGGER.info("Upgraded config/radiation.json to version 2 (concrete {}, heavy {})", concreteShielding, heavyShielding);
		}
		if (configVersion < 3) {
			// 1.8.0: no more exclusions - clouds, Fission's open core and gamma rays from blocks and barrels count for food
			if (food.notContaminating != null && new java.util.HashSet<>(food.notContaminating)
					.equals(java.util.Set.of("radioactive_cloud", "fission_cloud", "fission_release"))) {
				food.notContaminating = new ArrayList<>();
			}
			RadiationMod.LOGGER.info("Upgraded config/radiation.json to version 3 (food.notContaminating {}, gammaContaminates {})",
					food.notContaminating, food.gammaContaminates);
		}
		if (configVersion < 4) {
			// 1.9.0: clouds die sooner (and go at most 2 km); fallout fades away completely
			if (clouds.maxAgeMinutes == 120) clouds.maxAgeMinutes = 40;
			RadiationMod.LOGGER.info("Upgraded config/radiation.json to version 4 (clouds.maxAgeMinutes {}, maxTravelBlocks {})", clouds.maxAgeMinutes,
					clouds.maxTravelBlocks);
		}
		if (configVersion < 5) {
			// 1.13.0: the water purifier works ten times as fast on a tenth of the power
			if (purifier.watts == 3000) purifier.watts = 300;
			if (purifier.secondsPerServing == 15f) purifier.secondsPerServing = 1.5f;
			if (purifier.pumpSecondsPerServing == 3f) purifier.pumpSecondsPerServing = 0.3f;
			RadiationMod.LOGGER.info("Upgraded config/radiation.json to version 5 (purifier {} W, {} s a serving, pump {} s)", purifier.watts,
					purifier.secondsPerServing, purifier.pumpSecondsPerServing);
		}
		configVersion = CURRENT_VERSION;
	}

	/** Loads the config from disk, writing defaults if the file is missing. Returns false on a parse error. */
	public static boolean load() {
		RadiationConfig loaded = null;
		if (Files.exists(PATH)) {
			try (Reader reader = Files.newBufferedReader(PATH)) {
				loaded = GSON.fromJson(reader, RadiationConfig.class);
			} catch (Exception e) {
				RadiationMod.LOGGER.error("Could not read {}, keeping previous settings", PATH, e);
				return false;
			}
		}
		if (loaded == null) {
			loaded = new RadiationConfig();
		}
		loaded.migrate();
		loaded.sanitize();
		instance = loaded;
		save();
		return true;
	}

	public static void save() {
		try {
			Files.createDirectories(PATH.getParent());
			try (Writer writer = Files.newBufferedWriter(PATH)) {
				GSON.toJson(instance, writer);
			}
		} catch (IOException e) {
			RadiationMod.LOGGER.error("Could not write {}", PATH, e);
		}
	}
}
