package dev.radiation.vault.build;

import dev.radiation.RadiationMod;
import dev.radiation.computer.Computers;
import dev.radiation.network.VaultBuilderStatePayload;
import dev.radiation.vault.VaultBuilderBlock;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Builds vaults and takes them away again, a few milliseconds per tick. What stood there before is written to a file in
 * the world folder first, so that a vault can be undone even after a restart.
 */
public final class VaultConstruction {
	private static final long BUDGET_NANOS = 15_000_000;
	/** No updates, no drops, and containers keep quiet about what is in them. */
	private static final int SILENT = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS;
	private static final int LOUD = Block.UPDATE_ALL | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS;
	private static final List<Job> JOBS = new ArrayList<>();
	/** Fittings that did not hold at the end of the last job, for the tests. */
	public static int lastDropped;
	public static int lastUnknown;

	private VaultConstruction() {
	}

	public static boolean allowed(ServerPlayer player) {
		return player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
	}

	private static boolean gridworks() {
		return FabricLoader.getInstance().isModLoaded("gridworks");
	}

	/** The reactor needs the grid as well, which Fission depends on anyway. */
	private static boolean fission() {
		return gridworks() && FabricLoader.getInstance().isModLoaded("fission");
	}

	private static boolean hamradio() {
		return FabricLoader.getInstance().isModLoaded("hamradio");
	}

	/** Without what this game has no blocks for. */
	private static VaultPlan possible(VaultPlan plan) {
		VaultPlan p = fission() ? plan : plan.without(VaultPlan.Room.REACTOR);
		p = hamradio() ? p : p.without(VaultPlan.Room.STUDIO);
		return p.withComputers(p.computers() && Computers.available());
	}

	private static Path file(ServerLevel level, BlockPos builder) {
		String dim = level.dimension().identifier().toString().replaceAll("[^a-z0-9_.-]", "_");
		return level.getServer().getWorldPath(LevelResource.ROOT).resolve("radiation").resolve("vaults")
				.resolve(dim + "_" + builder.getX() + "_" + builder.getY() + "_" + builder.getZ() + ".nbt");
	}

	private static @Nullable Job job(ServerLevel level, BlockPos builder) {
		for (Job j : JOBS) {
			if (j.level == level && j.builder.equals(builder)) {
				return j;
			}
		}
		return null;
	}

	/** Blocks between the builder and the bottom of the world. */
	private static int room(ServerLevel level, BlockPos builder) {
		return builder.getY() - level.getMinY();
	}

