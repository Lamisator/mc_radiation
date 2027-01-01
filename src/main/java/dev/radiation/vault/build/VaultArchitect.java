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

import java.util.List;
import java.util.function.Consumer;

/**
 * Turns a {@link VaultPlan} into blocks: the way down, the entrance with its cog door, the gear room, atrium, corridor,
 * rooms, and the wiring. A 100 A cable runs in a duct under the floor along the whole vault; every room has a branch
 * that comes up through the floor into a breaker beside the door, and wall cables from there to the lamps.
 */
final class VaultArchitect {
	private static final String CONDUIT = "wall_passthrough[axis=y,cable=power_cable,clad=true]";
	private static final String MAIN_CABLE = "lv_underground_cable";

	private final Blueprint b;
	private final VaultPlan plan;
	private final HolderLookup.Provider registries;
	/** At the builder block's column, on the vault's floor, looking into the vault: u is z, v is x. */
	private final Frame main;

	private VaultArchitect(HolderLookup.Provider registries, boolean grid, BlockPos builder, Direction forward, VaultPlan plan) {
		this.b = new Blueprint(registries, grid, builder, forward);
		this.plan = plan;
		this.registries = registries;
		this.main = new Frame(builder.below(plan.depth()), forward);
	}

	static Blueprint draw(HolderLookup.Provider registries, boolean grid, BlockPos builder, Direction forward, VaultPlan plan) {
		VaultArchitect a = new VaultArchitect(registries, grid, builder, forward, plan);
		a.entrance();
		a.gearRoom();
		if (plan.has(Room.ATRIUM)) {
			a.atrium();
		}
		a.trunk();
		if (plan.officeUpstairs()) {
			a.officeUpstairs();
		}
		a.corridor();
		a.b.hull();
		return a.b;
	}

	private boolean furnished() {
		return this.plan.furnished();
	}

	// ------------------------------------------------------------------ helpers

