package dev.radiation.vault.build;

import dev.radiation.registry.ModRegistry;
import dev.radiation.vault.build.Blueprint.Frame;
import dev.radiation.vault.build.Blueprint.Style;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.function.Consumer;

/**
 * The reactor level, with the blocks of Fission: a control room behind the stairwell, the machine hall behind that, and
 * beside the hall the core, sunk halfway into the ground inside three layers of heavy concrete.
 *
 * <p>The core is 5×5×6: four columns of four fuel channels around one column of control rods, in graphite; 16 MW nominal.
 * It is subcritical with the rods in (k = 0.91), and with them out still critical when its fuel is 70 % burnt. It is
 * delivered filled, hot and running in AUTO at 5 MW, a little more than its turbine needs to keep spinning with the pump
 * and the batteries on it.
 *
 * <p>Power, by three diodes that never let it run in a circle: the turbine feeds its own pump first, and only what is left
 * charges the reserve batteries (1). The reserve starts the pump when the turbine stands still (2). And the reserve helps
 * the vault out, but only with what its lava generators and its own batteries cannot cover (3).
 *
 * <p>Here u runs from the stairwell back under the vault, and v to the right of that.
 */
final class VaultReactor {
	private static final String TUBE = "fission:fuel_transfer_tube";
	private static final String WATER_PIPE = "fission:water_pipe";
	private static final String STEAM_PIPE = "fission:steam_pipe";
	private static final String CELL = "fission:final_repository";
	private static final String MV_CABLE = "mv_cable";
	private static final String FUEL = "fission:leu_fuel_rod";
	/** The middle of the core; its fuel lies at y -3 to 0. */
	private static final int CU = 13;
	private static final int CV = 6;

	private final VaultArchitect a;
	private final Blueprint b;
	/** The level's floor, z and x as everywhere in the vault. */
	private final Frame m;
	private final Frame r;
	private final CompoundTag link = new CompoundTag();

	VaultReactor(VaultArchitect a, Frame m) {
		this.a = a;
		this.b = a.b;
		this.m = m;
		this.r = frame(a.plan, m);
		this.link.putLong("reactor", controller(a.plan, m).asLong());
	}

	private static Frame frame(VaultPlan plan, Frame m) {
		return m.to(plan.corridorEndZ() - 1, 0, 0, m.in().getOpposite());
	}

	/** Where the reactor controller goes, with the frame of the reactor's floor. */
	static net.minecraft.core.BlockPos controller(VaultPlan plan, Frame m) {
		return frame(plan, m).at(CU - 2, -4, CV - 3);
	}

	/** Its directions: u back from the stairwell, v to the left of the vault's. */
	Frame frame() {
		return this.r;
	}

	void draw() {
		this.b.room(this.r, 0, 0, -4, 6, 3, 4, Style.TECHNICAL);
		this.b.room(this.r, 7, 0, -2, 7, 1, -2, Style.PLAIN);
		this.b.room(this.r, 8, 0, -8, 17, 3, -1, Style.TECHNICAL);
		this.a.slidingDoor(this.r, 7, -2);
		this.core();
		this.fuel();
		this.steam();
		this.power();
		this.light();
		this.controlRoom();
	}