	/** The first free height above the ground; loads the chunk, whose height would otherwise read as the bottom of the world. */
	private static int surface(ServerLevel level, BlockPos p) {
		level.getChunk(p);
		return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX(), p.getZ());
	}

	/** At this level inside a mountain or a mine, else deep enough to be covered; on two floors if they fit. */
	private static VaultPlan suggested(ServerLevel level, BlockPos builder, Direction forward) {
		BlockPos p = builder.relative(forward, 24);
		int surface = surface(level, p);
		// the network cable takes one layer more: right above bedrock there is none
		VaultPlan one = VaultPlan.standard(0).withComputers(Computers.available());
		one = one.maxDepth(room(level, builder)) < 0 ? one.withComputers(false) : one;
		VaultPlan two = new VaultPlan(one.number(), 0, 2, false, one.quarters(), one.furnished(), one.computers(), one.rooms());
		boolean covered = surface >= builder.getY() + 10;
		VaultPlan plan = two.maxDepth(room(level, builder)) >= (covered ? 0 : 16) ? two : one;
		int max = plan.maxDepth(room(level, builder));
		int depth = covered || max < 14 ? 0 : Math.min(16, max);
		return new VaultPlan(plan.number(), depth, plan.floors(), false, plan.quarters(), plan.furnished(), plan.computers(), plan.rooms());
	}

	// ------------------------------------------------------------------ the menu

	public static void openMenu(ServerPlayer player, ServerLevel level, BlockPos builder) {
		send(player, level, builder, suggested(level, builder, VaultBuilderBlock.forward(level.getBlockState(builder))), 0);
	}

	private static void send(ServerPlayer player, ServerLevel level, BlockPos builder, VaultPlan plan, int inTheWay) {
		ServerPlayNetworking.send(player, new VaultBuilderStatePayload(builder, plan, room(level, builder), gridworks(), fission(), hamradio(), Computers.available(), Files.exists(file(level, builder)), inTheWay));
	}

	/** Starts building or undoing, on request from the menu. */
	public static void request(ServerPlayer player, BlockPos builder, VaultPlan wanted, boolean undo, boolean force) {
		VaultPlan plan = possible(wanted);
		ServerLevel level = player.level();
		if (!allowed(player) || player.blockPosition().distSqr(builder) > 64 || !(level.getBlockState(builder).getBlock() instanceof VaultBuilderBlock)) {
			return;
		}
		if (job(level, builder) != null) {
			tell(player, "busy", ChatFormatting.YELLOW);
			return;
		}
		Path file = file(level, builder);
		if (undo) {
			if (!Files.exists(file)) {
				return;
			}
			try {
				JOBS.add(new Undo(level, builder, player, file, NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap())));
			} catch (IOException | RuntimeException e) {
				RadiationMod.LOGGER.error("Could not read {}", file, e);
				tell(player, "undo_failed", ChatFormatting.RED);
			}
			return;
		}
		if (Files.exists(file)) {
			tell(player, "built_already", ChatFormatting.RED);
			return;
		}
		if (plan.depth() > plan.maxDepth(room(level, builder)) || builder.getY() - plan.depth() + plan.height() > level.getMaxY()) {
			tell(player, "no_room", ChatFormatting.RED);
			return;
		}
		JOBS.add(new Build(level, builder, player, file, plan, force));
	}

	private static void tell(ServerPlayer player, String key, ChatFormatting color, Object... args) {
		player.sendOverlayMessage(Component.translatable("vault.radiation.builder." + key, args).withStyle(color));
	}

	// ------------------------------------------------------------------ running

	public static boolean idle() {
		return JOBS.isEmpty();
	}

	public static void tick(MinecraftServer server) {
		if (JOBS.isEmpty()) {
			return;
		}
		Job j = JOBS.getFirst();
		if (run(j, System.nanoTime() + BUDGET_NANOS)) {
			JOBS.remove(j);
		}
	}

	/** Finishes what has been started, so that no half-built vault is left behind. */
	public static void finish(MinecraftServer server) {
		for (Job j : List.copyOf(JOBS)) {
			run(j, Long.MAX_VALUE);
		}
		JOBS.clear();
	}

	private static boolean run(Job j, long until) {
		try {
			while (!j.step()) {
				if (System.nanoTime() >= until) {
					j.progress();
					return false;
				}
			}
		} catch (RuntimeException | IOException e) {
			RadiationMod.LOGGER.error("Vault job at {} failed", j.builder, e);
			ServerPlayer p = j.player();
			if (p != null) {
				tell(p, "failed", ChatFormatting.RED);
			}
		}
		return true;
	}

	private abstract static class Job {
		final ServerLevel level;
		final BlockPos builder;
		final UUID playerId;
		final Path file;
		int index;

		Job(ServerLevel level, BlockPos builder, ServerPlayer player, Path file) {
			this.level = level;
			this.builder = builder.immutable();
			this.playerId = player.getUUID();
			this.file = file;
		}

		@Nullable ServerPlayer player() {
			return this.level.getServer().getPlayerList().getPlayer(this.playerId);
		}

		/** Does a little; true when all is done. */
		abstract boolean step() throws IOException;

		abstract void progress();

		void bar(String key, int percent) {
			ServerPlayer p = this.player();
			if (p != null) {
				tell(p, key, ChatFormatting.YELLOW, percent);
			}
		}

		/** Nobody is to be walled in: whoever stands where blocks will change goes back to the builder block. */
		void clearPlayers(java.util.Collection<BlockPos> cells) {
			for (ServerPlayer p : List.copyOf(this.level.players())) {
				if (cells.contains(p.blockPosition()) || cells.contains(p.blockPosition().above())) {
					BlockPos t = this.builder.above();
					p.teleportTo(t.getX() + 0.5, t.getY(), t.getZ() + 0.5);
				}
			}
		}
	}

	private static final java.util.function.Predicate<BlockState> MODEM = s -> BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString().equals("computercraft:wired_modem_full");

	private record Placement(BlockPos pos, Blueprint.Cell cell) {
		/** Modems as large as a block stand in for walls and floors, so they come right after those: other things hang on them. */
		int order() {
			return 2 * (MODEM.test(this.cell.state()) ? Blueprint.AIR : this.cell.stage()) + (MODEM.test(this.cell.state()) ? 1 : 0);
		}
	}

	/** Empties a cell before anything around it is fitted, so that nothing that stood there falls off. */
	private static final Blueprint.Cell CLEAR = new Blueprint.Cell(Blocks.AIR.defaultBlockState(), Blueprint.AIR, null);

	private static final class Build extends Job {
		private final VaultPlan plan;
		private final boolean force;
		private final Blueprint blueprint;
		private final List<Placement> order = new ArrayList<>();
		private final Snapshot before = new Snapshot();
		private int phase;
		private int inTheWay;
		private int dropped;

		Build(ServerLevel level, BlockPos builder, ServerPlayer player, Path file, VaultPlan plan, boolean force) {
			super(level, builder, player, file);
			this.plan = plan;
			this.force = force;
			this.blueprint = VaultArchitect.draw(level.registryAccess(), gridworks(), level.getMaxY() + 1,
					p -> surface(level, p), builder, VaultBuilderBlock.forward(level.getBlockState(builder)), plan);
			this.blueprint.cells.forEach((p, c) -> {
				this.order.add(new Placement(p, c));
				if (c.stage() >= Blueprint.FITTING) {
					this.order.add(new Placement(p, CLEAR));
				}
			});
			this.order.sort(Comparator.comparingInt(Placement::order));
		}

		@Override
		boolean step() throws IOException {
			if (this.index >= this.order.size()) {
				this.index = 0;
				this.phase++;
				if (this.phase == 1) {
					ServerPlayer p = this.player();
					if (this.inTheWay > 0 && !this.force) {
						if (p != null) {
							send(p, this.level, this.builder, this.plan, this.inTheWay);
						}
						return true;
					}
					this.before.save(this.file);
					this.clearPlayers(this.blueprint.cells.keySet());
				} else if (this.phase == 4) {
					lastDropped = this.dropped;
					lastUnknown = this.blueprint.unknown.size();
					RadiationMod.LOGGER.info("Built vault {} at {} in {}: {} blocks", this.plan.number(), this.builder.toShortString(),
							this.level.dimension().identifier(), this.blueprint.cells.size());
					this.level.playSound(null, this.builder, dev.radiation.vault.VaultBlocks.VAULT_CONSOLE_BEEP, net.minecraft.sounds.SoundSource.BLOCKS, 1, 1);
					ServerPlayer p = this.player();
					if (p != null) {
						tell(p, "done", ChatFormatting.GREEN, this.plan.number());
					}
					return true;
				}
			}
			Placement p = this.order.get(this.index++);
			switch (this.phase) {
				case 0 -> {
					if (p.cell != CLEAR && this.before.add(this.level, p.pos)) {
						this.inTheWay++;
					}
				}
				case 1 -> this.place(p);
				default -> this.join(p);
			}
			return false;
		}

		private void place(Placement p) {
			int flags = p.cell.stage() >= Blueprint.GRID ? LOUD : SILENT;
			if (p.cell.stage() < Blueprint.FITTING && this.level.getBlockState(p.pos) == p.cell.state() && !p.cell.state().hasBlockEntity()) {
				return;
			}
			if (p.cell.state().getBlock() == this.level.getBlockState(p.pos).getBlock() && p.cell.state().hasBlockEntity()) {
				this.level.setBlock(p.pos, Blocks.AIR.defaultBlockState(), SILENT);      // not the old one's contents
			}
			this.level.setBlock(p.pos, p.cell.state(), flags);
			if (p.cell.after() != null) {
				BlockEntity be = this.level.getBlockEntity(p.pos);
				if (be != null) {
					p.cell.after().accept(be);
					be.setChanged();
					BlockState s = this.level.getBlockState(p.pos);
					this.level.sendBlockUpdated(p.pos, s, s, Block.UPDATE_CLIENTS);
				}
			}
		}

		/** Lets panes, cables and the like see their neighbours, now that all are there (twice: some answer each other). */
		private void join(Placement p) {
			if (p.cell.stage() < Blueprint.FITTING) {
				return;
			}
			BlockState s = this.level.getBlockState(p.pos);
			if (MODEM.test(s) && MODEM.test(p.cell.state())) {
				// it gave up looking for peripherals while none of them was there
				s = withPeripherals(s, p.cell.state());
				this.level.setBlock(p.pos, s, LOUD);
			}
			if (s.isAir() || s.getBlock() instanceof net.minecraft.world.level.block.CropBlock) {
				return;      // crops would ask for light, and the lamps only come on now
			}
			BlockState n = Block.updateFromNeighbourShapes(s, this.level, p.pos);
			if (n != s) {
				if (n.isAir()) {
					this.dropped++;
					RadiationMod.LOGGER.warn("Vault builder: {} at {} has nothing to hold on to", s, p.pos.toShortString());
				}
				this.level.setBlock(p.pos, n, LOUD);
			}
		}

		private static BlockState withPeripherals(BlockState now, BlockState wanted) {
			for (var property : now.getProperties()) {
				if (property.getName().equals("peripheral") && property instanceof net.minecraft.world.level.block.state.properties.BooleanProperty b) {
					return now.setValue(b, wanted.getValue(b));
				}
			}
			return now;
		}

		@Override
		void progress() {
			this.bar("building", (int) (100L * (this.phase * (long) this.order.size() + this.index) / (4L * this.order.size())));
		}
	}

	private static final class Undo extends Job {
		private final Snapshot before = new Snapshot();
		private int phase;
		private boolean shutDown;

		Undo(ServerLevel level, BlockPos builder, ServerPlayer player, Path file, CompoundTag tag) {
			super(level, builder, player, file);
			this.before.load(level, tag);
			this.clearPlayers(new java.util.HashSet<>(this.before.positions));
		}

		@Override
		boolean step() throws IOException {
			if (!this.shutDown) {
				// a reactor that loses its control rods one by one would run away: its controller goes first, and all at
				// once; so do water and lava, before there is a gap to run through
				this.shutDown = true;
				for (BlockPos p : this.before.positions) {
					BlockState s = this.level.getBlockState(p);
					if (s.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock) {
						this.level.setBlock(p, Blocks.AIR.defaultBlockState(), SILENT);
					} else if (BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString().equals("fission:reactor_controller")) {
						this.level.setBlock(p, Blocks.AIR.defaultBlockState(), LOUD);
					}
				}
				// wall cable comes before the walls it holds on to
				for (BlockPos p : this.before.positions) {
					if (BuiltInRegistries.BLOCK.getKey(this.level.getBlockState(p).getBlock()).toString().equals("gridworks:wall_cable")) {
						this.level.setBlock(p, Blocks.AIR.defaultBlockState(), LOUD);
					}
				}
			}
			if (this.index >= this.before.positions.size()) {
				this.index = 0;
				if (++this.phase == 2) {
					Files.deleteIfExists(this.file);
					ServerPlayer p = this.player();
					if (p != null) {
						tell(p, "undone", ChatFormatting.GREEN);
					}
					return true;
				}
			}
			int i = this.index++;
			BlockPos p = this.before.positions.get(i);
			if (this.phase == 0) {
				// machines and cables leave properly, so that the grid knows
				BlockState s = this.level.getBlockState(p);
				String mod = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getNamespace();
				if (!mod.equals("minecraft") && !mod.equals(RadiationMod.MOD_ID) && !MODEM.test(s)) {      // wall cable hangs on modems
					this.level.setBlock(p, Blocks.AIR.defaultBlockState(), LOUD);
				}
			} else {
				this.before.restore(this.level, i);
			}
			return false;
		}

		@Override
		void progress() {
			this.bar("undoing", (int) (100L * (this.phase * (long) this.before.positions.size() + this.index) / (2L * this.before.positions.size())));
		}
	}

	/** Blocks as they were. */
	private static final class Snapshot {
		final List<BlockPos> positions = new ArrayList<>();
		private final List<BlockState> states = new ArrayList<>();
		private final Map<BlockPos, CompoundTag> entities = new HashMap<>();

		/** Remembers a block; true if it is a chest, a machine or the like. */
		boolean add(ServerLevel level, BlockPos p) {
			BlockState s = level.getBlockState(p);
			this.positions.add(p);
			this.states.add(s);
			BlockEntity be = level.getBlockEntity(p);
			if (be != null) {
				this.entities.put(p, be.saveWithFullMetadata(level.registryAccess()));
			}
			return be != null;
		}

		void restore(ServerLevel level, int i) {
			BlockPos p = this.positions.get(i);
			BlockState s = this.states.get(i);
			if (level.getBlockState(p) != s) {
				// sand and water would start to move, were they told that they have just been placed; cables have to know
				boolean vanilla = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getNamespace().equals("minecraft");
				level.setBlock(p, s, vanilla ? SILENT | Block.UPDATE_SKIP_ON_PLACE : SILENT);
			}
			CompoundTag tag = this.entities.get(p);
			if (tag != null) {
				BlockEntity be = BlockEntity.loadStatic(p, s, tag, level.registryAccess());
				if (be != null) {
					level.setBlockEntity(be);
					level.sendBlockUpdated(p, s, s, Block.UPDATE_CLIENTS);
				}
			}
		}

		void save(Path file) throws IOException {
			Map<BlockState, Integer> palette = new HashMap<>();
			ListTag names = new ListTag();
			int[] ids = new int[this.states.size()];
			long[] at = new long[this.states.size()];
			for (int i = 0; i < ids.length; i++) {
				BlockState s = this.states.get(i);
				Integer id = palette.get(s);
				if (id == null) {
					id = palette.size();
					palette.put(s, id);
					names.add(NbtUtils.writeBlockState(s));
				}
				ids[i] = id;
				at[i] = this.positions.get(i).asLong();
			}
			ListTag entities = new ListTag();
			this.entities.values().forEach(entities::add);
			CompoundTag tag = NbtUtils.addCurrentDataVersion(new CompoundTag());
			tag.put("palette", names);
			tag.putIntArray("states", ids);
			tag.putLongArray("positions", at);
			tag.put("entities", entities);
			Files.createDirectories(file.getParent());
			Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
			NbtIo.writeCompressed(tag, tmp);
			Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		}

		void load(Level level, CompoundTag tag) {
			var blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK);
			List<BlockState> palette = new ArrayList<>();
			ListTag names = tag.getListOrEmpty("palette");
			for (int i = 0; i < names.size(); i++) {
				palette.add(NbtUtils.readBlockState(blocks, names.getCompoundOrEmpty(i)));
			}
			long[] at = tag.getLongArray("positions").orElseThrow();
			int[] ids = tag.getIntArray("states").orElseThrow();
			for (int i = 0; i < at.length; i++) {
				this.positions.add(BlockPos.of(at[i]));
				this.states.add(palette.get(ids[i]));
			}
			ListTag entities = tag.getListOrEmpty("entities");
			for (int i = 0; i < entities.size(); i++) {
				CompoundTag e = entities.getCompoundOrEmpty(i);
				this.entities.put(new BlockPos(e.getIntOr("x", 0), e.getIntOr("y", 0), e.getIntOr("z", 0)), e);
			}
		}
	}
}
