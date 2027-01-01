package dev.radiation.vault.build;

import dev.radiation.vault.build.Blueprint.Frame;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

import java.util.function.ToIntFunction;

/**
 * The broadcasting studio: three stacks at the far wall, each with its own line to its own mast on the surface. On the
 * left 160 to 6 m with 1 kW, in the middle 2 m and 70 cm with 250 W, on the right an FM broadcast station.
 */
final class VaultStudio {
	private static final String COAX = "hamradio:hardline_lmr400";
	private static final int WALL = 8;

	private final VaultArchitect a;
	private final Blueprint b;
	private final Frame f;
	private final ToIntFunction<BlockPos> surface;

	VaultStudio(VaultArchitect a, Frame f, ToIntFunction<BlockPos> surface) {
		this.a = a;
		this.b = a.b;
		this.f = f;
		this.surface = surface;
	}

	private void ham(int u, int y, int v, String spec, CompoundTag data) {
		this.b.put(this.f, u, y, v, "hamradio:" + spec, data == null ? null : this.a.data(data));
	}

	/** @param m the floor's frame, z where the room's middle is, x0 the side it lies on: for the supply under the floor */
	void draw(Frame m, int z, boolean right) {
		String call = "V" + this.a.plan.number();
		CompoundTag rig = new CompoundTag();
		rig.putString("stationCall", call);
		CompoundTag power = new CompoundTag();
		power.putInt("power", 250);
		CompoundTag station = new CompoundTag();
		station.putString("stationName", "VAULT " + this.a.plan.number() + " RADIO");
		station.put("settings", power);

		for (int v = -4; v <= 4; v++) {
			this.b.put(this.f, WALL, 0, v, "radiation:vault_wall_pipes");
		}
		// shortwave: transceiver, amplifier, tuner
		this.ham(WALL, 1, -3, "hf_transceiver[facing={out}]", rig);
		this.ham(WALL, 2, -3, "hf_amplifier[facing={out}]", null);
		this.ham(WALL, 3, -3, "antenna_tuner[facing={out}]", null);
		// VHF and UHF: transceiver, amplifier, meter
		this.ham(WALL, 1, 0, "vu_transceiver[facing={out}]", rig);
		this.ham(WALL, 2, 0, "vu_amplifier[facing={out}]", null);
		this.ham(WALL, 3, 0, "swr_meter[facing={out}]", null);
		// broadcasting: studio, meter
		this.ham(WALL, 1, 3, "fm_studio[facing={out}]", station);
		this.ham(WALL, 2, 3, "swr_meter[facing={out}]", null);
		this.line(WALL, 3, 3);
		this.antenna(-3, -7, 9, "efhw[band=" + EFHW_80M + ",rotation=0]");
		this.antenna(0, 0, 6, "collinear");
		this.antenna(3, 7, 8, "discone");
		this.supply(m, z, right);
		if (this.a.furnished()) {
			this.furniture();
		}
	}

	/** An end-fed wire cut for 80 m, which also works on 40, 20, 15 and 10 m (the index of 80 m among Ham Radio's bands). */
	static final int EFHW_80M = 1;

	private void line(int u, int y, int v) {
		this.b.wired(this.f, u, y, v, COAX, Blueprint.GRID, null);
	}

	/**
	 * Through the ceiling, a few blocks away from the room and only then up: nothing that comes down the shaft finds the
	 * room at its end.
	 */
	private void antenna(int v, int to, int mast, String antenna) {
		this.b.wired(this.f, WALL, 4, v, "hamradio:wall_feedthrough", Blueprint.GRID, null);
		int shaft = WALL + 3;
		for (int u = WALL; u <= shaft; u++) {
			this.line(u, 5, v);
		}
		for (int i = Math.min(v, to); i <= Math.max(v, to); i++) {
			this.line(shaft, 5, i);
		}
		int floor = this.f.origin().getY();
		int ground = Math.max(this.surface.applyAsInt(this.f.at(shaft, 0, to)), floor + 8) - floor;
		for (int y = 6; y < ground; y++) {
			this.line(shaft, y, to);
			if (y >= ground - 3) {
				this.b.expose(this.f.at(shaft, y, to));
			}
		}
		int top = Math.min(ground + mast, this.b.maxY - 1 - floor);
		for (int y = ground; y <= top; y++) {
			this.b.wired(this.f, shaft, y, to, "hamradio:" + (y == top ? antenna : "antenna_mast"), Blueprint.GRID, null);
			this.b.expose(this.f.at(shaft, y, to));
		}
	}