	private void core() {
		for (int u = CU - 3; u <= CU + 3; u++) {
			for (int v = 1; v <= CV + 3; v++) {
				for (int y = -5; y <= 2; y++) {
					this.b.solid(this.r.at(u, y, v), ModRegistry.HEAVY_CONCRETE);
				}
			}
		}
		CompoundTag rod = new CompoundTag();
		rod.putString("id", FUEL);
		rod.putInt("count", 1);
		CompoundTag loaded = new CompoundTag();
		loaded.put("rod", rod);
		for (int y = -4; y <= 1; y++) {
			for (int du = -2; du <= 2; du++) {
				for (int dv = -2; dv <= 2; dv++) {
					boolean middle = du == 0 && dv == 0;
					boolean channel = Math.abs(du) + Math.abs(dv) == 1;
					boolean fuelled = y >= -3 && y <= 0;
					String s = "fission:graphite_moderator";
					if (fuelled && channel) {
						s = "fission:fuel_channel[load=1]";
					} else if (fuelled && middle) {
						s = "fission:control_rod[insertion=4]";
					} else if (y == 1 && (channel || middle || du == 0 && dv == -2)) {
						s = TUBE;      // on top of every column, for refuelling on load
					}
					this.b.put(this.r, CU + du, y, CV + dv, s, fuelled && channel ? this.a.data(loaded) : null);
				}
			}
		}
		this.b.put(this.r, CU + 2, 0, CV - 2, "fission:steam_outlet");
		this.b.put(this.r, CU - 2, 0, CV - 2, "fission:feedwater_inlet");
		this.b.put(this.r, CU + 2, 1, CV + 2, "fission:relief_valve");
		// in equilibrium at 5 MW: heat, steam, iodine and xenon, and the rods where they hold it there
		CompoundTag state = new CompoundTag();
		double fission = 4.686e6;
		state.putDouble("power", fission);
		state.putDouble("precursor", fission);
		state.putDouble("decay0", 0.030 * fission);
		state.putDouble("decay1", 0.025 * fission);
		state.putDouble("decay2", 0.012 * fission);
		state.putDouble("iodine", 639.6);
		state.putDouble("xenon", 492.1);
		state.putDouble("rods", 0.4748);
		state.putDouble("rod_target", 0.4748);
		state.putDouble("fuel_temp", 441.3);
		state.putDouble("water_temp", 285.0);
		state.putDouble("water", 1600);
		state.putDouble("steam", 301.4);
		state.putDouble("steam_rate", 2.5);
		state.putDouble("pressure", 66);
		state.putDouble("setpoint", 5.0e6);
		state.putBoolean("auto", true);
		// under the floor of the hall; its panel is the console
		this.b.last(this.r, CU - 2, -4, CV - 3, "fission:reactor_controller[facing={l}]", this.a.data(state));
	}

	/**
	 * Six racks of fresh assemblies in the hall, 324 in all. The tube to the core climbs a block on its way through the
	 * shield, so that nobody in the hall is in line with it. It runs between two holding basins, where spent assemblies
	 * cool for a day, and eighteen repository cells, which shield as well as the concrete they replace: together they have
	 * room for more than the racks can deliver.
	 */
	private void fuel() {
		this.b.put(this.r, CU, 1, 3, TUBE);
		this.b.put(this.r, CU, 0, 3, CELL);
		for (int v = 3; v >= -1; v--) {
			this.b.put(this.r, CU, 2, v, TUBE);
			if (v >= 1) {
				this.b.put(this.r, CU, 3, v, CELL);
			}
		}
		for (int v = 1; v <= 2; v++) {
			this.b.put(this.r, CU, 1, v, CELL);
		}
		for (int v = CV - 2; v <= CV + 1; v++) {
			this.b.put(this.r, CU, 2, v, CELL);
		}
		for (int u : new int[]{CU - 1, CU + 1}) {
			this.b.put(this.r, u, 2, -1, TUBE);
			this.b.put(this.r, u, 1, 3, "fission:holding_basin");
			for (int v = 1; v <= 3; v++) {
				this.b.put(this.r, u, 2, v, CELL);
			}
			this.b.put(this.r, u, 2, CV, CELL);
		}
		for (int u = CU - 1; u <= CU + 1; u++) {
			this.b.put(this.r, u, 0, -1, "radiation:vault_hazard_stripes");
			for (int y : new int[]{1, 3}) {
				this.b.put(this.r, u, y, -1, "fission:fuel_rack[facing={l}]", full(FUEL));
			}
		}
	}

