package dev.radiation.vault.build;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.radiation.RadiationMod;
import dev.radiation.registry.ModRegistry;
import dev.radiation.vault.VaultBlocks;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Every block of a vault to be built, in world coordinates. Rooms are dug out and filled first; {@link #hull} then lines
 * them with vault panels and wraps everything in two layers of heavy concrete.
 */
final class Blueprint {
	// the order in which blocks are placed
	static final int SOLID = 0;
	static final int AIR = 1;
	static final int FITTING = 2;
	static final int GRID = 3;
	static final int LAST = 4;
	/** Computers, once everything they look at is there. */
	static final int START = 5;
	/** Layers of heavy concrete around the panels: each lets 3 % of the radiation through. */
	static final int HULL_LAYERS = 2;

	/** A block to place; {@code after} fills in its block entity. */
	record Cell(BlockState state, int stage, @Nullable Consumer<BlockEntity> after) {
	}

	/** How the walls of a room look, from the floor up (the top row goes on). */
	enum Style {
		PLAIN(VaultBlocks.VAULT_WALL, VaultBlocks.VAULT_WALL_STRIPE, VaultBlocks.VAULT_WALL),
		TECHNICAL(VaultBlocks.VAULT_WALL, VaultBlocks.VAULT_WALL_STRIPE, VaultBlocks.VAULT_WALL_PIPES, VaultBlocks.VAULT_WALL),
		TUNNEL(VaultBlocks.VAULT_WALL);

		final Block[] rows;

		Style(Block... rows) {
			this.rows = rows;
		}
	}

	private record Volume(int floorY, Style style) {
	}

	/**
	 * A corner of the vault with its own directions: u runs away from the wall it starts at ({@code in}), v to the right.
	 */
	record Frame(BlockPos origin, Direction in) {
		Direction right() {
			return this.in.getClockWise();
		}

		BlockPos at(int u, int y, int v) {
			return this.origin.relative(this.in, u).relative(this.right(), v).above(y);
		}

		Frame to(int u, int y, int v, Direction in) {
			return new Frame(this.at(u, y, v), in);
		}
	}

	final Map<BlockPos, Cell> cells = new LinkedHashMap<>();
	private final Map<BlockPos, Volume> volumes = new HashMap<>();
	private final Set<BlockPos> open = new HashSet<>();
	private final Map<String, BlockState> parsed = new HashMap<>();
	private final HolderLookup<Block> lookup;
	/** Blocks that do not exist here (another game or Gridworks version); they are left out. */
	final List<String> unknown = new ArrayList<>();
	/** Whether Gridworks is there for the wiring. */
	final boolean grid;
	/** Whether ComputerCraft is there and wanted. */
	final boolean computers;
	/** The first height above the world. */
	final int maxY;
	final BlockPos builder;
	private final Direction forward;
	/** Whether the shaft of a spiral staircase starts right at the builder: under the ground its hull reaches behind it. */
	boolean behind;

	Blueprint(HolderLookup.Provider registries, boolean grid, boolean computers, int maxY, BlockPos builder, Direction forward) {
		this.lookup = registries.lookupOrThrow(Registries.BLOCK);
		this.grid = grid;
		this.computers = computers;
		this.maxY = maxY;
		this.builder = builder;
		this.forward = forward;
	}

	// ------------------------------------------------------------------ blocks

	/** A block state from its text form; {in}, {out}, {l}, {r} are directions, {ax} and {ux} the axes across and along. */
	@Nullable BlockState state(Frame f, String spec) {
		String s = spec;
		if (s.indexOf('{') >= 0) {
			s = s.replace("{in}", f.in.getSerializedName()).replace("{out}", f.in.getOpposite().getSerializedName())
					.replace("{l}", f.right().getOpposite().getSerializedName()).replace("{r}", f.right().getSerializedName())
					.replace("{ax}", f.right().getAxis().getSerializedName()).replace("{ux}", f.in.getAxis().getSerializedName());
		}
		return this.parsed.computeIfAbsent(s, k -> {
			try {
				return BlockStateParser.parseForBlock(this.lookup, k, false).blockState();
			} catch (CommandSyntaxException e) {
				RadiationMod.LOGGER.warn("Vault builder: {} is not available here ({})", k, e.getMessage());
				this.unknown.add(k);
				return Blocks.AIR.defaultBlockState();
			}
		});
	}

	private void set(BlockPos p, BlockState s, int stage, @Nullable Consumer<BlockEntity> after) {
		if (p.equals(this.builder)) {
			return;
		}
		Cell old = this.cells.get(p);
		if (old != null && old.stage >= GRID && stage < GRID) {
			return;      // the wiring comes first
		}
		if (old != null && old.stage >= GRID && mod(old.state) != mod(s)) {
			this.unknown.add(s + " replaces " + old.state);
			RadiationMod.LOGGER.warn("Vault builder: {} replaces {} at {}", s, old.state, p.toShortString());
		}
		this.cells.put(p.immutable(), new Cell(s, stage, after));
	}

	/** Wires of different mods must not cut each other. */
	private static String mod(BlockState s) {
		return BuiltInRegistries.BLOCK.getKey(s.getBlock()).getNamespace().intern();
	}

	void solid(BlockPos p, Block b) {
		this.set(p, b.defaultBlockState(), SOLID, null);
	}

	/** Furniture, fixtures, fluids. */
	void put(Frame f, int u, int y, int v, String spec) {
		this.put(f, u, y, v, spec, null);
	}

	void put(Frame f, int u, int y, int v, String spec, @Nullable Consumer<BlockEntity> after) {
		BlockState s = this.state(f, spec);
		if (!s.isAir()) {
			this.set(f.at(u, y, v), s, FITTING, after);
		}
	}

	void last(Frame f, int u, int y, int v, String spec, @Nullable Consumer<BlockEntity> after) {
		this.set(f.at(u, y, v), this.state(f, spec), LAST, after);
	}

	/** A block of Gridworks; nothing happens without the mod. */
	void wire(Frame f, int u, int y, int v, String spec) {
		this.wire(f, u, y, v, spec, GRID, null);
	}

	void wire(Frame f, int u, int y, int v, String spec, int stage, @Nullable Consumer<BlockEntity> after) {
		if (this.grid) {
			BlockState s = this.state(f, "gridworks:" + spec);
			if (!s.isAir()) {
				this.set(f.at(u, y, v), s, stage, after);
			}
		}
	}

	/** Something of another mod that belongs to the wiring. */
	void wired(Frame f, int u, int y, int v, String spec, int stage, @Nullable Consumer<BlockEntity> after) {
		BlockState s = this.state(f, spec);
		if (!s.isAir()) {
			this.set(f.at(u, y, v), s, stage, after);
		}
	}

	/** Network cable. */
	void net(Frame f, int u, int y, int v) {
		Cell old = this.cells.get(f.at(u, y, v));
		if (this.computers && (old == null || old.stage < GRID || mod(old.state) != "computercraft")) {
			this.wired(f, u, y, v, "computercraft:cable[cable=true]", GRID, null);
		}
	}

	/** A modem as large as a block, which also leads on to other modems and cables; {@code peripherals}: it connects what it touches. */
	void modem(Frame f, int u, int y, int v, boolean peripherals) {
		if (this.computers) {
			this.wired(f, u, y, v, "computercraft:wired_modem_full[peripheral=" + peripherals + "]", LAST, null);
		}
	}

	// ------------------------------------------------------------------ space

	/** Nothing is walled in around this cell: it is at the surface. */
	void expose(BlockPos p) {
		this.open.add(p);
	}

	/** Empties a box that gets panels all around. */
	void room(Frame f, int u0, int y0, int v0, int u1, int y1, int v1, Style style) {
		Volume volume = new Volume(f.origin.getY() + y0, style);
		for (int u = u0; u <= u1; u++) {
			for (int v = v0; v <= v1; v++) {
				for (int y = y0; y <= y1; y++) {
					BlockPos p = f.at(u, y, v);
					this.volumes.putIfAbsent(p, volume);
					if (!this.cells.containsKey(p)) {
						this.set(p, Blocks.AIR.defaultBlockState(), AIR, null);
					}
				}
			}
		}
	}

	/** Empties a cell that stays open to the outside. */
	void open(BlockPos p) {
		this.open.add(p);
		this.set(p, Blocks.AIR.defaultBlockState(), AIR, null);
	}

	boolean isInside(BlockPos p) {
		return this.volumes.containsKey(p);
	}

	/** Lines every room with panels and wraps all of it in heavy concrete. */
	void hull() {
		Map<BlockPos, Block> panels = new LinkedHashMap<>();
		// panels straight next to a room know what they are: floor, ceiling or a row of the wall
		this.volumes.forEach((p, volume) -> {
			for (Direction d : Direction.values()) {
				BlockPos q = p.relative(d);
				if (this.cells.containsKey(q)) {
					continue;
				}
				if (d == Direction.DOWN) {
					panels.put(q, VaultBlocks.VAULT_FLOOR);
				} else {
					Block[] rows = volume.style.rows;
					panels.putIfAbsent(q, d == Direction.UP ? VaultBlocks.VAULT_WALL : rows[Math.min(rows.length - 1, Math.max(0, p.getY() - volume.floorY))]);
				}
			}
		});
		for (BlockPos p : this.volumes.keySet()) {
			around(p, q -> {
				if (!this.cells.containsKey(q)) {
					panels.putIfAbsent(q, VaultBlocks.VAULT_WALL);
				}
			});
		}
		panels.forEach((p, b) -> {
			if (this.inFront(p)) {
				this.solid(p, b);
			}
		});
		for (int layer = 0; layer < HULL_LAYERS; layer++) {
			for (BlockPos p : List.copyOf(this.cells.keySet())) {
				if (!this.volumes.containsKey(p) && !this.open.contains(p)) {
					around(p, q -> {
						if (!this.cells.containsKey(q) && this.inFront(q)) {
							this.solid(q, ModRegistry.HEAVY_CONCRETE);
						}
					});
				}
			}
		}
	}

	/** Whether a position lies beyond the builder block: nothing is walled in beside or behind it, above the ground. */
	private boolean inFront(BlockPos p) {
		Vec3i d = p.subtract(this.builder);
		if (this.behind && d.getY() <= -3) {
			return true;
		}
		return d.getX() * this.forward.getStepX() + d.getZ() * this.forward.getStepZ() >= 1;
	}

	private static void around(BlockPos p, Consumer<BlockPos> action) {
		for (int x = -1; x <= 1; x++) {
			for (int y = -1; y <= 1; y++) {
				for (int z = -1; z <= 1; z++) {
					if (x != 0 || y != 0 || z != 0) {
						action.accept(p.offset(x, y, z));
					}
				}
			}
		}
	}
}
