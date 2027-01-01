package dev.radiation.vault.build;

import dev.radiation.vault.VaultBlocks;
import dev.radiation.vault.VaultDoorBlockEntity;
import dev.radiation.vault.build.Blueprint.Frame;
import dev.radiation.vault.build.Blueprint.Style;
import dev.radiation.vault.build.VaultPlan.Room;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.storage.TagValueInput;

import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/**
 * Turns a {@link VaultPlan} into blocks: the way down, the entrance with its cog door, the gear room, atrium, corridor,
 * rooms, and the wiring. A 100 A cable runs in a duct under the floor along the whole vault; every room has a branch
 * that comes up through the floor into a breaker beside the door, and wall cables from there to the lamps. Further floors
 * lie under the corridor with its rooms, joined by a stairwell at the far end; the reactor ({@link VaultReactor}) is the lowest.
 */
final class VaultArchitect {
	private static final String CONDUIT = "wall_passthrough[axis=y,cable=power_cable,clad=true]";
	/** Distance of the spiral staircase's middle from the builder. */
	private static final int SHAFT = 5;
	static final String MAIN_CABLE = "lv_underground_cable";

	final Blueprint b;
	final VaultPlan plan;
	private final HolderLookup.Provider registries;
	/** At the builder block's column, on the vault's floor, looking into the vault: u is z, v is x. */
	private final Frame main;
	/** Quarters so far, for the numbers on their doors. */
	private int quarters;

	private final ToIntFunction<BlockPos> surface;
	private final @Nullable VaultNetwork network;

	private VaultArchitect(HolderLookup.Provider registries, boolean grid, int maxY, ToIntFunction<BlockPos> surface, BlockPos builder, Direction forward, VaultPlan plan) {
		this.b = new Blueprint(registries, grid, plan.computers(), maxY, builder, forward);
		this.surface = surface;
		this.plan = plan;
		this.registries = registries;
		this.main = new Frame(builder.below(plan.depth()), forward);
		this.network = plan.computers() ? new VaultNetwork(this, surface) : null;
	}

	/** @param surface the first free height above the ground at a position, for what stands outside */
	static Blueprint draw(HolderLookup.Provider registries, boolean grid, int maxY, ToIntFunction<BlockPos> surface, BlockPos builder, Direction forward, VaultPlan plan) {
		VaultArchitect a = new VaultArchitect(registries, grid, maxY, surface, builder, forward, plan);
		a.entrance();
		a.gearRoom();
		if (plan.has(Room.ATRIUM)) {
			a.atrium();
		}
		a.trunk();
		if (plan.officeUpstairs()) {
			a.officeUpstairs();
		}
		for (int floor = 0; floor < plan.usedFloors(); floor++) {
			a.corridor(floor);
		}
		if (plan.stairs()) {
			a.stairwell();
		}
		if (plan.reactor()) {
			VaultReactor reactor = new VaultReactor(a, a.floor(plan.usedFloors()));
			reactor.draw();
			if (a.network != null) {
				a.network.reactor(reactor.frame());
			}
		}
		if (a.network != null) {
			a.network.draw();
		}
		a.b.hull();
		return a.b;
	}

	/** Like {@link #main}, on a floor further down. */
	Frame floor(int n) {
		return new Frame(this.main.at(0, -VaultPlan.PITCH * n, 0), this.main.in());
	}

	boolean furnished() {
		return this.plan.furnished();
	}

	// ------------------------------------------------------------------ helpers

