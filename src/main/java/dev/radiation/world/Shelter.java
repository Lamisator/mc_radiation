package dev.radiation.world;

import dev.radiation.config.RadiationConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * How well a place is enclosed. Radiation that comes from everywhere - the fallout at a ground zero, a radiation zone - has
 * no line from a source that a wall could cross. Instead rays go out from the place in all directions until they come out
 * under the open sky, each weakened by what it passes: a closed vault lets next to nothing in, an open door or a hole
 * in the roof as much as it takes up of the view.
 */
final class Shelter {
	private static final int RAYS = 48;
	private static final int MAX_DISTANCE = 96;
	private static final int KEEP_TICKS = 40;
	private static final double OPAQUE = 1e-7;
	private static final Vec3[] DIRECTIONS = directions();

	private record Key(ServerLevel level, long pos, @Nullable String zone) {
	}

	private record Entry(float value, long until) {
	}

	private static final Map<Key, Entry> CACHE = new HashMap<>();

	private Shelter() {
	}

	/** Evenly spread from a little below the horizon up to the zenith. */
	private static Vec3[] directions() {
		Vec3[] out = new Vec3[RAYS];
		for (int i = 0; i < RAYS; i++) {
			double y = -0.15 + 1.15 * (i + 0.5) / RAYS;
			double r = Math.sqrt(1 - y * y), a = i * Math.PI * (3 - Math.sqrt(5));
			out[i] = new Vec3(Math.cos(a) * r, y, Math.sin(a) * r);
		}
		return out;
	}

	static void clear() {
		CACHE.clear();
	}

	/** Share of the radiation of fallout lying all over the land that reaches a point; every block counts as a shield. */
	static float fromFallout(ServerLevel level, Vec3 pos, RadiationConfig config) {
		return cached(level, pos, null, config);
	}

	/**
	 * Share of a zone's radiation at a point inside it. Only heavy shielding and vault doors count, so that ordinary buildings
	 * in a zone stay as dangerous as the zone was set up to be; and only between the point and the zone's border.
	 */
	static float fromZone(ServerLevel level, Vec3 pos, RadiationSources.Zone zone, RadiationConfig config) {
		return cached(level, pos, zone, config);
	}

	private static float cached(ServerLevel level, Vec3 pos, RadiationSources.@Nullable Zone zone, RadiationConfig config) {
		BlockPos b = BlockPos.containing(pos);
		LevelChunk chunk = level.getChunkSource().getChunkNow(b.getX() >> 4, b.getZ() >> 4);
		if (chunk == null || chunk.getHeight(Heightmap.Types.WORLD_SURFACE, b.getX() & 15, b.getZ() & 15) < b.getY()) {
			return 1;      // nothing overhead
		}
		long now = level.getGameTime();
		Key key = new Key(level, b.asLong(), zone == null ? null : zone.name);
		Entry e = CACHE.get(key);
		if (e != null && e.until >= now && e.until <= now + KEEP_TICKS) {
			return e.value;
		}
		double sum = 0;
		for (Vec3 d : DIRECTIONS) {
			sum += ray(level, pos, d, zone, config);
		}
		float value = (float) (sum / RAYS);
		if (CACHE.size() > 8192) {
			CACHE.clear();
		}
		CACHE.put(key, new Entry(value, now + KEEP_TICKS));
		return value;
	}

	/** What is left of a ray once it is outside, going from block to block. */
	private static double ray(ServerLevel level, Vec3 from, Vec3 dir, RadiationSources.@Nullable Zone zone, RadiationConfig config) {
		int x = Mth.floor(from.x), y = Mth.floor(from.y), z = Mth.floor(from.z);
		int sx = dir.x >= 0 ? 1 : -1, sy = dir.y >= 0 ? 1 : -1, sz = dir.z >= 0 ? 1 : -1;
		double dx = 1 / Math.max(1e-9, Math.abs(dir.x)), dy = 1 / Math.max(1e-9, Math.abs(dir.y)), dz = 1 / Math.max(1e-9, Math.abs(dir.z));
		double tx = (sx > 0 ? x + 1 - from.x : from.x - x) * dx;
		double ty = (sy > 0 ? y + 1 - from.y : from.y - y) * dy;
		double tz = (sz > 0 ? z + 1 - from.z : from.z - z) * dz;
		double through = 1, t = 0;
		LevelChunk chunk = null;
		int cx = Integer.MIN_VALUE, cz = Integer.MIN_VALUE;
		while (t < MAX_DISTANCE) {
			if (tx <= ty && tx <= tz) {
				x += sx;
				t = tx;
				tx += dx;
			} else if (ty <= tz) {
				y += sy;
				t = ty;
				ty += dy;
			} else {
				z += sz;
				t = tz;
				tz += dz;
			}
			if (y > level.getMaxY() || zone != null && !zone.contains(x + 0.5, y + 0.5, z + 0.5)) {
				return through;
			}
			if (y < level.getMinY()) {
				return zone == null ? 0 : through;
			}
			if (x >> 4 != cx || z >> 4 != cz) {
				cx = x >> 4;
				cz = z >> 4;
				chunk = level.getChunkSource().getChunkNow(cx, cz);
			}
			if (chunk == null || chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15) < y) {
				return through;
			}
			var section = chunk.getSection(chunk.getSectionIndex(y));
			if (section.hasOnlyAir()) {
				continue;
			}
			BlockState s = section.getBlockState(x & 15, SectionPos.sectionRelative(y), z & 15);
			float a = RadiationTracker.absorption(s, config);
			if (a > 0 && (zone == null || RadiationTracker.isHeavy(s))) {
				through *= 1 - a;
				if (through < OPAQUE) {
					return 0;
				}
			}
		}
		// never came out: deep underground for fallout, still in the middle of it for a zone
		return zone == null ? 0 : through;
	}
}
