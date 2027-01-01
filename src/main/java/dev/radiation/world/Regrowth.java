package dev.radiation.world;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.radiation.RadiationMod;
import dev.radiation.config.RadiationConfig;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the land looked like before radiation withered it. {@link RadiationEcology} notes every block it takes, and once
 * a place is completely free of radiation, it gets its grass, plants and leaves back, a few blocks per chunk and second.
 * Where somebody has built, dug or planted in the meantime, nothing is put back.
 */
final class Regrowth {
	/** Below this (rad/s) a place counts as clean: what Radiation itself treats as gone. */
	private static final float CLEAN = 0.0005f;
	private static final int PER_CHUNK = 32;
	/** How often a plant that cannot stand there (its ground is gone) is tried again before it is given up. */
	private static final int TRIES = 60;
	private static final int QUIET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
	private static final int FILE_VERSION = 1;

	private static final class Entry {
		BlockState before, left;
		int tries;

		Entry(BlockState before, BlockState left) {
			this.before = before;
			this.left = left;
		}
	}

	/** Per dimension: chunk -> position -> what was there and what radiation left. */
	private static final Map<String, Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<Entry>>> LOST = new HashMap<>();
	private static Path path;
	private static boolean dirty;

	private Regrowth() {
	}

	// ------------------------------------------------------------------ remembering

	/** The blocks at and around a place that is about to wither: whatever hangs on them goes too. */
	static Map<BlockPos, BlockState> look(ServerLevel level, BlockPos pos) {
		Map<BlockPos, BlockState> seen = new LinkedHashMap<>();
		seen.put(pos, level.getBlockState(pos));
		for (Direction d : Direction.values()) {
			BlockPos p = pos.relative(d);
			BlockState s = level.getBlockState(p);
			seen.put(p, s);
			for (int i = 0; i < 32 && s.is(Blocks.VINE); i++) {
				p = p.below();
				s = level.getBlockState(p);
				seen.putIfAbsent(p, s);
			}
		}
		seen.put(pos.above(2), level.getBlockState(pos.above(2)));
		seen.put(pos.below(2), level.getBlockState(pos.below(2)));
		return seen;
	}

	/** Notes what has changed since {@link #look}. */
	static void note(ServerLevel level, Map<BlockPos, BlockState> seen) {
		if (!RadiationConfig.get().ecology.regrows) return;
		for (var e : seen.entrySet()) {
			BlockState before = e.getValue(), now = level.getBlockState(e.getKey());
			if (before.getBlock() == now.getBlock() || before.isAir() || before.hasBlockEntity()) continue;
			BlockPos pos = e.getKey();
			Long2ObjectOpenHashMap<Entry> chunk = LOST.computeIfAbsent(RadiationTracker.dimensionId(level), k -> new Long2ObjectOpenHashMap<>())
					.computeIfAbsent(ChunkPos.pack(pos), k -> new Long2ObjectOpenHashMap<>());
			Entry old = chunk.get(pos.asLong());
			if (old != null && old.left.getBlock() == before.getBlock()) {
				old.left = now;      // grass, then dirt, now sand: it was grass
			} else {
				chunk.put(pos.asLong(), new Entry(before, now));
			}
			dirty = true;
		}
	}

