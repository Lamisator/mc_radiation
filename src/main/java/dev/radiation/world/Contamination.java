package dev.radiation.world;

import dev.radiation.RadiationMod;
import dev.radiation.config.RadiationConfig;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Radioactivity lying in the ground and in water: fallout from clouds, fission products spilled on the floor or kept in
 * a chest, runoff from decontamination. Kept per 4x4 column and per height (a spill on a hall floor and fallout on its roof
 * are different patches), so it can be washed off a small area again.
 *
 * <p>Each patch holds four parts. <b>Fallout</b> fades like iodine-131 except for a long-lived share like caesium-137, and is
 * gone after {@code clouds.falloutLifetimeDays} (the same rules as 1.9's fallout sources). <b>Lasting</b> contamination
 * (spilled fission products) has the half-life {@code contamination.lastingHalfLifeDays} and stays until it is washed off.
 * <b>Activation</b> (ground made radioactive by the neutrons of a neutron weapon) is strong and gone after a day.
 * <b>Ground zero</b> of a nuclear detonation fades by its warhead: a tactical one is gone after a day, a Tsar's after 40
 * ({@code clouds.groundZeroDays}).
 *
 * <p>Ground patches irradiate whatever is near (dose rate measured one metre above an even patch; neighbours within a few
 * blocks count, walls and roofs shield). Water patches irradiate whoever is in that water; a lake mixes slowly.
 */
public final class Contamination {
	public static final int SHIFT = 2;
	/** Height not known yet: deposited on unloaded land, settled on the real surface once the chunk is loaded. */
	static final int UNKNOWN = Integer.MIN_VALUE;
	/** Iodine-131: 8 days; the long-lived share fades with clouds.falloutLongHalfLifeDays. */
	static final long IODINE_HALF_LIFE = 8 * 24000L;
	private static final float GONE = 0.0005f;
	private static final int FILE_VERSION = 3;
	/** Activated ground halves this fast and is gone after {@link #ACTIVATION_LIFETIME} (fading out over its last fifth). */
	private static final long ACTIVATION_HALF_LIFE = 4800;
	private static final long ACTIVATION_LIFETIME = 24000;

	/** The share of a ground zero that decays slowly (like caesium next to iodine in fallout). */
	private static final double ZERO_LONG_LIVED = 0.15;
	/** Washing a slope: how far the patches beside the one sprayed at may be above or below it. */
	private static final int SLOPE = 8;

	/** What nuclear detonations of one kind left in a patch: {@code rads} at {@code at}, gone {@code life} ticks later (0 = never). */
	private static final class Zero {
		final long life;
		float rads;
		long at;

		Zero(long life) {
			this.life = life;
		}

		/** The same decay as a ground zero source had (Clouds.nuclear). */
		static double left(long age, long life) {
			double half = life > 0 ? Math.min(IODINE_HALF_LIFE, life / 5.0) : IODINE_HALF_LIFE;
			double longHalf = RadiationConfig.get().clouds.falloutLongHalfLifeDays * 24000.0;
			if (life > 0) longHalf = longHalf > 0 ? Math.min(longHalf, life / 2.0) : life / 2.0;
			double v = (1 - ZERO_LONG_LIVED) * Math.pow(0.5, age / half) + ZERO_LONG_LIVED * (longHalf > 0 ? Math.pow(0.5, age / longHalf) : 1);
			return life > 0 ? v * Math.clamp((life - age) / (0.2 * life), 0, 1) : v;
		}

		float now(long now) {
			return (float) (rads * left(Math.max(0, now - at), life));
		}
	}

	/** One contaminated patch: a 4x4 column at one height. */
	public static final class Patch {
		final int cx, cz;
		/** The air block just above the contaminated surface (for water: just above the water). */
		int y;
		/** Fallout dose rate (rad/s) at {@link #falloutAt} and its long-lived share. */
		float fallout, longShare;
		long falloutAt;
		/** Lasting contamination (rad/s) at {@link #lastingAt}. */
		float lasting;
		long lastingAt;
		/** Activation (rad/s) at {@link #activatedAt}. */
		float activated;
		long activatedAt;
		/** Ground zeros, one entry per lifetime; null = none (most patches). */
		List<Zero> zeros;

		Patch(int cx, int cz, int y) {
			this.cx = cx;
			this.cz = cz;
			this.y = y;
		}

		public float radsAt(long now) {
			return falloutAt(now) + lastingAt(now) + activatedAt(now) + zeroAt(now);
		}

		float zeroAt(long now) {
			if (zeros == null) return 0;
			float sum = 0;
			for (Zero z : zeros) sum += z.now(now);
			return sum;
		}

		/** Ground zero (rad/s now) of a detonation {@code since} then; what is there of the same kind goes on fading on the younger clock. */
		void addZero(long now, float rads, long life, long since) {
			Zero z = null;
			if (zeros == null) zeros = new ArrayList<>(1);
			for (Zero e : zeros) if (e.life == life) z = e;
			if (z == null) zeros.add(z = new Zero(life));
			float had = z.now(now);
			long at = had > 0 ? Math.max(z.at, since) : since;
			double left = Zero.left(Math.max(0, now - at), life);
			if (left < 1e-4) return;
			z.rads = (float) ((had + rads) / left);
			z.at = at;
		}

		/** Gets {@code share} of everything another patch holds now (which keeps it: see {@link #scale}). */
		void take(long now, Patch from, float share) {
			float f = from.falloutAt(now) * share, l = from.lastingAt(now) * share, a = from.activatedAt(now) * share;
			if (f > 0) addFallout(now, f, from.longShare);
			if (l > 0) addLasting(now, l);
			if (a > 0) addActivated(now, a, from.activatedAt);
			if (from.zeros != null) {
				for (Zero z : from.zeros) {
					float r = z.now(now) * share;
					if (r > 0) addZero(now, r, z.life, z.at);
				}
			}
		}

		float falloutAt(long now) {
			if (fallout <= 0) return 0;
			RadiationConfig.Clouds cfg = RadiationConfig.get().clouds;
			long age = Math.max(0, now - falloutAt);
			double longHalf = cfg.falloutLongHalfLifeDays * 24000.0;
			double v = fallout * ((1 - longShare) * Math.pow(0.5, age / (double) IODINE_HALF_LIFE)
					+ longShare * (longHalf > 0 ? Math.pow(0.5, age / longHalf) : 1));
			double lifetime = cfg.falloutLifetimeDays * 24000.0;
			if (lifetime > 0) {
				v *= Math.clamp((lifetime - age) / (0.2 * lifetime), 0, 1);
			}
			return (float) v;
		}

		float lastingAt(long now) {
			if (lasting <= 0) return 0;
			double half = RadiationConfig.get().contamination.lastingHalfLifeDays * 24000.0;
			return half > 0 ? (float) (lasting * Math.pow(0.5, Math.max(0, now - lastingAt) / half)) : lasting;
		}

		private static double activationLeft(long age) {
			return Math.pow(0.5, age / (double) ACTIVATION_HALF_LIFE) * Math.clamp((ACTIVATION_LIFETIME - age) / (0.2 * ACTIVATION_LIFETIME), 0, 1);
		}

		float activatedAt(long now) {
			if (activated <= 0) return 0;
			long age = Math.max(0, now - activatedAt);
			return (float) (activated * activationLeft(age));
		}

		/** Activation is at least {@code rads} now. */
		void activate(long now, float rads) {
			if (rads > activatedAt(now)) {
				activated = rads;
				activatedAt = now;
			}
		}

		/** Activation (rad/s now) coming from somewhere else, {@code since} then: it goes on fading on the younger clock. */
		void addActivated(long now, float rads, long since) {
			float had = activatedAt(now);
			long at = had > 0 ? Math.max(activatedAt, since) : since;
			double left = activationLeft(Math.max(0, now - at));
			if (left < 1e-4) return;
			activated = (float) ((had + rads) / left);
			activatedAt = at;
		}

		/** Adds fallout (rad/s now) with the given long-lived share; the decay starts again from now. */
		void addFallout(long now, float rads, float share) {
			RadiationConfig.Clouds cfg = RadiationConfig.get().clouds;
			long age = Math.max(0, now - falloutAt);
			double longHalf = cfg.falloutLongHalfLifeDays * 24000.0;
			double fade = 1;
			double lifetime = cfg.falloutLifetimeDays * 24000.0;
			if (lifetime > 0 && fallout > 0) fade = Math.clamp((lifetime - age) / (0.2 * lifetime), 0, 1);
			double shortPart = fallout <= 0 ? 0 : fallout * (1 - longShare) * Math.pow(0.5, age / (double) IODINE_HALF_LIFE) * fade;
			double longPart = fallout <= 0 ? 0 : fallout * longShare * (longHalf > 0 ? Math.pow(0.5, age / longHalf) : 1) * fade;
			shortPart += rads * (1 - share);
			longPart += rads * share;
			fallout = (float) (shortPart + longPart);
			longShare = fallout > 0 ? (float) (longPart / fallout) : 0;
			falloutAt = now;
		}

		void addLasting(long now, float rads) {
			lasting = lastingAt(now) + rads;
			lastingAt = now;
		}

		/** Washes off a share of all parts (their decay clocks keep running). */
		void scale(float keep) {
			fallout *= keep;
			lasting *= keep;
			activated *= keep;
			if (zeros != null) for (Zero z : zeros) z.rads *= keep;
		}
	}

	/** Per dimension: column key -> patches of that column (usually one). */
	private static final Map<String, Long2ObjectOpenHashMap<List<Patch>>> GROUND = new HashMap<>();
	private static final Map<String, Long2ObjectOpenHashMap<List<Patch>>> WATER = new HashMap<>();
	private static Path path;
	private static boolean dirty;
	private static long version;

	private Contamination() {
	}

	public static long column(int cx, int cz) {
		return ChunkPos.pack(cx, cz);
	}

	/** Changes whenever patches come or go (for the land sweep's index of hot chunks). */
	public static long version() {
		return version;
	}

	// ------------------------------------------------------------------ lifecycle

	public static void load(MinecraftServer server) {
		GROUND.clear();
		WATER.clear();
		path = server.getWorldPath(LevelResource.ROOT).resolve("radiation_contamination.dat");
		dirty = false;
		version++;
		if (!Files.exists(path)) {
			return;
		}
		try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new java.util.zip.GZIPInputStream(Files.newInputStream(path))))) {
			int fileVersion = in.readInt();
			if (fileVersion < 1 || fileVersion > FILE_VERSION) {
				RadiationMod.LOGGER.warn("{}: unknown version {}, ignored", path, fileVersion);
				return;
			}
			for (Map<String, Long2ObjectOpenHashMap<List<Patch>>> map : List.of(GROUND, WATER)) {
				int dims = in.readInt();
				for (int d = 0; d < dims; d++) {
					String dim = in.readUTF();
					int n = in.readInt();
					Long2ObjectOpenHashMap<List<Patch>> cols = map.computeIfAbsent(dim, k -> new Long2ObjectOpenHashMap<>());
					for (int i = 0; i < n; i++) {
						Patch p = new Patch(in.readInt(), in.readInt(), in.readInt());
						p.fallout = in.readFloat();
						p.longShare = in.readFloat();
						p.falloutAt = in.readLong();
						p.lasting = in.readFloat();
						p.lastingAt = in.readLong();
						if (fileVersion >= 2) {
							p.activated = in.readFloat();
							p.activatedAt = in.readLong();
						}
						if (fileVersion >= 3) {
							for (int k = in.readByte(); k > 0; k--) {
								if (p.zeros == null) p.zeros = new ArrayList<>(1);
								Zero z = new Zero(in.readLong());
								z.rads = in.readFloat();
								z.at = in.readLong();
								p.zeros.add(z);
							}
						}
						cols.computeIfAbsent(column(p.cx, p.cz), k -> new ArrayList<>(1)).add(p);
					}
				}
			}
		} catch (Exception e) {
			RadiationMod.LOGGER.error("Could not read {}", path, e);
		}
		RadiationMod.LOGGER.info("Contamination: {} ground and {} water patches", count(GROUND), count(WATER));
	}

	public static void saveIfDirty() {
		if (dirty) save();
	}

	public static void save() {
		if (path == null) return;
		dirty = false;
		try {
			Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
			try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new java.util.zip.GZIPOutputStream(Files.newOutputStream(tmp))))) {
				out.writeInt(FILE_VERSION);
				for (Map<String, Long2ObjectOpenHashMap<List<Patch>>> map : List.of(GROUND, WATER)) {
					out.writeInt(map.size());
					for (var e : map.entrySet()) {
						out.writeUTF(e.getKey());
						List<Patch> all = new ArrayList<>();
						for (List<Patch> l : e.getValue().values()) all.addAll(l);
						out.writeInt(all.size());
						for (Patch p : all) {
							out.writeInt(p.cx);
							out.writeInt(p.cz);
							out.writeInt(p.y);
							out.writeFloat(p.fallout);
							out.writeFloat(p.longShare);
							out.writeLong(p.falloutAt);
							out.writeFloat(p.lasting);
							out.writeLong(p.lastingAt);
							out.writeFloat(p.activated);
							out.writeLong(p.activatedAt);
							out.writeByte(p.zeros == null ? 0 : p.zeros.size());
							if (p.zeros != null) {
								for (Zero z : p.zeros) {
									out.writeLong(z.life);
									out.writeFloat(z.rads);
									out.writeLong(z.at);
								}
							}
						}
					}
				}
			}
			Files.move(tmp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		} catch (Exception e) {
			RadiationMod.LOGGER.error("Could not write {}", path, e);
		}
	}

	public static void unload() {
		save();
		path = null;
		GROUND.clear();
		WATER.clear();
	}

	private static int count(Map<String, Long2ObjectOpenHashMap<List<Patch>>> map) {
		int n = 0;
		for (var cols : map.values()) for (List<Patch> l : cols.values()) n += l.size();
		return n;
	}

	public static int groundPatches() {
		return count(GROUND);
	}

	public static int waterPatches() {
		return count(WATER);
	}

	// ------------------------------------------------------------------ surfaces

	/** The air block above the surface of a column, or UNKNOWN if its chunk is not loaded. */
	private static int surface(ServerLevel level, int x, int z) {
		if (!level.hasChunk(x >> 4, z >> 4)) return UNKNOWN;
		return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
	}

	private static boolean water(ServerLevel level, int x, int y, int z) {
		return level.getFluidState(new BlockPos(x, y, z)).is(FluidTags.WATER);
	}

	private static List<Patch> patches(Map<String, Long2ObjectOpenHashMap<List<Patch>>> map, String dim, int cx, int cz, boolean create) {
		Long2ObjectOpenHashMap<List<Patch>> cols = map.get(dim);
		if (cols == null) {
			if (!create) return null;
			cols = new Long2ObjectOpenHashMap<>();
			map.put(dim, cols);
		}
		List<Patch> list = cols.get(column(cx, cz));
		if (list == null && create) {
			list = new ArrayList<>(1);
			cols.put(column(cx, cz), list);
		}
		return list;
	}

	/** The patch at about that height (within a block), made if missing. */
	private static Patch patch(Map<String, Long2ObjectOpenHashMap<List<Patch>>> map, String dim, int cx, int cz, int y) {
		List<Patch> list = patches(map, dim, cx, cz, true);
		for (Patch p : list) {
			if (p.y == y || p.y != UNKNOWN && y != UNKNOWN && Math.abs(p.y - y) <= 1) return p;
		}
		Patch p = new Patch(cx, cz, y);
		list.add(p);
		version++;
		return p;
	}

	/**
	 * Where contamination landing on {@code (x, y, z)} ends up: in the water if it is water there, otherwise on the ground
	 * at that height. {@code y} UNKNOWN = on the surface of the column, wherever that is.
	 */
	private static void land(ServerLevel level, int x, int y, int z, Consumer<Patch> add) {
		String dim = RadiationTracker.dimensionId(level);
		int surface = y == UNKNOWN ? surface(level, x, z) : y;
		if (surface != UNKNOWN && water(level, x, surface - 1, z)) {
			// on a lake or river: up to its surface
			int top = surface;
			while (water(level, x, top, z) && top < surface + 64) top++;
			add.accept(patch(WATER, dim, x >> SHIFT, z >> SHIFT, top));
		} else {
			add.accept(patch(GROUND, dim, x >> SHIFT, z >> SHIFT, surface));
		}
		dirty = true;
	}

	// ------------------------------------------------------------------ adding

	/**
	 * Fallout from a cloud: {@code rads} at the centre, fading linearly to nothing at {@code radius} (the same dose field as
	 * the fallout sources up to 1.9), on the surface of every 4x4 column in reach.
	 */
	public static void depositFallout(ServerLevel level, double x, double z, double rads, double radius, float longShare) {
		long now = level.getGameTime();
		int c0x = (int) Math.floor((x - radius) / 4), c1x = (int) Math.floor((x + radius) / 4);
		int c0z = (int) Math.floor((z - radius) / 4), c1z = (int) Math.floor((z + radius) / 4);
		for (int cx = c0x; cx <= c1x; cx++) {
			for (int cz = c0z; cz <= c1z; cz++) {
				double dx = cx * 4 + 2 - x, dz = cz * 4 + 2 - z;
				double d = Math.sqrt(dx * dx + dz * dz);
				if (d >= radius) continue;
				float value = (float) (rads * (1 - d / radius));
				if (value < GONE) continue;
				land(level, cx * 4 + 2, UNKNOWN, cz * 4 + 2, p -> p.addFallout(now, value, longShare));
			}
		}
	}

	/**
	 * Neutrons have made the land radioactive: {@code rads} in the middle, falling off with the square towards {@code radius}.
	 * Ground that is active already becomes as strong as the stronger of the two, so many bursts do not add up.
	 */
	public static void activate(ServerLevel level, double x, double z, double rads, double radius) {
		long now = level.getGameTime();
		String dim = RadiationTracker.dimensionId(level);
		for (int cx = (int) Math.floor((x - radius) / 4); cx <= (int) Math.floor((x + radius) / 4); cx++) {
			for (int cz = (int) Math.floor((z - radius) / 4); cz <= (int) Math.floor((z + radius) / 4); cz++) {
				double dx = cx * 4 + 2 - x, dz = cz * 4 + 2 - z;
				double k = 1 - Math.sqrt(dx * dx + dz * dz) / radius;
				if (k <= 0) continue;
				float value = (float) (rads * k * k);
				if (value < GONE * 10) continue;
				settleColumn(level, dim, cx, cz);
				land(level, cx * 4 + 2, UNKNOWN, cz * 4 + 2, p -> p.activate(now, value));
			}
		}
	}

	/** Gives patches from before the land was loaded their height, or the column would count twice. */
	private static void settleColumn(ServerLevel level, String dim, int cx, int cz) {
		List<Patch> list = patches(GROUND, dim, cx, cz, false);
		if (list != null) {
			for (Patch p : List.copyOf(list)) {
				if (p.y == UNKNOWN) settle(level, p, GROUND.get(dim));
			}
		}
	}

	/**
	 * Ground zero of a nuclear detonation: {@code rads} at {@code centre}, falling off with the square of the distance towards
	 * {@code radius}, on the land and in the water. Detonations add up, each kind fading with its own {@code life} (ticks).
	 */
	public static void groundZero(ServerLevel level, Vec3 centre, double rads, double radius, long life) {
		long now = level.getGameTime();
		String dim = RadiationTracker.dimensionId(level);
		for (int cx = (int) Math.floor((centre.x - radius) / 4); cx <= (int) Math.floor((centre.x + radius) / 4); cx++) {
			for (int cz = (int) Math.floor((centre.z - radius) / 4); cz <= (int) Math.floor((centre.z + radius) / 4); cz++) {
				int x = cx * 4 + 2, z = cz * 4 + 2, s = surface(level, x, z);
				double dx = x - centre.x, dz = z - centre.z, dy = s == UNKNOWN ? 0 : s - centre.y;
				double k = 1 - Math.sqrt(dx * dx + dy * dy + dz * dz) / radius;
				if (k <= 0) continue;
				float value = (float) (rads * k * k);
				if (value < GONE * 10) continue;
				settleColumn(level, dim, cx, cz);
				land(level, x, UNKNOWN, z, p -> p.addZero(now, value, life, now));
			}
		}
	}

	/**
	 * The land within {@code radius} has changed its shape (a crater): contamination left hanging in the air falls down, and that
	 * of a ground zero ends up on the new surface, rubble and ejecta included, or in the water that is there now.
	 */
	public static void resettle(ServerLevel level, double x, double z, double radius) {
		String dim = RadiationTracker.dimensionId(level);
		long now = level.getGameTime();
		for (int cx = (int) Math.floor((x - radius) / 4); cx <= (int) Math.floor((x + radius) / 4); cx++) {
			for (int cz = (int) Math.floor((z - radius) / 4); cz <= (int) Math.floor((z + radius) / 4); cz++) {
				int mx = cx * 4 + 2, mz = cz * 4 + 2;
				if ((mx - x) * (mx - x) + (mz - z) * (mz - z) > radius * radius) continue;
				int s = surface(level, mx, mz);
				List<Patch> wet = patches(WATER, dim, cx, cz, false);
				if (wet != null && s != UNKNOWN) {
					for (Patch p : List.copyOf(wet)) {
						if (water(level, mx, p.y - 1, mz)) continue;
						wet.remove(p);      // the water is gone, what was in it is not
						patch(GROUND, dim, cx, cz, UNKNOWN).take(now, p, 1);
						dirty = true;
					}
				}
				List<Patch> list = patches(GROUND, dim, cx, cz, false);
				if (list == null) continue;
				for (Patch p : list) {
					if (p.y != UNKNOWN && (p.zeros != null ? p.y != s : s != UNKNOWN && p.y > s)) {
						p.y = UNKNOWN;
						dirty = true;
					}
				}
				settleColumn(level, dim, cx, cz);
				for (int i = list.size() - 1; i > 0; i--) {
					for (int j = 0; j < i; j++) {
						if (list.get(j).y == list.get(i).y) {
							list.get(j).take(now, list.remove(i), 1);
							break;
						}
					}
				}
			}
		}
		version++;
	}

	/** Whether {@code (x, y, z)}, an air block above the ground, belongs to a patch: at its height, or both on the surface of a slope. */
	private static boolean matches(ServerLevel level, Patch p, int x, int y, int z) {
		if (p.y == UNKNOWN) return false;
		int d = Math.abs(p.y - y);
		return d <= 1 || Math.abs(surface(level, x, z) - y) <= 1 && Math.abs(surface(level, p.cx * 4 + 2, p.cz * 4 + 2) - p.y) <= 1;
	}

	/** Lasting contamination (spilled fission products...) on the surface at {@code pos} (the air block above it). */
	public static void contaminate(ServerLevel level, BlockPos pos, float rads) {
		if (!(rads > 0)) return;
		long now = level.getGameTime();
		land(level, pos.getX(), pos.getY(), pos.getZ(), p -> p.addLasting(now, rads));
	}

	/**
	 * The contamination (rad/s) of the patch at {@code pos}: the ground patch of that column within a block of that
	 * height, or, if {@code pos} is in water, that water.
	 */
	public static float at(ServerLevel level, BlockPos pos) {
		long now = level.getGameTime();
		String dim = RadiationTracker.dimensionId(level);
		boolean wet = level.getFluidState(pos).is(FluidTags.WATER);
		List<Patch> list = patches(wet ? WATER : GROUND, dim, pos.getX() >> SHIFT, pos.getZ() >> SHIFT, false);
		Patch mixed = mixed(level, pos, wet);
		if (mixed != null) return mixed.radsAt(now);
		if (list == null) return 0;
		float most = 0;
		for (Patch p : list) {
			boolean match = wet ? p.y >= pos.getY() && p.y - pos.getY() <= 64 : matches(level, p, pos.getX(), pos.getY(), pos.getZ());
			if (match) most = Math.max(most, p.radsAt(now));
		}
		return most;
	}

	/**
	 * A 4x4 column can be half land, half water (a shore, puddles in a crater), but what comes down lies in one patch, where its
	 * middle is. This is that patch for a place in the other half; null if the place has a patch of its own, or there is none.
	 */
	private static Patch mixed(ServerLevel level, BlockPos pos, boolean wet) {
		String dim = RadiationTracker.dimensionId(level);
		int cx = pos.getX() >> SHIFT, cz = pos.getZ() >> SHIFT;
		List<Patch> other = patches(wet ? GROUND : WATER, dim, cx, cz, false);
		if (other == null) return null;
		List<Patch> own = patches(wet ? WATER : GROUND, dim, cx, cz, false);
		if (own != null) {
			for (Patch p : own) {
				if (wet ? p.y >= pos.getY() && p.y - pos.getY() <= 64 : matches(level, p, pos.getX(), pos.getY(), pos.getZ())) return null;
			}
		}
		int y = pos.getY();
		if (wet) {
			y = surface(level, pos.getX(), pos.getZ());
			if (y == UNKNOWN || y < pos.getY() || y - pos.getY() > 64) return null;
		}
		for (Patch p : other) if (matches(level, p, pos.getX(), y, pos.getZ())) return p;
		return null;
	}

	/** What a Geiger counter reads off one patch: fallout, lasting, activated and ground zero parts now (rad/s), water or ground, and the strongest patch next to it. */
	public record Reading(float fallout, float lasting, float activated, float groundZero, boolean water, int y, float strongestNear) {
		public float total() {
			return fallout + lasting + activated + groundZero;
		}
	}

	/**
	 * The patch at {@code pos} (the air block above the ground, or a water block), split into fallout and lasting
	 * contamination, plus the strongest patch in the eight columns around it at about that height.
	 */
	public static Reading read(ServerLevel level, BlockPos pos) {
		long now = level.getGameTime();
		String dim = RadiationTracker.dimensionId(level);
		boolean wet = level.getFluidState(pos).is(FluidTags.WATER);
		Map<String, Long2ObjectOpenHashMap<List<Patch>>> map = wet ? WATER : GROUND;
		int cx = pos.getX() >> SHIFT, cz = pos.getZ() >> SHIFT;
		float fallout = 0, lasting = 0, activated = 0, zero = 0, near = 0;
		int y = pos.getY();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				List<Patch> list = patches(map, dim, cx + dx, cz + dz, false);
				if (list == null) continue;
				for (Patch p : list) {
					boolean match = wet ? p.y >= pos.getY() && p.y - pos.getY() <= 64 : matches(level, p, pos.getX(), pos.getY(), pos.getZ());
					if (!match) continue;
					if (dx == 0 && dz == 0) {
						if (p.radsAt(now) > fallout + lasting + activated + zero) {
							fallout = p.falloutAt(now);
							lasting = p.lastingAt(now);
							activated = p.activatedAt(now);
							zero = p.zeroAt(now);
							y = p.y;
						}
					} else {
						near = Math.max(near, p.radsAt(now));
					}
				}
			}
		}
		Patch mixed = mixed(level, pos, wet);
		if (mixed != null) {
			return new Reading(mixed.falloutAt(now), mixed.lastingAt(now), mixed.activatedAt(now), mixed.zeroAt(now), wet, mixed.y, near);
		}
		return new Reading(fallout, lasting, activated, zero, wet, y, near);
	}

	// ------------------------------------------------------------------ dose rates

	/**
	 * Dose rate at a point from contaminated ground near it: every patch within a few blocks counts by how near it is
	 * (an even field gives its own value one metre above it), weaker higher up, shielded by what lies in between. A ground zero
	 * lies all over the land, so for that part it counts how well the place is enclosed on all sides ({@link Shelter}), or how
	 * little lies between it and the patch if that is less (on the floor of a crater).
	 */
	public static double groundDose(ServerLevel level, Vec3 pos, RadiationConfig config) {
		return groundDose(level, pos, config, null);
	}

	/** The part of {@link #groundDose} that comes from ground and shallow water activated by neutrons. */
	static double activationDose(ServerLevel level, Vec3 pos, RadiationConfig config) {
		double[] parts = new double[6];
		double weights = groundParts(level, pos, config, parts)[1];
		return weights > 0 ? parts[1] / weights + parts[5] / weights : 0;
	}

	/** @param breakdown if not null, receives what it comes from: fallout, activation, ground zero, lasting, shallow water */
	static double groundDose(ServerLevel level, Vec3 pos, RadiationConfig config, Breakdown breakdown) {
		double[] parts = breakdown == null ? null : new double[6];
		double[] r = groundParts(level, pos, config, parts);
		double sum = r[0], weights = r[1];
		if (parts != null && weights > 0) {
			breakdown.add(Breakdown.Kind.GROUND_FALLOUT, "", null, parts[0] / weights);
			breakdown.add(Breakdown.Kind.GROUND_ACTIVATED, "", null, parts[1] / weights);
			breakdown.add(Breakdown.Kind.GROUND_ZERO, "", null, parts[2] / weights);
			breakdown.add(Breakdown.Kind.GROUND_LASTING, "", null, parts[3] / weights);
			breakdown.add(Breakdown.Kind.SHALLOW_WATER, "", null, parts[4] / weights);
		}
		return weights > 0 ? sum / weights : 0;
	}

	/**
	 * The sum over the patches around {@code pos} and the sum of their weights. {@code parts}, if not null, receives the sums by
	 * origin: fallout, activation, ground zero, lasting, shallow water, and how much of the shallow water's is activation.
	 */
	private static double[] groundParts(ServerLevel level, Vec3 pos, RadiationConfig config, double[] parts) {
		Long2ObjectOpenHashMap<List<Patch>> cols = GROUND.get(RadiationTracker.dimensionId(level));
		Long2ObjectOpenHashMap<List<Patch>> wet = WATER.get(RadiationTracker.dimensionId(level));
		if (wet != null && (wet.isEmpty() || level.getFluidState(BlockPos.containing(pos)).is(FluidTags.WATER))) wet = null;      // (waterDose)
		if (cols == null) cols = new Long2ObjectOpenHashMap<>();
		if (cols.isEmpty() && wet == null) return new double[2];
		long now = level.getGameTime();
		int pcx = (int) Math.floor(pos.x) >> SHIFT, pcz = (int) Math.floor(pos.z) >> SHIFT;
		double weights = 0, sum = 0;
		float open = -1;      // share of a ground zero that gets in from all around, looked up when needed
		for (int cx = pcx - 1; cx <= pcx + 1; cx++) {
			for (int cz = pcz - 1; cz <= pcz + 1; cz++) {
				double dx = cx * 4 + 2 - pos.x, dz = cz * 4 + 2 - pos.z;
				double w = 1 / (1 + (dx * dx + dz * dz) / 16);
				weights += w;
				double puddle = wet == null ? 0 : puddle(level, wet.get(column(cx, cz)), pos, now, false) * w;
				if (puddle > EmitterIndex.NEGLIGIBLE) {
					if (open < 0) open = Shelter.fromFallout(level, pos, config);
					int top = wet.get(column(cx, cz)).getFirst().y;
					double value = puddle * (open > 0.99 ? open : Math.max(open, RadiationTracker.transmission(level, new Vec3(cx * 4 + 2, top + 0.5, cz * 4 + 2), pos, null, config)));
					sum += value;
					if (parts != null) {
						parts[4] += value;
						parts[5] += value * puddle(level, wet.get(column(cx, cz)), pos, now, true) * w / puddle;
					}
				}
				List<Patch> list = cols.get(column(cx, cz));
				if (list == null) continue;
				for (int i = 0; i < list.size(); i++) {
					Patch p = list.get(i);
					if (p.y == UNKNOWN) {
						settle(level, p, cols);
						if (i >= list.size() || list.get(i) != p) {
							// it was water: moved over to the water patches
							i--;
							continue;
						}
						if (p.y == UNKNOWN) continue;
					}
					float rads = p.radsAt(now);
					if (rads < GONE) continue;
					double h = pos.y - p.y;
					if (h < -24 || h > 64) continue;
					double height = h <= 1.5 ? 1 : 1 / (1 + (h - 1.5) / 8);
					if (p.zeros != null) {
						float z = p.zeroAt(now);
						rads -= z;
						if (z * w * height > EmitterIndex.NEGLIGIBLE) {
							if (open < 0) open = Shelter.fromFallout(level, pos, config);
							double value = z * w * height * (open > 0.99 ? open
									: Math.max(open, RadiationTracker.transmission(level, new Vec3(cx * 4 + 2, p.y + 0.5, cz * 4 + 2), pos, null, config)));
							sum += value;
							if (parts != null) parts[2] += value;
						}
					}
					double value = rads * w * height;
					if (value < EmitterIndex.NEGLIGIBLE) continue;
					Vec3 from = new Vec3(cx * 4 + 2, p.y + 0.5, cz * 4 + 2);
					value *= RadiationTracker.transmission(level, from, pos, null, config);
					sum += value;
					if (parts != null) {
						parts[0] += value * p.falloutAt(now) / rads;
						parts[1] += value * p.activatedAt(now) / rads;
						parts[3] += value * p.lastingAt(now) / rads;
					}
				}
			}
		}
		return new double[]{sum, weights};
	}

	/**
	 * What shallow water lets through of a nuclear or neutron weapon's radiation to someone beside or above it: all of it from a
	 * puddle one block deep, less the deeper, nothing from four blocks (deeper water shields).
	 */
	/** Splits the dose of a swimmer ({@link #waterDose}) into what contaminated the water. */
	static void waterOrigins(ServerLevel level, Vec3 pos, double dose, Breakdown breakdown) {
		Reading r = read(level, BlockPos.containing(pos));
		if (r.total() <= 0) return;
		double k = dose / r.total();
		breakdown.add(Breakdown.Kind.WATER_FALLOUT, "", null, r.fallout() * k);
		breakdown.add(Breakdown.Kind.WATER_ACTIVATED, "", null, r.activated() * k);
		breakdown.add(Breakdown.Kind.WATER_ZERO, "", null, r.groundZero() * k);
		breakdown.add(Breakdown.Kind.WATER_LASTING, "", null, r.lasting() * k);
	}

	private static double puddle(ServerLevel level, List<Patch> list, Vec3 pos, long now, boolean activationOnly) {
		if (list == null) return 0;
		double sum = 0;
		for (Patch p : list) {
			double h = pos.y - p.y;
			if (h < -24 || h > 64 || p.zeros == null && p.activated <= 0) continue;
			int x = p.cx * 4 + 2, z = p.cz * 4 + 2, depth = 1;
			if (!level.hasChunk(x >> 4, z >> 4)) continue;
			while (depth < 4 && water(level, x, p.y - 1 - depth, z)) depth++;
			if (depth >= 4) continue;
			sum += ((activationOnly ? 0 : p.zeroAt(now)) + p.activatedAt(now)) * (h <= 1.5 ? 1 : 1 / (1 + (h - 1.5) / 8)) * Math.pow(0.65, depth - 1);
		}
		return sum;
	}

	/** Dose rate of the water around a point, if the point is in water. */
	public static double waterDose(ServerLevel level, Vec3 pos) {
		Long2ObjectOpenHashMap<List<Patch>> cols = WATER.get(RadiationTracker.dimensionId(level));
		BlockPos b = BlockPos.containing(pos);
		if (!level.getFluidState(b).is(FluidTags.WATER)) return 0;
		Patch mixed = mixed(level, b, true);
		if (mixed != null) return mixed.radsAt(level.getGameTime());
		if (cols == null || cols.isEmpty()) return 0;
		List<Patch> list = cols.get(column(b.getX() >> SHIFT, b.getZ() >> SHIFT));
		if (list == null) return 0;
		long now = level.getGameTime();
		double most = 0;
		for (Patch p : list) {
			// the patch's surface above the point, and not a different pond far below or above
			if (p.y >= b.getY() && p.y - b.getY() <= 64) most = Math.max(most, p.radsAt(now));
		}
		return most;
	}

	/** A patch put down on unloaded land gets its real surface (and moves into the water if that is water). */
	private static void settle(ServerLevel level, Patch p, Long2ObjectOpenHashMap<List<Patch>> cols) {
		int x = p.cx * 4 + 2, z = p.cz * 4 + 2;
		int s = surface(level, x, z);
		if (s == UNKNOWN) return;
		if (water(level, x, s - 1, z)) {
			List<Patch> list = cols.get(column(p.cx, p.cz));
			if (list != null) list.remove(p);
			int top = s;
			while (water(level, x, top, z) && top < s + 64) top++;
			Patch w = patch(WATER, RadiationTracker.dimensionId(level), p.cx, p.cz, top);
			long now = level.getGameTime();
			w.take(now, p, 1);
			p.y = top;
			version++;
		} else {
			p.y = s;
		}
		dirty = true;
	}

	// ------------------------------------------------------------------ washing off

	/**
	 * Washes {@code share} of the contamination off the ground within {@code radius} blocks of {@code centre} (patches
	 * within two blocks of its height). {@code runoff} of what comes off flows into the nearest water within 16 blocks, the
	 * rest goes down the drain. Returns the dose rate (rad/s) washed off.
	 */
	public static float wash(ServerLevel level, BlockPos centre, double radius, float share, float runoff) {
		Long2ObjectOpenHashMap<List<Patch>> cols = GROUND.get(RadiationTracker.dimensionId(level));
		if (cols == null) cols = new Long2ObjectOpenHashMap<>();
		long now = level.getGameTime();
		Patch off = new Patch(0, 0, UNKNOWN);
		int r = (int) Math.ceil(radius / 4) + 1;
		int ccx = centre.getX() >> SHIFT, ccz = centre.getZ() >> SHIFT;
		for (int cx = ccx - r; cx <= ccx + r; cx++) {
			for (int cz = ccz - r; cz <= ccz + r; cz++) {
				double dx = cx * 4 + 2 - (centre.getX() + 0.5), dz = cz * 4 + 2 - (centre.getZ() + 0.5);
				if (dx * dx + dz * dz > (radius + 2) * (radius + 2)) continue;
				List<Patch> list = cols.get(column(cx, cz));
				if (list == null) continue;
				for (Patch p : List.copyOf(list)) {
					if (p.y == UNKNOWN) settle(level, p, cols);
					if (p.y == UNKNOWN || !list.contains(p) || Math.abs(p.y - centre.getY()) > 2 && (cx != ccx || cz != ccz) && Math.abs(p.y - centre.getY()) > SLOPE
							|| Math.abs(p.y - centre.getY()) > 2 && !matches(level, p, centre.getX(), centre.getY(), centre.getZ())) continue;
					off.take(now, p, share);
					p.scale(1 - share);
				}
			}
		}
		Patch puddle = level.getFluidState(centre).is(FluidTags.WATER) ? null : mixed(level, centre, false);
		if (puddle != null) {
			off.take(now, puddle, share);      // the wet half of a patch on the shore
			puddle.scale(1 - share);
		}
		float removed = off.radsAt(now);
		if (removed <= 0) return 0;
		dirty = true;
		if (runoff > 0) {
			Patch water = nearestWater(level, centre, 16);
			if (water != null) {
				water.take(now, off, runoff);
			}
		}
		return removed;
	}

	/** The water patch of the nearest water surface within {@code reach} blocks (looking at column centres). */
	private static Patch nearestWater(ServerLevel level, BlockPos from, int reach) {
		Patch best = null;
		double bestD = Double.MAX_VALUE;
		for (int dx = -reach; dx <= reach; dx += 2) {
			for (int dz = -reach; dz <= reach; dz += 2) {
				double d = dx * dx + dz * dz;
				if (d > reach * reach || d >= bestD) continue;
				int x = from.getX() + dx, z = from.getZ() + dz;
				int s = surface(level, x, z);
				if (s == UNKNOWN || Math.abs(s - from.getY()) > 8 || !water(level, x, s - 1, z)) continue;
				bestD = d;
				best = patch(WATER, RadiationTracker.dimensionId(level), x >> SHIFT, z >> SHIFT, s);
			}
		}
		return best;
	}

	// ------------------------------------------------------------------ upkeep (part of the land sweep)

	/** Forgets patches that have faded away; lets contaminated water mix with the water next to it. */
	static void upkeep(MinecraftServer server, boolean mix) {
		for (Map<String, Long2ObjectOpenHashMap<List<Patch>>> map : List.of(GROUND, WATER)) {
			for (var e : map.entrySet()) {
				long now = RadiationTracker.timeIn(server, e.getKey());
				for (Iterator<List<Patch>> it = e.getValue().values().iterator(); it.hasNext(); ) {
					List<Patch> list = it.next();
					if (list.removeIf(p -> p.radsAt(now) < GONE)) {
						version++;
						dirty = true;
					}
					if (list.isEmpty()) it.remove();
				}
			}
		}
		if (mix) {
			float share = RadiationConfig.get().contamination.waterMixing;
			if (share > 0) {
				for (ServerLevel level : server.getAllLevels()) mixWater(level, level.getGameTime(), share);
			}
		}
	}

	/** Each water patch shares {@code share} of its excess with every neighbouring water column at the same level. */
	private static void mixWater(ServerLevel level, long now, float share) {
		Long2ObjectOpenHashMap<List<Patch>> cols = WATER.get(RadiationTracker.dimensionId(level));
		if (cols == null || cols.isEmpty()) return;
		List<Patch> all = new ArrayList<>();
		for (List<Patch> l : cols.values()) all.addAll(l);
		int[][] sides = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
		for (Patch p : all) {
			float rads = p.radsAt(now);
			if (rads < GONE * 20) continue;
			for (int[] s : sides) {
				int nx = p.cx + s[0], nz = p.cz + s[1];
				int x = nx * 4 + 2, z = nz * 4 + 2;
				if (!level.hasChunk(x >> 4, z >> 4) || !water(level, x, p.y - 1, z)) continue;
				Patch n = patch(WATER, RadiationTracker.dimensionId(level), nx, nz, p.y);
				float diff = rads - n.radsAt(now);
				if (diff <= GONE) continue;
				float moved = diff * share;
				float keep = 1 - moved / Math.max(rads, 1e-9f);
				n.take(now, p, moved / rads);
				p.scale(keep);
				rads = p.radsAt(now);
				dirty = true;
			}
		}
	}

	/** Chunks with contamination of at least {@code low} rad/s, for the land sweep. */
	static void markHot(MinecraftServer server, float low, java.util.function.BiConsumer<String, long[]> mark) {
		for (Map<String, Long2ObjectOpenHashMap<List<Patch>>> map : List.of(GROUND, WATER)) {
			for (var e : map.entrySet()) {
				long now = RadiationTracker.timeIn(server, e.getKey());
				for (List<Patch> list : e.getValue().values()) {
					for (Patch p : list) {
						if (p.radsAt(now) >= low) {
							mark.accept(e.getKey(), new long[]{p.cx * 4L - 6, p.cz * 4L - 6, p.cx * 4L + 9, p.cz * 4L + 9});
						}
					}
				}
			}
		}
	}

	/** What a map shows of a contaminated patch: its 4x4 column (west/north corner), height, dose rate, water or not. */
	public interface PatchVisitor {
		void visit(int x, int y, int z, float rads, boolean water);
	}

	/** Every patch of the level with at least {@code least} rad/s (height UNKNOWN = not settled yet). */
	public static void forEach(ServerLevel level, float least, PatchVisitor visitor) {
		long now = level.getGameTime();
		String dim = RadiationTracker.dimensionId(level);
		for (var entry : List.of(Map.entry(false, GROUND), Map.entry(true, WATER))) {
			Long2ObjectOpenHashMap<List<Patch>> cols = entry.getValue().get(dim);
			if (cols == null) continue;
			for (List<Patch> list : cols.values()) {
				for (Patch p : list) {
					float r = p.radsAt(now);
					if (r >= least) visitor.visit(p.cx * 4, p.y, p.cz * 4, r, entry.getKey());
				}
			}
		}
	}

	/** Lines for {@code /radiation contamination}, translated on the player's side. */
	public static List<net.minecraft.network.chat.Component> text(ServerLevel level, BlockPos at, int radius) {
		List<net.minecraft.network.chat.Component> lines = new ArrayList<>();
		describeAll(level, at, radius, lines);
		return lines;
	}

	/** Lines for {@code /radiation contamination} (plain English, for logs and tests). */
	public static List<String> describe(ServerLevel level, BlockPos at, int radius) {
		return describeAll(level, at, radius, null);
	}

	private static List<String> describeAll(ServerLevel level, BlockPos at, int radius, List<net.minecraft.network.chat.Component> out) {
		List<String> lines = new ArrayList<>();
		long now = level.getGameTime();
		String dim = RadiationTracker.dimensionId(level);
		for (var entry : List.of(Map.entry("ground", GROUND), Map.entry("water", WATER))) {
			Long2ObjectOpenHashMap<List<Patch>> cols = entry.getValue().get(dim);
			if (cols == null) continue;
			int n = 0;
			double most = 0, total = 0;
			Patch strongest = null;
			for (List<Patch> list : cols.values()) {
				for (Patch p : list) {
					double dx = p.cx * 4 + 2 - at.getX(), dz = p.cz * 4 + 2 - at.getZ();
					if (dx * dx + dz * dz > (double) radius * radius) continue;
					float r = p.radsAt(now);
					n++;
					total += r;
					if (r > most) {
						most = r;
						strongest = p;
					}
				}
			}
			String where = strongest == null ? "" : String.format(Locale.ROOT, " at %d %s %d", strongest.cx * 4 + 2,
					strongest.y == UNKNOWN ? "?" : Integer.toString(strongest.y), strongest.cz * 4 + 2);
			lines.add(String.format(Locale.ROOT, "%s: %d patches within %d blocks, strongest %.3f rad/s%s, sum %.2f", entry.getKey(), n, radius, most, where, total));
			if (out != null) {
				out.add(net.minecraft.network.chat.Component.translatable("commands.radiation.contamination." + entry.getKey(), n, radius,
						String.format(Locale.ROOT, "%.3f", most), strongest == null ? net.minecraft.network.chat.Component.empty()
								: net.minecraft.network.chat.Component.translatable("commands.radiation.contamination.at", String.format(Locale.ROOT, "%d %s %d",
										strongest.cx * 4 + 2, strongest.y == UNKNOWN ? "?" : Integer.toString(strongest.y), strongest.cz * 4 + 2)),
						String.format(Locale.ROOT, "%.2f", total)));
			}
		}
		return lines;
	}

	/** Removes every patch within {@code radius} blocks (command). */
	public static int clear(ServerLevel level, BlockPos at, int radius) {
		int n = 0;
		String dim = RadiationTracker.dimensionId(level);
		for (Map<String, Long2ObjectOpenHashMap<List<Patch>>> map : List.of(GROUND, WATER)) {
			Long2ObjectOpenHashMap<List<Patch>> cols = map.get(dim);
			if (cols == null) continue;
			for (Iterator<List<Patch>> it = cols.values().iterator(); it.hasNext(); ) {
				List<Patch> list = it.next();
				int before = list.size();
				list.removeIf(p -> {
					double dx = p.cx * 4 + 2 - at.getX(), dz = p.cz * 4 + 2 - at.getZ();
					return dx * dx + dz * dz <= (double) radius * radius;
				});
				n += before - list.size();
				if (list.isEmpty()) it.remove();
			}
		}
		if (n > 0) {
			version++;
			dirty = true;
		}
		return n;
	}
}