	/** One item in every place of a container. */
	private static Consumer<BlockEntity> full(String id) {
		return be -> {
			var item = BuiltInRegistries.ITEM.getOptional(Identifier.parse(id));
			if (be instanceof Container c && item.isPresent()) {
				for (int i = 0; i < c.getContainerSize(); i++) {
					c.setItem(i, new ItemStack(item.get()));
				}
			}
		};
	}

	/** From the core along the ceiling to the machines at the far wall, which stand over their cooling water. */
	private void steam() {
		for (int u = 12; u <= 17; u++) {
			this.b.put(this.r, u, -1, -7, "minecraft:water");
			if (u >= 14) {
				this.b.put(this.r, u, -1, -8, "minecraft:water");
			}
		}
		for (int v = 3; v >= -1; v--) {
			this.b.put(this.r, CU - 2, 0, v, WATER_PIPE);
			this.b.put(this.r, CU + 2, 0, v, STEAM_PIPE);
		}
		this.b.put(this.r, CU - 2, 1, -1, WATER_PIPE);
		this.b.put(this.r, CU + 2, 1, -1, STEAM_PIPE);
		for (int v = -1; v >= -7; v--) {
			this.b.put(this.r, CU - 2, 2, v, WATER_PIPE);
			this.b.put(this.r, CU + 2, 2, v, STEAM_PIPE);
		}
		this.b.put(this.r, 12, 2, -7, WATER_PIPE);
		this.b.put(this.r, 12, 1, -7, WATER_PIPE);
		this.b.put(this.r, 12, 0, -7, "fission:feedwater_pump[facing={r}]");
		this.b.put(this.r, 15, 1, -7, STEAM_PIPE);
		this.b.put(this.r, 15, 0, -7, STEAM_PIPE);
		this.b.put(this.r, 14, 0, -7, "fission:steam_turbine[facing={out}]");
		this.b.put(this.r, 16, 0, -7, "fission:condenser");
		this.b.last(this.r, 13, 0, -7, "fission:turbine_generator[facing={in}]", null);
	}

	private void power() {
		// 10 kV: round the generator, to the pump and the two diodes of this side
		for (int u = 11; u <= 13; u++) {
			this.b.wire(this.r, u, 0, -8, MV_CABLE);
		}
		for (int v = -8; v <= -6; v++) {
			this.b.wire(this.r, 13, 1, v, MV_CABLE);
		}
		this.b.wire(this.r, 13, 0, -6, MV_CABLE);
		this.b.wire(this.r, 12, 0, -6, MV_CABLE);
		// 1: what the pump leaves over goes down to 230 V, into the reserve
		this.diode(10, -8, "{r}", "right", "left", "mv_10kv", 1);
		this.b.wire(this.r, 9, 0, -8, MV_CABLE);
		this.b.wire(this.r, 9, 0, -7, "distribution_transformer[facing={r}]");
		// the batteries are the busbar: pump and vault together draw more than one cable carries
		CompoundTag charge = new CompoundTag();
		charge.putDouble("stored_wh", 107_500);
		for (int v : new int[]{-6, -5}) {
			this.b.wire(this.r, 9, 0, v, "grid_storage[facing={in}]", Blueprint.GRID, this.a.data(charge));
		}
		// 2: from the reserve back up to 10 kV, for the start
		this.b.wire(this.r, 10, 0, -6, "distribution_transformer[facing={out},step_up=true]");
		this.diode(11, -6, "{r}", "left", "right", "mv_10kv", 2);
		// 3: from the reserve into the vault
		this.diode(9, -4, "{in}", "right", "left", "ac_230v", 2);
		this.b.wire(this.r, 9, 0, -3, VaultArchitect.MAIN_CABLE);
		this.b.wire(this.r, 9, -1, -3, "wall_passthrough[axis=y,cable=lv_underground_cable,clad=true]", Blueprint.GRID, this.a.cladding("vault_hazard_stripes"));
		for (int v = -3; v <= -1; v++) {
			this.b.wire(this.r, 9, -2, v, VaultArchitect.MAIN_CABLE);
		}
		this.note(10, -8, "{r}", "diode_surplus");
		this.note(11, -8, "{r}", "diode_start");
		this.note(8, -4, "{in}", "diode_reserve");
	}