	/** Its own heavy cable with a breaker for each side, and two power supplies for the transceivers' 13.8 V. */
	private void supply(Frame m, int z, boolean right) {
		int side = right ? 1 : -1;
		for (int i = 1; i <= 3 + WALL - 1; i++) {
			this.b.wire(m, z, -2, side * i, VaultArchitect.MAIN_CABLE);
		}
		for (int v = -2; v <= 2; v++) {
			this.b.wire(this.f, WALL - 1, -2, v, VaultArchitect.MAIN_CABLE);
		}
		for (int v : new int[]{-2, 2}) {
			this.b.wire(this.f, WALL, -2, v, VaultArchitect.MAIN_CABLE);
			this.b.wire(this.f, WALL, -1, v, "wall_passthrough[axis=y,cable=lv_underground_cable,clad=true]", Blueprint.GRID, this.a.cladding("vault_floor"));
			this.b.wire(this.f, WALL, 0, v, "breaker[facing={out},setting=2,left=false,right=false,up=true,down=true]", Blueprint.LAST, null);
			this.b.wire(this.f, WALL, 1, v, "power_cable");
		}
		this.b.wire(this.f, WALL, 2, -2, "power_cable");
		this.b.wire(this.f, WALL, 2, -1, "power_cable");
		this.b.wire(this.f, WALL, 1, -1, "power_supply[facing={r}]");
		// the other one stands at the left wall, and feeds the shortwave transceiver and its tuner
		this.a.across(this.f, 3, 4, 1, -4);
		for (int y = 2; y >= 1; y--) {
			this.b.wire(this.f, 4, y, -4, "wall_cable[facing={r}]");
		}
		this.b.wire(this.f, 5, 1, -4, "wall_cable[facing={r}]");
		this.b.wire(this.f, 6, 1, -4, "wall_cable[facing={r}]");
		if (this.b.grid) {
			this.b.put(this.f, 7, 0, -4, "radiation:vault_wall_pipes");
		}
		this.b.wire(this.f, 7, 1, -4, "power_supply[facing={in}]");
		for (int y = 1; y <= 3; y++) {
			this.b.wire(this.f, WALL, y, -4, "dc_cable");
		}
	}

	private void furniture() {
		// the announcer's desk, in the middle of a carpet; the terminal stands at its right end
		for (int v = 1; v <= 2; v++) {
			this.b.put(this.f, 4, 0, v, "minecraft:smooth_quartz_stairs[facing={in},half=top]");
		}
		this.b.put(this.f, 4, 1, 2, "minecraft:lightning_rod[facing=up]");
		this.b.put(this.f, 5, 0, 1, "minecraft:dark_oak_stairs[facing={in}]");
		this.b.put(this.f, 6, 0, -1, "minecraft:dark_oak_stairs[facing={out}]");
		this.b.put(this.f, 1, 0, 4, "minecraft:jukebox");
		this.b.put(this.f, 2, 0, 4, "minecraft:note_block");
		for (int y = 0; y <= 1; y++) {
			for (int u = 1; u <= 3; u++) {
				this.b.put(this.f, u, y, -4, "minecraft:chiseled_bookshelf[facing={r}]");
			}
		}
		for (int u = 2; u <= 6; u++) {
			for (int v = -2; v <= 0; v++) {
				if (u != 6 || v != -1) {
					this.b.put(this.f, u, 0, v, "minecraft:red_carpet");
				}
			}
		}
	}
}