	/** Leaves next to withered ones have lost their way to the trunk; they must not rot for that, it comes back. */
	static boolean holdsLeaves(ServerLevel level, BlockPos pos, BlockState s) {
		if (!(s.getBlock() instanceof LeavesBlock) || LOST.isEmpty()) return false;
		var chunks = LOST.get(RadiationTracker.dimensionId(level));
		if (chunks == null || chunks.isEmpty()) return false;
		int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (chunks.containsKey(ChunkPos.pack(cx + dx, cz + dz))) return true;
			}
		}
		return false;
	}

	// ------------------------------------------------------------------ coming back

	static long[] chunks(ServerLevel level) {
		var chunks = LOST.get(RadiationTracker.dimensionId(level));
		return chunks == null ? new long[0] : chunks.keySet().toLongArray();
	}

	static int count() {
		int n = 0;
		for (var chunks : LOST.values()) for (var c : chunks.values()) n += c.size();
		return n;
	}

	/** Ground first, plants upwards, and vines from the top down. */
	private static int order(BlockPos pos, BlockState s) {
		return s.is(Blocks.VINE) ? 100_000 - pos.getY() : pos.getY();
	}

	/** Whether the trunk that natural leaves hung on still stands. */
	private static boolean trunk(ServerLevel level, BlockPos pos, BlockState leaves) {
		if (!leaves.hasProperty(LeavesBlock.DISTANCE) || leaves.getValue(LeavesBlock.PERSISTENT)) return true;
		for (BlockPos p : BlockPos.withinManhattan(pos, 6)) {
			if (!level.hasChunk(p.getX() >> 4, p.getZ() >> 4)) return true;      // cannot tell
			if (level.getBlockState(p).is(BlockTags.LOGS)) return true;
		}
		return false;
	}

	static void regrow(ServerLevel level, long chunk) {
		var chunks = LOST.get(RadiationTracker.dimensionId(level));
		var lost = chunks == null ? null : chunks.get(chunk);
		if (lost == null || !level.hasChunk(ChunkPos.getX(chunk), ChunkPos.getZ(chunk))) return;
		if (lost.isEmpty()) {
			chunks.remove(chunk);      // (a round after the last block, see holdsLeaves: leaves need a moment to find their trunk)
			return;
		}
		List<BlockPos> ready = new ArrayList<>();
		for (long key : lost.keySet().toLongArray()) {
			BlockPos pos = BlockPos.of(key);
			if (RadiationEcology.rateAt(level, pos.above()) < CLEAN) ready.add(pos);
		}
		ready.sort(Comparator.comparingInt(p -> order(p, lost.get(p.asLong()).before)));
		int done = 0;
		for (BlockPos pos : ready) {
			if (done >= PER_CHUNK) break;
			Entry e = lost.get(pos.asLong());
			if (level.getBlockState(pos).getBlock() != e.left.getBlock()) {
				lost.remove(pos.asLong());      // grown over by itself, or somebody's work
				dirty = true;
				continue;
			}
			if (!e.before.canSurvive(level, pos)) {
				if (++e.tries > TRIES) {
					lost.remove(pos.asLong());
					dirty = true;
				}
				continue;
			}
			boolean leaves = e.before.is(BlockTags.LEAVES);
			if (leaves && !trunk(level, pos, e.before)) {
				lost.remove(pos.asLong());      // the tree is gone (felled, blown away): nothing for them to grow on
				dirty = true;
				continue;
			}
			if (leaves && !level.isUnobstructed(e.before, pos, CollisionContext.empty())) continue;      // someone is in there
			level.setBlock(pos, e.before, leaves ? Block.UPDATE_ALL : QUIET);
			if (leaves) level.scheduleTick(pos, e.before.getBlock(), 1);      // it may remember a trunk out of reach: look again
			lost.remove(pos.asLong());
			dirty = true;
			done++;
		}
	}

	// ------------------------------------------------------------------ lifecycle (saved along with the world)

	static void load(MinecraftServer server) {
		LOST.clear();
		dirty = false;
		path = server.getWorldPath(LevelResource.ROOT).resolve("radiation_regrowth.dat");
		if (!Files.exists(path)) return;
		try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new java.util.zip.GZIPInputStream(Files.newInputStream(path))))) {
			int version = in.readInt();
			if (version != FILE_VERSION) {
				RadiationMod.LOGGER.warn("{}: unknown version {}, ignored", path, version);
				return;
			}
			BlockState[] states = new BlockState[in.readInt()];
			for (int i = 0; i < states.length; i++) {
				String s = in.readUTF();
				try {
					states[i] = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, s, false).blockState();
				} catch (CommandSyntaxException e) {
					RadiationMod.LOGGER.warn("Regrowth: {} no longer exists", s);
				}
			}
			for (int d = in.readInt(); d > 0; d--) {
				var chunks = LOST.computeIfAbsent(in.readUTF(), k -> new Long2ObjectOpenHashMap<>());
				for (int n = in.readInt(); n > 0; n--) {
					long pos = in.readLong();
					BlockState before = states[in.readInt()], left = states[in.readInt()];
					if (before != null && left != null) {
						chunks.computeIfAbsent(ChunkPos.pack(BlockPos.of(pos)), k -> new Long2ObjectOpenHashMap<>()).put(pos, new Entry(before, left));
					}
				}
			}
			RadiationMod.LOGGER.info("Regrowth: {} withered blocks remembered", count());
		} catch (Exception e) {
			RadiationMod.LOGGER.error("Could not read {}", path, e);
		}
	}

	static void save() {
		if (path == null || !dirty) return;
		Map<BlockState, Integer> ids = new LinkedHashMap<>();
		for (var chunks : LOST.values()) for (var c : chunks.values()) for (Entry e : c.values()) {
			ids.putIfAbsent(e.before, ids.size());
			ids.putIfAbsent(e.left, ids.size());
		}
		try {
			Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
			try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new java.util.zip.GZIPOutputStream(Files.newOutputStream(tmp))))) {
				out.writeInt(FILE_VERSION);
				out.writeInt(ids.size());
				for (BlockState s : ids.keySet()) out.writeUTF(BlockStateParser.serialize(s));
				out.writeInt(LOST.size());
				for (var d : LOST.entrySet()) {
					out.writeUTF(d.getKey());
					int n = 0;
					for (var c : d.getValue().values()) n += c.size();
					out.writeInt(n);
					for (var c : d.getValue().values()) {
						for (var e : c.long2ObjectEntrySet()) {
							out.writeLong(e.getLongKey());
							out.writeInt(ids.get(e.getValue().before));
							out.writeInt(ids.get(e.getValue().left));
						}
					}
				}
			}
			Files.move(tmp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
			dirty = false;
		} catch (Exception e) {
			RadiationMod.LOGGER.error("Could not write {}", path, e);
		}
	}

	static void unload() {
		save();
		path = null;
		LOST.clear();
	}
}