	/** Sets fields of a block entity from the data it would save. */
	Consumer<BlockEntity> data(CompoundTag tag) {
		return be -> {
			CompoundTag all = be.saveWithoutMetadata(this.registries);
			all.merge(tag);
			be.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, this.registries, all));
		};
	}

	Consumer<BlockEntity> cladding(String block) {
		CompoundTag tag = new CompoundTag();
		tag.put("cladding", NbtUtils.writeBlockState(this.b.state(this.main, "radiation:" + block)));
		return this.data(tag);
	}

	void sign(Frame f, int u, int y, int v, String facing, Component... lines) {
		this.b.put(f, u, y, v, "minecraft:birch_wall_sign[facing=" + facing + "]", be -> {
			if (be instanceof SignBlockEntity sign) {
				sign.updateText(t -> {
					var m = t.asMutable();
					for (int i = 0; i < lines.length; i++) {
						m.setLine(i + 1, lines[i]);
					}
					return m.setColor(DyeColor.BLACK).asImmutable();
				}, SignTextSlot.FRONT);
				sign.setWaxed(true);
			}
		});
	}

	void slidingDoor(Frame f, int u, int v) {
		this.b.put(f, u, 0, v, "radiation:vault_sliding_door[facing={in},half=lower]");
		this.b.put(f, u, 1, v, "radiation:vault_sliding_door[facing={in},half=upper]");
	}

	private void cable(Frame f, int u, int y, int v, String facing) {
		this.b.wire(f, u, y, v, "wall_cable[facing=" + facing + "]");
	}

	/** A lamp on the vault's grid. Only without Gridworks, when there is no grid at all, is it one that always shines. */
	void lamp(Frame f, int u, int y, int v, String facing) {
		if (this.b.grid) {
			this.b.wire(f, u, y, v, "light_panel[facing=" + facing + "]");
		} else {
			this.b.put(f, u, y, v, "radiation:vault_light_panel[facing=" + facing + "]");
		}
	}

	/** A conduit from the floor at the wall a frame starts at, the breaker on top of it, and wall cable up to the ceiling. */
	void riser(Frame f, int v, int height) {
		this.b.wire(f, 0, -1, v, CONDUIT, Blueprint.GRID, this.cladding("vault_floor"));
		this.b.wire(f, 0, 0, v, CONDUIT, Blueprint.GRID, this.cladding("vault_wall_pipes"));
		this.b.wire(f, 0, 1, v, "breaker[facing={in},setting=1,left=false,right=false,up=true,down=true]", Blueprint.LAST, null);
		for (int y = 2; y < height; y++) {
			this.cable(f, 0, y, v, "{in}");
		}
	}

	/** A cable along u through a wall, which looks like the wall. It is there before the wall cables that hold on to it. */
	private void through(Frame f, int u, int y, int v) {
		this.b.wire(f, u, y, v, CONDUIT.replace("axis=y", "axis={ux}"), Blueprint.FITTING, this.cladding("vault_wall"));
	}

	/** Ceiling cable from u0 to u1 along a line of the same v. */
	void along(Frame f, int y, int v, int u0, int u1) {
		for (int u = u0; u <= u1; u++) {
			this.cable(f, u, y, v, "down");
		}
	}

	void across(Frame f, int y, int u, int v0, int v1) {
		for (int v = Math.min(v0, v1); v <= Math.max(v0, v1); v++) {
			this.cable(f, u, y, v, "down");
		}
	}

	/** The branch under the floor, from the main cable to below (z, x). */
	void branch(Frame m, int z, int x) {
		for (int i = 1; i <= Math.abs(x); i++) {
			this.b.wire(m, z, -2, i * Integer.signum(x), "power_cable");
		}
	}

	// ------------------------------------------------------------------ the way in

	private void entrance() {
		Frame m = this.main;
		int depth = this.plan.depth();
		Frame top = new Frame(this.b.builder, m.in());
		for (int x = -2; x <= 2; x++) {
			for (int z = 0; z <= 1; z++) {
				for (int y = 0; y <= 3; y++) {
					this.b.open(top.at(z, y, x));
				}
				this.b.solid(top.at(z, -1, x), z == 1 ? VaultBlocks.VAULT_HAZARD : VaultBlocks.VAULT_FLOOR);
			}
		}
		if (this.plan.spiral()) {
			this.spiral(top);
			this.elevator(m, top);
		} else if (depth > 0) {
			this.tunnel(top);
			this.b.room(m, 2 + depth, 0, -1, 2 + depth, 3, 1, Style.TUNNEL);
		}

		// antechamber, then the wall with the door
		int zf = this.plan.frontZ();
		int zd = this.plan.doorZ();
		this.b.room(m, zf, 0, -1, zf, 2, 1, Style.PLAIN);
		this.b.room(m, zf + 1, 0, -4, zd - 1, 5, 4, Style.PLAIN);
		for (int x = -3; x <= 3; x++) {
			this.b.solid(m.at(zd - 1, -1, x), VaultBlocks.VAULT_HAZARD);
		}
		// this wall is only as thick as the door: all of it is door frame, or radiation would come in beside it
		for (int x = -5; x <= 5; x++) {
			for (int y = -3; y <= 7; y++) {
				boolean opening = Math.abs(x) <= 2 && y >= 0 && y <= 4 && !(Math.abs(x) == 2 && (y == 0 || y == 4));
				if (opening) {
					this.b.room(m, zd, y, x, zd, y, x, Style.PLAIN);
				} else {
					this.b.solid(m.at(zd, y, x), VaultBlocks.VAULT_DOOR_FRAME);
				}
			}
		}
		this.b.last(m, zd, 2, 0, "radiation:vault_door[facing={out}]", be -> {
			if (be instanceof VaultDoorBlockEntity door) {
				door.configure(this.plan.number(), false);
			}
		});
		if (depth > 0) {
			this.entranceCables(m, top);
		}
		this.b.put(m, zd - 3, 0, 3, "radiation:vault_console[facing={l}]");
		for (int x : new int[]{-4, 4}) {
			this.b.put(m, zd - 1, 4, x, "radiation:vault_alarm_light[facing={out}]");
		}
		this.sign(m, zd - 1, 2, -4, "{out}", Component.translatable("vault.radiation.sign.vault", this.plan.number()));
		// its lamps hang on the vault's wiring; the breaker is on the right
		Frame w = m.to(zd - 4, 0, 4, m.right().getOpposite());
		this.branch(m, zd - 4, 4);
		this.riser(w, 0, 6);
		this.along(w, 5, 0, 1, 7);
		for (int u : new int[]{2, 6}) {
			this.lamp(w, u, 5, -1, "down");
			this.lamp(w, u, 5, 1, "down");
		}
	}

	/**
	 * Two cables from the vault's main cable up to the surface, in the concrete behind the walls of the way down: a lamp
	 * connects to a cable right behind the block it is mounted on.
	 */
	private void entranceCables(Frame m, Frame top) {
		int from = this.plan.doorZ() - 4;
		int depth = this.plan.depth();
		int side = this.plan.spiral() ? 5 : 3;
		int z = this.plan.spiral() ? SHAFT : 2 + depth;
		for (int s : new int[]{-1, 1}) {
			for (int x = 1; x <= side; x++) {
				this.b.wire(m, from, -2, s * x, "power_cable");
			}
			for (int i = from - 1; i >= z; i--) {
				this.b.wire(m, i, -2, s * side, "power_cable");
			}
			if (this.plan.spiral()) {
				for (int y = -1; y <= depth - 2; y++) {
					this.b.wire(m, z, y, s * side, "power_cable");
				}
			} else {
				for (int y = -1; y <= 2; y++) {
					this.b.wire(m, z, y, s * side, "power_cable");
				}
				// along the slope, as far as the topmost lamp
				for (int i = depth - 1; i >= 2; i--) {
					this.b.wire(top, 2 + i, 1 - i, s * side, "power_cable");
					this.b.wire(top, 2 + i, 2 - i, s * side, "power_cable");
				}
			}
		}
	}

	/** Straight stairs, one step per block. */
	private void tunnel(Frame top) {
		for (int i = 0; i < this.plan.depth(); i++) {
			this.b.room(top, 2 + i, -i, -1, 2 + i, 3 - i, 1, Style.TUNNEL);
			for (int x = -1; x <= 1; x++) {
				this.b.put(top, 2 + i, -1 - i, x, "minecraft:light_gray_concrete_stairs[facing={out}]");
			}
			if (i % 5 == 2) {
				this.lamp(top, 2 + i, 2 - i, -1, "{r}");
				this.lamp(top, 2 + i, 2 - i, 1, "{l}");
			}
		}
	}

	/**
	 * A round shaft, seven across, with a staircase of half steps along its wall, two wide. Its middle, three by three, is
	 * open from top to bottom, over a puddle: who is in a hurry jumps. The stairs start at the near side, turn to the right
	 * and arrive at the far side, where the way to the vault door goes on; so they make whole turns and a half.
	 */
	private void spiral(Frame top) {
		int depth = this.plan.depth();
		int middle = SHAFT;
		double landing = Math.toRadians(50);
		int turns = 1;
		while (depth * 2 * Math.PI / ((turns + 0.5) * 2 * Math.PI - 2 * landing) > 6.5) {
			turns++;
		}
		double total = (turns + 0.5) * 2 * Math.PI;
		this.b.behind = true;
		Set<BlockPos> steps = new HashSet<>();
		for (int x = -3; x <= 3; x++) {
			for (int dz = -3; dz <= 3; dz++) {
				if (Math.abs(x) == 3 && Math.abs(dz) == 3) {
					continue;
				}
				this.b.room(top, middle + dz, -depth, x, middle + dz, 3, x, Style.TUNNEL);
				if (Math.abs(x) < 2 && Math.abs(dz) < 2) {
					this.b.put(top, middle + dz, -depth - 1, x, "minecraft:water");
					continue;
				}
				double angle = Math.atan2(x, -dz);
				for (int k = 0; k <= turns; k++) {
					double a = angle + k * 2 * Math.PI;
					if (a < -landing || a > total - landing) {
						continue;
					}
					// half blocks down from the top
					int down = (int) Math.ceil(Math.max(0, a - landing) / (total - 2 * landing) * 2 * depth);
					if (down < 2 * depth) {
						int y = -down / 2 - 1;
						this.b.put(top, middle + dz, y, x, "minecraft:light_gray_concrete_slab[type=" + (down % 2 == 0 ? "top" : "bottom") + "]");
						steps.add(top.at(middle + dz, y, x));
					}
				}
			}
		}
		// the landing ends here, over the first turn
		this.b.put(top, middle - 2, 0, -2, "minecraft:iron_bars");
		// lamps right and left, where the cables run, two for every half turn: one over the steps and one halfway to the next
		for (int half = 0; (half + 0.5) * Math.PI < total - landing; half++) {
			int x = half % 2 == 0 ? 3 : -3;
			int at = (int) Math.ceil(-((half + 0.5) * Math.PI - landing) / (total - 2 * landing) * depth);
			for (int y : new int[]{at + 2, at - 2}) {
				if (y <= -2 && y > -depth && !steps.contains(top.at(middle, y, x))) {
					this.lamp(top, middle, y, x, x > 0 ? "{l}" : "{r}");
				}
			}
		}
	}

	/**
	 * The elevator, in a shaft on the right of the staircase: from beside the builder down to a lobby next to the chamber
	 * before the door. Its machine is part of the floor and hangs on the main cable, like the lamps in the shaft.
	 */
	private void elevator(Frame m, Frame top) {
		int depth = this.plan.depth();
		// the way from the stairs to the door, on the surface
		for (int x = 3; x <= 9; x++) {
			for (int z = 0; z <= 1; z++) {
				for (int y = 0; y <= 3; y++) {
					this.b.open(top.at(z, y, x));
				}
				this.b.solid(top.at(z, -1, x), z == 1 ? VaultBlocks.VAULT_HAZARD : VaultBlocks.VAULT_FLOOR);
			}
		}
		this.b.room(top, 3, -depth, 7, 5, 3, 9, Style.TUNNEL);
		this.b.room(m, 7, 0, 7, 11, 2, 9, Style.PLAIN);
		this.b.room(m, 10, 0, 5, 11, 1, 6, Style.PLAIN);
		for (Frame f : new Frame[]{top, m}) {
			int z = f == top ? 2 : 6;
			this.b.room(f, z, 0, 7, z, 1, 9, Style.PLAIN);
			for (int x = 7; x <= 9; x++) {
				this.b.put(f, z, 0, x, "radiation:vault_elevator_door[facing={in},half=lower]");
				this.b.put(f, z, 1, x, "radiation:vault_elevator_door[facing={in},half=upper]");
			}
		}
		this.b.last(m, 4, -1, 8, "radiation:vault_elevator[facing={in}]", null);
		for (int x = 6; x <= 8; x++) {
			this.b.wire(m, SHAFT, -2, x, "power_cable");
		}
		this.b.wire(m, 4, -2, 8, "power_cable");
		// lamps on the left wall: the staircase's cable runs right behind it
		for (int y = 3; y <= depth - 2; y += 6) {
			this.lamp(m, SHAFT, y, 7, "{r}");
		}
		for (int y = -1; y <= 1; y++) {
			this.b.wire(m, 8, y, 5, "power_cable");
		}
		this.lamp(m, 8, 1, 7, "{r}");
		this.sign(m, 12, 1, 4, "{l}", Component.translatable("vault.radiation.sign.elevator"));
	}

	private void gearRoom() {
		Frame m = this.main;
		int zd = this.plan.doorZ();
		int back = this.plan.gearWallZ() - 1;
		this.b.room(m, zd + 1, 0, -8, back, 6, 8, Style.TECHNICAL);
		for (int x = -3; x <= 3; x++) {
			this.b.solid(m.at(zd + 1, -1, x), VaultBlocks.VAULT_HAZARD);
		}
		Frame f = m.to(back, 0, 0, m.in().getOpposite());
		this.branch(m, back, 7);
		this.riser(f, -7, 7);
		this.along(f, 6, -7, 1, 5);
		this.across(f, 6, 1, -6, 7);
		this.along(f, 6, 7, 2, 5);
		for (int v : new int[]{-4, 0, 4}) {
			this.lamp(f, 0, 6, v, "down");
		}
		for (int u : new int[]{3, 5}) {
			this.lamp(f, u, 6, -6, "down");
			this.lamp(f, u, 6, 6, "down");
		}
		this.b.put(f, 1, 0, 3, "radiation:vault_console[facing={out}]");
		for (int v : new int[]{-3, 3}) {
			this.b.put(f, 0, 4, v, "radiation:vault_alarm_light[facing={in}]");
		}
		if (this.furnished()) {
			for (int v : new int[]{5, 6, 7}) {
				this.b.put(f, 0, 0, v, "minecraft:barrel[facing=up]");
			}
			this.b.put(f, 0, 1, 7, "minecraft:barrel[facing={in}]");
		}
		if (!this.plan.has(Room.ATRIUM) && !this.plan.corridor()) {
			return;
		}
		this.wallDoors(this.plan.gearWallZ());
	}

	/** Three sliding doors side by side; they open together. */
	private void wallDoors(int z) {
		this.b.room(this.main, z, 0, -1, z, 1, 1, Style.PLAIN);
		for (int x = -1; x <= 1; x++) {
			this.slidingDoor(this.main, z, x);
		}
	}

	private void trunk() {
		int zw = this.plan.corridorWallZ();
		int ze = this.plan.corridorEndZ();
		int end = this.plan.corridor() ? ze - 1 : this.plan.officeUpstairs() ? zw + 1 : this.plan.has(Room.ATRIUM) ? this.plan.gearWallZ() + 1 : this.plan.gearWallZ() - 1;
		for (int z = this.plan.doorZ() - 4; z <= end; z++) {
			this.b.wire(this.main, z, -2, 0, MAIN_CABLE);
		}
		// down to the other floors, in the concrete before their corridors begin
		int levels = this.plan.levels();
		for (int y = -3; y >= -2 - VaultPlan.PITCH * (levels - 1); y--) {
			this.b.wire(this.main, zw - 1, y, 0, MAIN_CABLE);
		}
		for (int floor = 1; floor < levels; floor++) {
			for (int z = zw; z <= end; z++) {
				this.b.wire(this.floor(floor), z, -2, 0, MAIN_CABLE);
			}
		}
	}

	/**
	 * Two flights of four steps between one floor and the next, side by side, with a landing halfway: down on the right,
	 * back on the left. It starts behind the corridors. Its lamps hang on the vault's wiring.
	 */
	private void stairwell() {
		int ze = this.plan.corridorEndZ();
		int levels = this.plan.levels();
		for (int floor = 0; floor < levels; floor++) {
			Frame m = this.floor(floor);
			this.b.room(m, ze, 0, 0, ze, 1, 1, Style.PLAIN);
			this.slidingDoor(m, ze, 0);
			this.slidingDoor(m, ze, 1);
			this.b.room(m, ze + 1, 0, -2, ze + 2, 3, 2, Style.PLAIN);
			this.lamp(m, ze + 1, 3, 0, "down");
			// the floor's ceiling cable comes through the wall
			int from = floor == this.plan.usedFloors() ? -2 : -1;
			this.through(m, ze, 3, from);
			for (int x = from; x <= -1; x++) {
				this.cable(m, ze + 1, 3, x, "{in}");
			}
			this.sign(m, ze + 1, 1, -1, "{in}", floor == this.plan.usedFloors() ? Component.translatable(Room.REACTOR.key())
					: Component.translatable("vault.radiation.sign.floor", floor + 1));
			if (floor == levels - 1) {
				break;
			}
			for (int i = 0; i < 4; i++) {
				this.b.room(m, ze + 3 + i, -i, 1, ze + 3 + i, 3 - i, 2, Style.PLAIN);
				this.b.room(m, ze + 6 - i, -4 - i, -2, ze + 6 - i, -1 - i, -1, Style.PLAIN);
				for (int x = 1; x <= 2; x++) {
					this.b.put(m, ze + 3 + i, -1 - i, x, "minecraft:light_gray_concrete_stairs[facing={out}]");
					this.b.put(m, ze + 6 - i, -5 - i, -x, "minecraft:light_gray_concrete_stairs[facing={in}]");
				}
			}
			this.b.room(m, ze + 7, -4, -2, ze + 8, -1, 2, Style.PLAIN);
			// the landing's: under the floor, then in the wall between the flights
			for (int z = ze; z <= ze + 3; z++) {
				this.b.wire(m, z, -2, 0, "power_cable");
			}
			for (int z = ze + 4; z <= ze + 6; z++) {
				this.through(m, z, -2, 0);
			}
			this.cable(m, ze + 7, -2, 0, "{in}");
			this.lamp(m, ze + 7, -1, 0, "down");
		}
	}

	// ------------------------------------------------------------------ atrium and office

	private void atrium() {
		Frame f = this.main.to(this.plan.gearWallZ() + 1, 0, 0, this.main.in());
		this.b.room(f, 0, 0, -8, 14, 10, 8, Style.PLAIN);
		this.branch(this.main, this.plan.gearWallZ() + 1, 6);
		this.riser(f, 6, 11);
		// ceiling
		this.along(f, 10, 6, 1, 12);
		this.across(f, 10, 1, 5, -6);
		this.along(f, 10, -6, 2, 12);
		this.along(f, 10, 0, 2, 12);
		for (int u : new int[]{3, 7, 11}) {
			for (int v : new int[]{-5, -1, 1, 5}) {
				this.lamp(f, u, 10, v, "down");
			}
		}
		this.lamp(f, 2, 10, -7, "down");      // for the corner beside the stairs
		// right-hand wall, and from it under the gallery
		this.cable(f, 0, 4, 7, "{in}");
		this.cable(f, 0, 4, 8, "{in}");
		for (int u = 1; u <= 13; u++) {
			this.cable(f, u, 4, 8, "{l}");
		}
		for (int u : new int[]{3, 7, 11}) {
			this.lamp(f, u, 3, 8, "{l}");
		}
		boolean gallery = this.plan.officeUpstairs();
		if (gallery) {
			this.across(f, 4, 13, 7, -6);
			for (int v : new int[]{-5, 0, 5}) {
				this.lamp(f, 12, 4, v, "down");
			}
			for (int v = -8; v <= 8; v++) {
				for (int u = 12; u <= 14; u++) {
					this.b.solid(f.at(u, 5, v), u == 12 ? VaultBlocks.VAULT_HAZARD : VaultBlocks.VAULT_FLOOR);
				}
				if (v > -7) {
					this.b.put(f, 12, 6, v, "minecraft:iron_bars");
				}
			}
			for (int i = 0; i < 6; i++) {
				for (int v = -8; v <= -7; v++) {
					this.b.put(f, 6 + i, i, v, "minecraft:light_gray_concrete_stairs[facing={in}]");
					for (int y = 0; y < i; y++) {
						this.b.solid(f.at(6 + i, y, v), VaultBlocks.VAULT_WALL);
					}
				}
			}
		}
		if (this.plan.corridor()) {
			this.b.room(this.main, this.plan.corridorWallZ(), 0, -1, this.plan.corridorWallZ(), 2, 1, Style.PLAIN);
		}
		if (this.furnished()) {
			VaultFurniture.atrium(this.b, f);
		}
	}

	private void officeUpstairs() {
		int zw = this.plan.corridorWallZ();
		Frame f = this.main.to(zw + 1, 6, 0, this.main.in());
		// the conduit comes up through a corner of the first room on the right
		this.branch(this.main, zw + 1, 5);
		for (int y = -7; y <= -2; y++) {
			this.b.wire(f, 0, y, 5, CONDUIT, Blueprint.GRID, this.cladding(y == -7 ? "vault_floor" : y == -2 ? "vault_wall" : "vault_wall_pipes"));
		}
		this.b.room(f, 0, 0, -5, 7, 3, 5, Style.PLAIN);
		this.riser(f, 5, 4);
		this.along(f, 3, 5, 1, 5);
		for (int u : new int[]{2, 5}) {
			this.across(f, 3, u, 4, -4);
			this.lamp(f, u + 1, 3, 3, "down");
			this.lamp(f, u + 1, 3, -3, "down");
		}
		// door and window to the gallery
		this.b.room(f, -1, 0, -4, -1, 1, -4, Style.PLAIN);
		this.slidingDoor(f, -1, -4);
		for (int v = -2; v <= 3; v++) {
			for (int y = 1; y <= 2; y++) {
				this.b.put(f, -1, y, v, "minecraft:glass");
			}
		}
		this.sign(f, -2, 1, -3, "{out}", Component.translatable(Room.OVERSEER.key()));
		if (this.furnished()) {
			VaultFurniture.overseer(this.b, f, 5);
		}
		this.destructConsole(f);
	}

	/** On the overseer's desk, if there is a reactor to ruin: the console that does it. */
	private void destructConsole(Frame office) {
		if (this.plan.reactor()) {
			CompoundTag tag = new CompoundTag();
			tag.putLong("reactor", VaultReactor.controller(this.plan, this.floor(this.plan.usedFloors())).asLong());
			this.b.put(office, 3, this.furnished() ? 1 : 0, 2, "radiation:reactor_destruct_console[facing={in}]", this.data(tag));
		}
	}

	// ------------------------------------------------------------------ corridor and rooms

	private void corridor(int floor) {
		if (!this.plan.corridor()) {
			return;
		}
		Frame m = this.floor(floor);
		List<Room> side = this.plan.sideRooms(floor);
		int zw = this.plan.corridorWallZ();
		int last = this.plan.corridorEndZ() - 1;
		this.b.room(m, zw + 1, 0, -1, last, 3, 1, Style.PLAIN);
		if (this.b.grid) {
			for (int z = zw + 1; z <= last; z++) {
				this.b.put(m, z, -1, 0, "radiation:vault_grate");
			}
		}
		Frame f = m.to(last, 0, 0, m.in().getOpposite());
		this.branch(m, last, -1);
		this.riser(f, 1, 4);
		this.along(f, 3, 1, 1, last - zw - 1);
		for (int u = 2; u <= last - zw - 1; u += 5) {
			if (this.b.grid) {
				this.b.wire(f, u, 3, 0, "light_tube[facing=down,turned=" + (f.in().getAxis() == Direction.Axis.Z) + "]");
			} else {
				this.lamp(f, u, 3, 0, "down");
			}
		}
		for (int i = 0; i < side.size(); i++) {
			boolean right = i % 2 == 0;
			Room r = side.get(i);
			this.sideRoom(m, r, zw + 5 + 10 * (i / 2), right, r == Room.QUARTERS && this.plan.quarters() > 1 ? ++this.quarters : 0);
		}
	}

	private void sideRoom(Frame m, Room r, int z, boolean right, int number) {
		Frame f = m.to(z, 0, right ? 3 : -3, right ? m.right() : m.right().getOpposite());
		this.b.room(f, 0, 0, -4, 8, 3, 4, r == Room.POWER || r == Room.WATER || r == Room.WORKSHOP ? Style.TECHNICAL : Style.PLAIN);
		this.b.room(f, -1, 0, 0, -1, 1, 0, Style.PLAIN);
		this.slidingDoor(f, -1, 0);
		Component name = Component.translatable(r.key());
		if (number > 0) {
			this.sign(f, -2, 1, 1, "{out}", name, Component.literal(String.valueOf(number)));
		} else {
			this.sign(f, -2, 1, 1, "{out}", name);
		}
		// light: the breaker beside the door works as the room's main switch
		this.branch(m, z + (right ? -2 : 2), right ? 3 : -3);
		this.riser(f, 2, 4);
		this.along(f, 3, 2, 1, 6);
		for (int u : new int[]{2, 6}) {
			this.across(f, 3, u, 1, -2);
			this.lamp(f, u, 3, 3, "down");
			this.lamp(f, u, 3, -3, "down");
		}
		switch (r) {
			case POWER -> this.powerRoom(f, z, right);
			case WATER -> this.waterPlant(f);
			case HYDROPONICS -> VaultFurniture.hydroponics(this.b, f);
			case STUDIO -> new VaultStudio(this, f, this.surface).draw(m, z, right);
			default -> {
				if (this.furnished()) {
					VaultFurniture.furnish(this.b, f, r);
				}
				if (r == Room.OVERSEER) {
					this.destructConsole(f);
				}
			}
		}
		if (this.network != null) {
			if (r == Room.STUDIO) {
				this.network.studio(m, f);
			} else {
				this.network.sideRoom(m, f, r);
			}
		}
	}

	/** Wall cable from behind the room's breaker to the top of a device at the wall, one or two blocks to the right of it. */
	private void device(Frame f, int v, int top) {
		for (int i = 3; i <= v; i++) {
			this.cable(f, 0, 2, i, "{in}");
		}
		for (int y = 1; y > top; y--) {
			this.cable(f, 0, y, v, "{in}");
		}
	}

	/**
	 * Two lava generators over sealed pools, a battery storage for the peaks, and a fuel generator behind an open breaker
	 * for emergencies, all on a bus at head height that goes through a meter and the main breaker into the floor.
	 */
	private void powerRoom(Frame f, int z, boolean right) {
		for (int v : new int[]{-2, 2}) {
			for (int du = -1; du <= 1; du++) {
				for (int dv = -1; dv <= 1; dv++) {
					this.b.put(f, 6 + du, -2, v + dv, "minecraft:lava");
					this.b.put(f, 6 + du, -1, v + dv, "radiation:vault_grate");
				}
			}
			this.b.wire(f, 6, -1, v, "lava_generator[facing={out}]");
			this.b.wire(f, 6, 0, v, MAIN_CABLE);
			this.b.wire(f, 6, 1, v, MAIN_CABLE);
		}
		for (int v = -2; v <= 4; v++) {
			this.b.wire(f, 6, 2, v, MAIN_CABLE);
		}
		for (int u = 0; u <= 5; u++) {
			this.b.wire(f, u, 2, -2, MAIN_CABLE);
		}
		CompoundTag meter = new CompoundTag();
		meter.putString("name", "Vault " + this.plan.number());
		this.b.wire(f, 0, 1, -2, "electricity_meter[facing={in},left=false,right=false,up=true,down=true]", Blueprint.LAST, this.data(meter));
		this.b.wire(f, 0, 0, -2, "breaker[facing={in},setting=5,left=false,right=false,up=true,down=true]", Blueprint.LAST, null);
		this.b.wire(f, 0, -1, -2, "wall_passthrough[axis=y,cable=lv_underground_cable,clad=true]", Blueprint.GRID, this.cladding("vault_hazard_stripes"));
		for (int u = -2; u <= 0; u++) {
			this.b.wire(f, u, -2, -2, MAIN_CABLE);
		}
		if (this.b.grid) {
			CompoundTag charge = new CompoundTag();
			charge.putDouble("stored_wh", 107_500);
			for (int u : new int[]{3, 4}) {
				this.b.put(f, u, 0, -2, "radiation:vault_hazard_stripes");
				this.b.wire(f, u, 1, -2, "grid_storage[facing={r}]", Blueprint.GRID, this.data(charge));
			}
			this.b.wire(f, 6, 1, 4, "breaker[facing={out},setting=3,open=true,left=false,right=false,up=true,down=true]", Blueprint.LAST, null);
			this.b.wire(f, 6, 0, 4, "generator[facing={out}]", Blueprint.GRID, VaultFurniture.items("minecraft:coal_block", 64));
			this.b.put(f, 0, 0, 4, "radiation:vault_wall_pipes");
			this.b.wire(f, 0, 1, 4, "control_display[facing={in}]");
			this.device(f, 4, 1);
		}
		if (this.furnished()) {
			this.b.put(f, 8, 0, 0, "minecraft:barrel[facing=up]", VaultFurniture.items("minecraft:coal_block", 64, "minecraft:lava_bucket", 1));
			this.b.put(f, 0, 0, -4, "minecraft:barrel[facing=up]");
		}
	}

	/** The purifier pumps from the basin in the floor. */
	private void waterPlant(Frame f) {
		for (int u = 0; u <= 7; u++) {
			for (int v = 3; v <= 4; v++) {
				this.b.put(f, u, -1, v, "minecraft:water");
			}
		}
		for (int u = 4; u <= 7; u++) {
			for (int v = -3; v <= 2; v++) {
				this.b.put(f, u, -1, v, "minecraft:water");
			}
		}
		this.device(f, 3, 0);
		this.b.put(f, 0, 0, 3, "radiation:water_purifier[facing={in}]");
		if (this.furnished()) {
			this.b.put(f, 0, 0, -2, "minecraft:barrel[facing=up]", VaultFurniture.items("radiation:plastic_bottle", 16));
			this.b.put(f, 0, 0, -3, "minecraft:barrel[facing=up]", VaultFurniture.items("radiation:purified_water", 16));
			this.b.put(f, 0, 0, -4, "minecraft:water_cauldron[level=3]");
		}
	}
}