	/** @param priority 1: the input side goes first, and the output gets its surplus; 2: the output gets only what it lacks */
	private void diode(int u, int v, String facing, String input, String output, String voltage, int priority) {
		CompoundTag tag = new CompoundTag();
		tag.putInt("priority", priority);
		this.b.wire(this.r, u, 0, v, "power_diode[facing=" + facing + ",voltage=" + voltage + ",input=" + input + ",output=" + output + "]", Blueprint.LAST, this.a.data(tag));
	}

	private void note(int u, int v, String facing, String key) {
		this.a.sign(this.r, u, 1, v, facing, Component.translatable("vault.radiation.sign." + key), Component.translatable("vault.radiation.sign." + key + "_2"));
	}

	/** Both rooms hang on the vault's side of the diodes, like every other room. */
	private void light() {
		int z = this.a.plan.corridorEndZ() - 1;
		this.a.branch(this.m, z, -2);
		this.a.riser(this.r, 2, 4);
		this.a.along(this.r, 3, 2, 1, 5);
		for (int u : new int[]{2, 5}) {
			this.a.across(this.r, 3, u, 1, -2);
			this.a.lamp(this.r, u, 3, 3, "down");
			this.a.lamp(this.r, u, 3, -3, "down");
		}
		Frame h = this.r.to(9, 0, -1, this.r.right().getOpposite());
		this.a.riser(h, 0, 4);
		this.a.along(h, 3, 0, 1, 3);
		this.a.across(h, 3, 3, 1, 7);
		for (int v : new int[]{1, 4, 7}) {
			this.a.lamp(h, 2, 3, v, "down");
			this.a.lamp(h, 4, 3, v, "down");
		}
	}

	private void controlRoom() {
		this.b.put(this.r, 3, 0, 0, "fission:reactor_console[facing={out}]", this.a.data(this.link));
		this.b.put(this.r, 3, 0, 1, "fission:scram_button[facing={out}]", this.a.data(this.link));
		for (int v = 0; v <= 3; v++) {
			this.b.put(this.r, 6, 0, v, "radiation:vault_wall_pipes");
			this.b.put(this.r, 6, 2, v, "radiation:vault_wall_stripe");
		}
		this.b.put(this.r, 6, 1, 0, "fission:annunciator_panel[facing={out}]", this.a.data(this.link));
		this.b.put(this.r, 6, 1, 1, "fission:core_map[facing={out}]", this.a.data(this.link));
		this.b.put(this.r, 6, 1, 2, "fission:radiation_monitor[facing={out}]");
		this.b.wire(this.r, 6, 1, 3, "control_display[facing={out}]");
		this.b.put(this.r, 17, 1, -2, "fission:radiation_monitor[facing={out}]");
		this.b.put(this.r, 6, 2, -2, "radiation:vault_alarm_light[facing={out}]");
		if (this.a.furnished()) {
			this.b.put(this.r, 3, 0, 2, "minecraft:smooth_quartz_slab[type=top]");
			this.b.put(this.r, 3, 0, 3, "minecraft:smooth_quartz_slab[type=top]");
			this.b.put(this.r, 3, 1, 3, "minecraft:lectern[facing={out}]");
			this.b.put(this.r, 6, 0, -4, "minecraft:chest[facing={out}]", VaultFurniture.items("radiation:hazmat_helmet", 1, "radiation:hazmat_chestplate", 1,
					"radiation:hazmat_leggings", 1, "radiation:hazmat_boots", 1, "radiation:geiger_counter", 1, "radiation:radaway", 4, "fission:reactor_linker", 1));
			this.b.put(this.r, 0, 0, -4, "minecraft:barrel[facing=up]");
		}
	}
}