	/** Sets fields of a block entity from the data it would save. */
	private Consumer<BlockEntity> data(CompoundTag tag) {
		return be -> {
			CompoundTag all = be.saveWithoutMetadata(this.registries);
			all.merge(tag);
			be.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, this.registries, all));
		};
	}

	private Consumer<BlockEntity> cladding(String block) {
		CompoundTag tag = new CompoundTag();
		tag.put("cladding", NbtUtils.writeBlockState(this.b.state(this.main, "radiation:" + block)));
		return this.data(tag);
	}

	private void sign(Frame f, int u, int y, int v, String facing, Component... lines) {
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

	private void slidingDoor(Frame f, int u, int v) {
		this.b.put(f, u, 0, v, "radiation:vault_sliding_door[facing={in},half=lower]");
		this.b.put(f, u, 1, v, "radiation:vault_sliding_door[facing={in},half=upper]");
	}

	private void cable(Frame f, int u, int y, int v, String facing) {
		this.b.wire(f, u, y, v, "wall_cable[facing=" + facing + "]");
	}

	/** A lamp on Gridworks power, or one that always shines without the mod. */
	private void lamp(Frame f, int u, int y, int v, String facing) {
		if (this.b.grid) {
			this.b.wire(f, u, y, v, "light_panel[facing=" + facing + "]");
		} else {
			this.b.put(f, u, y, v, "radiation:vault_light_panel[facing=" + facing + "]");
		}
	}

	/** A conduit from the floor at the wall a frame starts at, the breaker on top of it, and wall cable up to the ceiling. */
	private void riser(Frame f, int v, int height) {
		this.b.wire(f, 0, -1, v, CONDUIT, Blueprint.GRID, this.cladding("vault_floor"));
		this.b.wire(f, 0, 0, v, CONDUIT, Blueprint.GRID, this.cladding("vault_wall_pipes"));
		this.b.wire(f, 0, 1, v, "breaker[facing={in},setting=1,left=false,right=false,up=true,down=true]", Blueprint.LAST, null);
		for (int y = 2; y < height; y++) {
			this.cable(f, 0, y, v, "{in}");
		}
	}

	/** Ceiling cable from u0 to u1 along a line of the same v. */
	private void along(Frame f, int y, int v, int u0, int u1) {
		for (int u = u0; u <= u1; u++) {
			this.cable(f, u, y, v, "down");
		}
	}

	private void across(Frame f, int y, int u, int v0, int v1) {
		for (int v = Math.min(v0, v1); v <= Math.max(v0, v1); v++) {
			this.cable(f, u, y, v, "down");
		}
	}

	/** The branch under the floor, from the main cable to below (z, x). */
	private void branch(int z, int x) {
		for (int i = 1; i <= Math.abs(x); i++) {
			this.b.wire(this.main, z, -2, i * Integer.signum(x), "power_cable");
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
		for (int i = 0; i < depth; i++) {
			this.b.room(top, 2 + i, -i, -1, 2 + i, 3 - i, 1, Style.TUNNEL);
			for (int x = -1; x <= 1; x++) {
				this.b.put(top, 2 + i, -1 - i, x, "minecraft:light_gray_concrete_stairs[facing={out}]");
			}
			if (i % 5 == 2) {
				this.b.put(top, 2 + i, 2 - i, -1, "radiation:vault_light_panel[facing={r}]");
				this.b.put(top, 2 + i, 2 - i, 1, "radiation:vault_light_panel[facing={l}]");
			}
		}
		if (depth > 0) {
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
		this.b.put(m, zd - 3, 0, 3, "radiation:vault_console[facing={l}]");
		for (int x : new int[]{-4, 4}) {
			this.b.put(m, zd - 1, 4, x, "radiation:vault_alarm_light[facing={out}]");
		}
		this.sign(m, zd - 1, 2, -4, "{out}", Component.translatable("vault.radiation.sign.vault", this.plan.number()));
		// its lamps hang on the vault's wiring; the breaker is on the right
		Frame w = m.to(zd - 4, 0, 4, m.right().getOpposite());
		this.branch(zd - 4, 4);
		this.riser(w, 0, 6);
		this.along(w, 5, 0, 1, 7);
		for (int u : new int[]{2, 6}) {
			this.lamp(w, u, 5, -1, "down");
			this.lamp(w, u, 5, 1, "down");
		}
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
		this.branch(back, 7);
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
		if (!this.plan.has(Room.ATRIUM) && this.plan.sideRooms().isEmpty()) {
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
		int end = this.plan.sideRooms().isEmpty() ? this.plan.officeUpstairs() ? this.plan.corridorWallZ() + 1
				: this.plan.has(Room.ATRIUM) ? this.plan.gearWallZ() + 1 : this.plan.gearWallZ() - 1 : this.plan.endZ() - 1;
		for (int z = this.plan.doorZ() - 4; z <= end; z++) {
			this.b.wire(this.main, z, -2, 0, MAIN_CABLE);
		}
	}

	// ------------------------------------------------------------------ atrium and office

	private void atrium() {
		Frame f = this.main.to(this.plan.gearWallZ() + 1, 0, 0, this.main.in());
		this.b.room(f, 0, 0, -8, 14, 10, 8, Style.PLAIN);
		this.branch(this.plan.gearWallZ() + 1, 6);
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
		if (!this.plan.sideRooms().isEmpty()) {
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
		this.branch(zw + 1, 5);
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
	}

	// ------------------------------------------------------------------ corridor and rooms

	private void corridor() {
		List<Room> side = this.plan.sideRooms();
		if (side.isEmpty()) {
			return;
		}
		int zw = this.plan.corridorWallZ();
		int last = zw + 10 * ((side.size() + 1) / 2) - 1;
		this.b.room(this.main, zw + 1, 0, -1, last, 3, 1, Style.PLAIN);
		if (this.b.grid) {
			for (int z = zw + 1; z <= last; z++) {
				this.b.put(this.main, z, -1, 0, "radiation:vault_grate");
			}
		}
		Frame f = this.main.to(last, 0, 0, this.main.in().getOpposite());
		this.branch(last, -1);
		this.riser(f, 1, 4);
		this.along(f, 3, 1, 1, last - zw - 1);
		for (int u = 2; u <= last - zw - 1; u += 5) {
			if (this.b.grid) {
				this.b.wire(f, u, 3, 0, "light_tube[facing=down,turned=" + (f.in().getAxis() == Direction.Axis.Z) + "]");
			} else {
				this.lamp(f, u, 3, 0, "down");
			}
		}
		int quarters = 0;
		for (int i = 0; i < side.size(); i++) {
			boolean right = i % 2 == 0;
			Room r = side.get(i);
			this.sideRoom(r, zw + 5 + 10 * (i / 2), right, r == Room.QUARTERS && this.plan.quarters() > 1 ? ++quarters : 0);
		}
	}

	private void sideRoom(Room r, int z, boolean right, int number) {
		Frame m = this.main;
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
		this.branch(z + (right ? -2 : 2), right ? 3 : -3);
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
			default -> {
				if (this.furnished()) {
					VaultFurniture.furnish(this.b, f, r);
				}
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
