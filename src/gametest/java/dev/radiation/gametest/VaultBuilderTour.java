package dev.radiation.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import dev.radiation.client.vault.VaultBuilderScreen;
import dev.radiation.vault.SlidingDoorBlock;
import dev.radiation.vault.VaultBlocks;
import dev.radiation.vault.VaultBuilderBlock;
import dev.radiation.vault.VaultDoorBlock;
import dev.radiation.vault.VaultDoorBlockEntity;
import dev.radiation.vault.VaultDoorPartBlock;
import dev.radiation.vault.build.VaultConstruction;
import dev.radiation.vault.build.VaultPlan;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.AABB;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The vault builder, used the way an operator does: place it, right-click, choose in the menu, build, walk through, undo.
 * {@code -Pscene=} builder_air (every room, hanging in the air, -PwithGridworks), builder_ground (the standard vault on
 * the ground, something in the way, no permission), builder_nogrid (without Gridworks), builder_world (real terrain),
 * builder_shield[_deep] (what gets in of radiation, and what explosives do to the hull; on the ground or 16 deep in real
 * terrain), builder_blast[_deep] (a nuclear warhead beside it, {@code -Pnuke=type,x,z -PmapMods=redbutton.jar}).
 */
public class VaultBuilderTour implements FabricClientGameTest {
	private ClientGameTestContext context;
	private TestSingleplayerContext sp;
	private BlockPos builder;
	private int depth;
	private int failures;
	/** What lay around in the world before. */
	private final Set<java.util.UUID> clutter = new HashSet<>();
	private int reach = 125;
	private int down = 22;

	@Override
	public void runTest(ClientGameTestContext context) {
		String scene = System.getProperty("radiation.scene", "");
		if (!scene.startsWith("builder_")) {
			return;
		}
		this.context = context;
		context.getInput().resizeWindow(1280, 720);
		if (scene.equals("builder_server")) {
			this.dedicated();
			System.out.println("[vault-builder] " + scene + " done, " + this.failures + " failed");
			return;
		}
		boolean flat = !scene.equals("builder_world") && !scene.endsWith("_deep");
		try (TestSingleplayerContext sp = context.worldBuilder().setUseConsistentSettings(true).adjustSettings(s -> {
			s.getNormalPresetList().stream().filter(e -> e.preset() != null && e.preset().is(flat ? WorldPresets.FLAT : WorldPresets.NORMAL)).findFirst()
					.ifPresent(s::setWorldType);
			if (!flat) {
				s.setSeed(System.getProperty("radiation.seed", "73"));
			}
		}).create()) {
			this.sp = sp;
			sp.getConnection().waitForChunksRender();
			for (String c : new String[]{"time set 6000", "weather clear", "gamerule advance_time false", "gamerule advance_weather false",
					"gamerule send_command_feedback false", "gamemode creative @a",
					"gamerule spawn_mobs false", "difficulty peaceful", "gamerule random_tick_speed 0"}) {
				sp.getServer().runCommand(c);
			}
			int y = sp.getServer().computeOnServer(server -> {
				ServerLevel level = server.overworld();
				level.getChunk(0, 0);
				level.getChunk(0, -1);
				int top = flat ? scene.equals("builder_levels") || scene.equals("builder_spirals") ? 200 : scene.startsWith("builder_reactor") || scene.equals("builder_computers") ? 60 : scene.equals("builder_air") ? 20 : level.getHeight(Heightmap.Types.MOTION_BLOCKING, 0, 0)
						: level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 0, 0);
				for (BlockPos p : BlockPos.betweenClosed(-2, top - 1, -4, 2, top - 1, 1)) {
					level.setBlock(p, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
				}
				for (BlockPos p : BlockPos.betweenClosed(-1, top, -4, 1, top + 3, 1)) {
					level.setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
				}
				ServerPlayer p = server.getPlayerList().getPlayers().get(0);
				p.teleportTo(0.5, top, -1.2);
				p.getInventory().setItem(0, new ItemStack(VaultBlocks.VAULT_BUILDER));
				p.getInventory().setSelectedSlot(0);
				return top;
			});
			this.builder = new BlockPos(0, y, 0);
			context.waitTicks(30);
			context.getInput().lookAt(this.builder.below());
			context.waitTicks(5);
			context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
			context.waitTicks(10);
			this.check(sp.getServer().computeOnServer(server -> server.overworld().getBlockState(this.builder).isAir()), "only operators can place it");
			this.operator(true);
			context.waitTicks(5);
			switch (scene) {
				case "builder_air" -> this.air();
				case "builder_ground" -> this.ground();
				case "builder_levels" -> this.levels();
				case "builder_spirals" -> this.spirals();
				case "builder_reactor", "builder_reactor_used" -> this.reactor(scene.endsWith("used"));
				case "builder_reactor_meltdown", "builder_reactor_prompt", "builder_reactor_breach", "builder_reactor_both", "builder_reactor_abort" ->
						this.destruct(scene.substring("builder_reactor_".length()));
				case "builder_doors", "builder_doors_deep" -> this.doors();
				case "builder_elevator", "builder_elevator_deep" -> this.elevator();
				case "builder_computers", "builder_computers_deep" -> this.computers();
				case "builder_nogrid" -> this.build("nogrid", 7);
				case "builder_shield", "builder_shield_deep" -> this.shield();
				case "builder_blast", "builder_blast_deep" -> this.blast(System.getProperty("radiation.nuke", "nuke_tactical,28,30"));
				default -> this.build("world", 11);
			}
			System.out.println("[vault-builder] " + scene + " done, " + this.failures + " failed");
		}
	}

	/** The same on a dedicated server, with an operator from its list: place, menu, build, undo. */
	private void dedicated() {
		try (var server = this.context.worldBuilder().setUseConsistentSettings(true).createServer(); var connection = server.connect()) {
			connection.waitForChunksRender();
			this.builder = new BlockPos(0, 100, 0);
			server.runOnServer(s -> {
				ServerLevel level = s.overworld();
				for (BlockPos p : BlockPos.betweenClosed(-2, 99, -4, 2, 99, 1)) {
					level.setBlock(p, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
				}
				ServerPlayer p = s.getPlayerList().getPlayers().get(0);
				s.getPlayerList().deop(p.nameAndId());      // the list of an earlier run
				p.setGameMode(net.minecraft.world.level.GameType.CREATIVE);
				p.teleportTo(0.5, 100, -1.2);
				p.getInventory().setItem(0, new ItemStack(VaultBlocks.VAULT_BUILDER));
				p.getInventory().setSelectedSlot(0);
			});
			for (boolean op : new boolean[]{false, true}) {
				if (op) {
					server.runOnServer(s -> s.getPlayerList().op(s.getPlayerList().getPlayers().get(0).nameAndId()));
				}
				this.context.waitTicks(40);
				this.context.getInput().lookAt(this.builder.below());
				this.context.waitTicks(5);
				this.context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
				this.context.waitTicks(20);
				boolean there = server.computeOnServer(s -> s.overworld().getBlockState(this.builder).getBlock() instanceof VaultBuilderBlock);
				this.check(there == op, "dedicated server, operator " + op + ": block placed " + there);
			}
			for (boolean undo : new boolean[]{false, true}) {
				server.runOnServer(s -> s.getPlayerList().getPlayers().get(0).teleportTo(0.5, 100, -1.8));
				this.context.waitTicks(20);
				this.context.getInput().lookAt(this.builder);
				this.context.waitTicks(5);
				this.context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
				this.context.waitTicks(20);
				this.check(this.context.computeOnClient(mc -> mc.gui.screen() instanceof VaultBuilderScreen), "the menu opens");
				this.shot(undo ? "server_undo" : "server_menu");
				VaultPlan plan = undo ? this.plan : this.plan();
				this.plan = plan;
				VaultConstruction.lastDropped = -1;
				this.pressBuild();
				if (undo) {
					this.context.waitTicks(5);
					this.pressBuild();
				}
				this.context.waitTicks(200);
				this.depth = plan.depth();
				int blocks = server.computeOnServer(s -> {
					int n = 0;
					for (BlockPos p : BlockPos.betweenClosed(this.at(1, -plan.below(), -15), this.at(plan.endZ() + 3, 14 + this.depth, 15))) {
						n += BuiltInRegistries.BLOCK.getKey(s.overworld().getBlockState(p).getBlock()).getNamespace().equals("radiation") ? 1 : 0;
					}
					return n;
				});
				this.check(undo ? blocks == 0 : blocks > 10000, (undo ? "undone" : "built") + " on the dedicated server: " + blocks + " blocks of the vault");
			}
		}
	}

	private void check(boolean ok, String what) {
		if (!ok) {
			this.failures++;
		}
		System.out.println("[vault-builder] " + (ok ? "PASS " : "FAIL ") + what);
	}

	// ------------------------------------------------------------------ scenes

	private void air() {
		this.placeBuilder();
		this.openMenu();
		this.shot("menu");
		for (VaultPlan.Room r : new VaultPlan.Room[]{VaultPlan.Room.HYDROPONICS, VaultPlan.Room.SECURITY, VaultPlan.Room.CLASSROOM, VaultPlan.Room.WORKSHOP,
				VaultPlan.Room.RECREATION}) {
			this.click(20, 20 + 57 + 11 * (r.ordinal()) + 5);
		}
		this.click(7 + 127, 20 + 42 + 6);      // one more quarters
		this.move(200, 50);
		this.shot("menu_all");
		VaultPlan plan = this.plan();
		this.check(plan.rooms().size() == 12 && plan.quarters() == 3 && plan.depth() == 16, "clicks reach the plan: " + plan);
		this.build(plan, "air", 13);
	}

	/** Everything at once: as deep as it goes, the spiral staircase, four floors and the reactor. */
	private void levels() {
		this.placeBuilder();
		this.openMenu();
		this.shot("levels_suggested");
		VaultPlan first = this.plan();
		this.check(first.floors() == 2 && first.depth() == 16 && !first.spiral() && !first.reactor(), "suggested: " + first);
		this.click(20, 20 + 57 + 11 * 12 + 5);       // the reactor
		this.click(160, 127 + 5);                     // the spiral staircase
		this.click(7 + 127, 20 + 28 + 6);
		this.click(7 + 127, 20 + 28 + 6);
		this.click(7 + 127, 20 + 28 + 6);             // no fifth floor
		for (int i = 0; i < 5; i++) {
			this.click(7 + 127, 20 + 42 + 6);
		}
		for (VaultPlan.Room r : new VaultPlan.Room[]{VaultPlan.Room.HYDROPONICS, VaultPlan.Room.SECURITY, VaultPlan.Room.CLASSROOM, VaultPlan.Room.WORKSHOP,
				VaultPlan.Room.RECREATION}) {
			this.click(20, 20 + 57 + 11 * (r.ordinal()) + 5);
		}
		for (int i = 0; i < 70; i++) {
			this.click(7 + 82, 20 + 14 + 6);
		}
		this.check(this.plan().depth() == VaultPlan.MIN_SPIRAL && this.plan().spiral(), "the spiral staircase needs its depth: " + this.plan().depth());
		for (int i = 0; i < 125; i++) {
			this.click(7 + 127, 20 + 14 + 6);
		}
		VaultPlan plan = this.plan();
		this.check(plan.depth() == VaultPlan.MAX_DEPTH && plan.floors() == 4 && plan.spiral() && plan.quarters() == 7 && plan.reactor(), "clicks reach the plan: " + plan);
		for (int i = 0; i < 5; i++) {
			this.click(150 + 159 - 2 - 13 * (5 - i) + 6, 20 + 92 - 14 + 6);
			this.move(150 + 60, 20 + 30);
			this.shot("levels_menu" + i);
		}
		this.build(plan, "levels", 20);
	}

	/** Every depth has its own number of turns. */
	private void spirals() {
		this.placeBuilder();
		for (int d : new int[]{7, 8, 9, 14, 15, 33}) {
			this.stairsOnly(d);
		}
	}

	/** Builds just a spiral staircase of this depth and walks and falls down it. */
	private void stairsOnly(int d) {
		VaultPlan plan = new VaultPlan(d, d, 1, true, 0, false, false, Set.of());
		this.sp.getServer().runOnServer(server -> {
			server.getPlayerList().getPlayers().get(0).teleportTo(0.5, this.builder.getY(), -1.8);
			VaultConstruction.request(server.getPlayerList().getPlayers().get(0), this.builder, plan, false, true);
		});
		this.waitUntilBuilt(plan);
		this.spiral(plan);
		this.sp.getServer().runOnServer(server -> {
			server.getPlayerList().getPlayers().get(0).teleportTo(0.5, this.builder.getY(), -1.8);
			VaultConstruction.request(server.getPlayerList().getPlayers().get(0), this.builder, plan, true, true);
		});
		this.context.waitTicks(100);
	}

	private void spiral(VaultPlan plan) {
		Set<BlockPos> walked = this.sp.getServer().computeOnServer(server -> this.walk(server.overworld(), plan.endZ()));
		this.check(walked.contains(this.at(9, 0, 0)), "depth " + plan.depth() + ": the stairs lead down to the vault");
		int blocked = this.sp.getServer().computeOnServer(server -> {
			int n = 0;
			for (BlockPos p : BlockPos.betweenClosed(this.at(4, 0, -1), this.at(6, plan.depth() + 3, 1))) {
				n += server.overworld().getBlockState(p).isAir() ? 0 : 1;
			}
			return n;
		});
		this.check(blocked == 0, "its middle is empty: " + blocked);
		// jump, from the middle and from its very edges
		for (double[] at : new double[][]{{0, 0}, {1.15, 1.15}, {-1.15, -1.15}}) {
			this.sp.getServer().runCommand("gamemode survival @a");
			this.sp.getServer().runOnServer(server -> {
				ServerPlayer p = server.getPlayerList().getPlayers().get(0);
				p.setHealth(20);
				p.teleportTo(0.5 + at[0], this.builder.getY() + 0.2, 5.5 + at[1]);
			});
			int ticks = 0;
			double[] y = {1E9};
			for (; ticks < 300; ticks += 10) {
				this.context.waitTicks(10);
				double now = this.sp.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().get(0).getY());
				if (now == y[0]) {
					break;
				}
				y[0] = now;
			}
			float health = this.sp.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().get(0).getHealth());
			double deep = this.builder.getY() - plan.depth() - y[0];
			this.check(health == 20 && deep > 0 && deep <= 1, String.format(java.util.Locale.ROOT, "a fall of %d blocks at %.1f %.1f: %.0f of 20 health, %.2f blocks deep in the puddle",
					plan.depth(), at[0], at[1], health, deep));
		}
		this.sp.getServer().runCommand("gamemode creative @a");
	}

	// ---- the reactor, without Fission on the class path

	private CompoundTag tag(ServerLevel level, BlockPos p) {
		return level.getBlockEntity(p).saveWithoutMetadata(level.registryAccess());
	}

	/** In the reactor's directions: u back from the stairwell, v to the left of the vault's. */
	private BlockPos hall(int u, int y, int v) {
		return this.at(this.plan.endZ() - 10 - u, y - VaultPlan.PITCH * this.plan.usedFloors(), -v);
	}

	private double watts(ServerLevel level, BlockPos diode) {
		try {
			var be = level.getBlockEntity(diode);
			return (double) be.getClass().getMethod("lastWatts").invoke(be);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private record State(double power, double pressure, double water, double rods, String trip, boolean auto, double toVault, double toPump, double toReserve, double reserve,
			boolean pump, String turbine, double monitor, double hallMonitor) {
		@Override
		public String toString() {
			return String.format(java.util.Locale.ROOT, "%.2f MW, %.0f bar, %.0f kg, rods %.3f, auto %s, trip '%s', diodes: surplus %.0f W, start-up %.0f W, vault %.0f W, "
					+ "reserve %.1f kWh, pump %s, turbine on %s, control room %.4f rad/s, hall %.4f rad/s", this.power / 1e6, this.pressure, this.water, this.rods, this.auto, this.trip,
					this.toReserve, this.toPump, this.toVault, this.reserve / 1000, this.pump, this.turbine, this.monitor, this.hallMonitor);
		}

		boolean well() {
			return this.auto && this.trip.isEmpty() && this.pump && this.water > 1300 && this.pressure > 40 && this.pressure < 80;
		}
	}

	private State state() {
		return this.sp.getServer().computeOnServer(server -> {
			ServerLevel l = server.overworld();
			CompoundTag c = this.tag(l, this.hall(11, -4, 3));
			return new State(c.getDoubleOr("power", 0), c.getDoubleOr("pressure", 0), c.getDoubleOr("water", 0), c.getDoubleOr("rods", 0), c.getStringOr("trip", "?"),
					c.getBooleanOr("auto", false), this.watts(l, this.hall(9, 0, -4)), this.watts(l, this.hall(11, 0, -6)), this.watts(l, this.hall(10, 0, -8)),
					this.tag(l, this.hall(9, 0, -5)).getDoubleOr("stored_wh", 0) + this.tag(l, this.hall(9, 0, -6)).getDoubleOr("stored_wh", 0),
					l.getBlockState(this.hall(12, 0, -7)).toString().contains("on=true"), String.valueOf(l.getBlockState(this.hall(13, 0, -7)).toString().contains("on=true")),
					this.tag(l, this.hall(6, 1, 2)).getFloatOr("rate", -1), this.tag(l, this.hall(17, 1, -2)).getFloatOr("rate", -1));
		});
	}

	private int dark(ServerLevel level) {
		int n = 0;
		for (BlockPos p : BlockPos.betweenClosed(this.at(1, -this.plan.below(), -13), this.at(this.plan.endZ() + 2, 14, 13))) {
			BlockState s = level.getBlockState(p);
			String id = BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString();
			if (id.startsWith("gridworks:light") && s.hasProperty(BlockStateProperties.LIT) && !s.getValue(BlockStateProperties.LIT)) {
				n++;
				System.out.println("[vault-builder]   dark: z " + (p.getZ() - this.builder.getZ()) + ", y " + (p.getY() - this.builder.getY() + this.depth) + ", x " + (this.builder.getX() - p.getX()));
			}
		}
		return n;
	}

	/** Runs the world ahead by so many ticks, as fast as it goes: the client only sees what comes of it. */
	private void sprint(int ticks) {
		for (int done = 0; done < ticks; done += 500) {
			this.sp.getServer().runOnServer(server -> {
				for (int i = 0; i < 500; i++) {
					server.overworld().tick(() -> true);
					net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.invoker().onEndTick(server);
				}
			});
			this.context.waitTicks(1);
		}
		this.context.waitTicks(20);
	}

	/** Burns every assembly in the core to another fraction of its life. */
	private void burn(double from, double to) {
		this.sp.getServer().runOnServer(server -> {
			ServerLevel l = server.overworld();
			try {
				Class<?> item = Class.forName("net.antwire.fission.item.FuelRodItem");
				@SuppressWarnings("unchecked")
				var fuel = (net.minecraft.core.component.DataComponentType<Object>) Class.forName("net.antwire.fission.registry.ModComponents").getField("FUEL").get(null);
				int i = 0;
				for (int y = -3; y <= 0; y++) {
					for (int[] c : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
						var be = l.getBlockEntity(this.hall(13 + c[0], y, 6 + c[1]));
						ItemStack rod = (ItemStack) be.getClass().getMethod("rod").invoke(be);
						Object d = item.getMethod("data", ItemStack.class).invoke(null, rod);
						double part = from + (to - from) * i++ / 15;
						for (int n = 0; n < 20; n++) {
							// watts over ticks of 3.6 s; 15 MWd in a life
							d = d.getClass().getMethod("irradiate", double.class, long.class, long.class).invoke(d, part * 15 * 86400e6 / 3.6 / 20 / 1200, 1200L, l.getGameTime());
						}
						rod.set(fuel, d);
						be.setChanged();
					}
				}
			} catch (ReflectiveOperationException e) {
				throw new RuntimeException(e);
			}
		});
	}

	private int[] fuel() {
		return this.sp.getServer().computeOnServer(server -> {
			int fresh = 0;
			int spent = 0;
			for (BlockPos p : BlockPos.betweenClosed(this.hall(10, -5, -1), this.hall(16, 3, 9))) {
				String id = BuiltInRegistries.BLOCK.getKey(server.overworld().getBlockState(p).getBlock()).getPath();
				if (server.overworld().getBlockEntity(p) instanceof Container c && (id.equals("fuel_rack") || id.equals("holding_basin") || id.equals("final_repository"))) {
					for (int i = 0; i < c.getContainerSize(); i++) {
						fresh += id.equals("fuel_rack") && !c.getItem(i).isEmpty() ? 1 : 0;
						spent += !id.equals("fuel_rack") && !c.getItem(i).isEmpty() ? 1 : 0;
					}
				}
			}
			return new int[]{fresh, spent};
		});
	}

	/** @param used with fuel near the end of its life, for the refuelling and the radiation; else the electrical side */
	private void reactor(boolean used) {
		this.placeBuilder();
		VaultPlan plan = new VaultPlan(76, 16, 2, true, 2, true, false, java.util.EnumSet.of(VaultPlan.Room.ATRIUM, VaultPlan.Room.POWER, VaultPlan.Room.OVERSEER,
				VaultPlan.Room.CAFETERIA, VaultPlan.Room.CLINIC, VaultPlan.Room.WATER, VaultPlan.Room.STORAGE, VaultPlan.Room.REACTOR));
		this.reach = plan.endZ() + 4;
		this.down = plan.depth() + plan.below() + 2;
		this.before = this.record();
		this.plan = plan;
		this.sp.getServer().runOnServer(server -> {
			ServerPlayer p = server.getPlayerList().getPlayers().get(0);
			p.teleportTo(0.5, this.builder.getY(), -1.8);
			VaultConstruction.request(p, this.builder, plan, false, true);
		});
		this.waitUntilBuilt(plan);
		BlockPos desk = this.hall(2, 0, -1);
		this.sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).teleportTo(desk.getX() + 0.5, desk.getY(), desk.getZ() + 0.5));
		this.context.waitTicks(200);
		State s = this.state();
		this.check(s.well() && s.toVault < 20 && s.toPump < 20, "stand-by: " + s);
		int[] fuel = this.fuel();
		this.check(fuel[0] == 324 && fuel[1] == 0, "assemblies in store: " + fuel[0] + " fresh, " + fuel[1] + " spent");
		this.inside("reactor_control", plan.endZ() - 10, -16, 1, plan.endZ() - 16, -16, -1);
		this.view("reactor_hall", this.hall(8, 0, -2).getX() + 0.5, this.hall(8, 0, -2).getY(), this.hall(8, 0, -2).getZ() + 0.5, this.hall(14, 0, -6));
		this.view("reactor_fuel", this.hall(10, 0, -6).getX() + 0.5, this.hall(10, 0, -4).getY(), this.hall(10, 0, -4).getZ() + 0.5, this.hall(13, 0, -1));
		this.view("reactor_diodes", this.hall(13, 0, -3).getX() + 0.5, this.hall(13, 0, -3).getY(), this.hall(13, 0, -3).getZ() + 0.5, this.hall(9, 0, -5));
		this.view("reactor_stairs", this.at(plan.endZ() - 8, -8, 1).getX() + 0.5, this.at(0, -8, 0).getY(), this.at(plan.endZ() - 8, 0, 0).getZ() + 0.5, this.at(plan.endZ() - 1, -12, 1));
		this.sp.getServer().runCommand("gamemode creative @a");
		this.sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).teleportTo(desk.getX() + 0.5, desk.getY(), desk.getZ() + 0.5));

		if (used) {
			this.used(plan, desk);
			return;
		}
		this.sprint(24000);
		s = this.state();
		this.check(s.well() && s.toVault < 20, "a day later: " + s);

		// the geothermal plant fails, and the vault's own batteries are empty
		List<BlockPos> lava = new java.util.ArrayList<>();
		this.sp.getServer().runOnServer(server -> {
			for (BlockPos p : BlockPos.betweenClosed(this.at(1, -12, -13), this.at(plan.endZ(), 4, 13))) {
				BlockState b = server.overworld().getBlockState(p);
				String id = BuiltInRegistries.BLOCK.getKey(b.getBlock()).getPath();
				if (id.equals("lava_generator")) {
					lava.add(p.immutable());
				} else if (id.equals("grid_storage")) {
					var be = server.overworld().getBlockEntity(p);
					try {
						be.getClass().getMethod("setStoredWh", double.class).invoke(be, 0.0);
					} catch (ReflectiveOperationException e) {
						throw new RuntimeException(e);
					}
				}
			}
		});
		Map<BlockPos, BlockState> plant = this.sp.getServer().computeOnServer(server -> {
			Map<BlockPos, BlockState> m = new HashMap<>();
			lava.forEach(p -> {
				m.put(p, server.overworld().getBlockState(p));
				server.overworld().setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			});
			return m;
		});
		this.context.waitTicks(200);
		s = this.state();
		int dark = this.sp.getServer().computeOnServer(server -> this.dark(server.overworld()));
		this.check(plant.size() == 2 && s.well() && s.toVault > 300 && dark == 0, "no geothermal power, batteries empty: " + dark + " lamps dark; " + s);
		this.sprint(24000);
		s = this.state();
		dark = this.sp.getServer().computeOnServer(server -> this.dark(server.overworld()));
		this.check(s.well() && s.toVault > 300 && dark == 0 && s.reserve > 100_000, "another day: " + dark + " lamps dark; " + s);
		this.sp.getServer().runOnServer(server -> plant.forEach((p, b) -> server.overworld().setBlock(p, b, Block.UPDATE_ALL)));
		this.context.waitTicks(200);
		s = this.state();
		this.check(s.well() && s.toVault < 20, "the geothermal plant is back: " + s);

		// the turbine stands still: the reserve drives the pump
		BlockState generator = this.sp.getServer().computeOnServer(server -> {
			BlockState b = server.overworld().getBlockState(this.hall(13, 0, -7));
			server.overworld().setBlock(this.hall(13, 0, -7), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			return b;
		});
		this.context.waitTicks(1200);
		s = this.state();
		// nothing draws steam now, so the pump only has to be ready
		this.check(s.auto && s.trip.isEmpty() && s.water > 1300 && s.pressure < 80 && s.toPump > 500, "no generator: " + s);
		this.sp.getServer().runOnServer(server -> server.overworld().setBlock(this.hall(13, 0, -7), generator, Block.UPDATE_ALL));
		this.context.waitTicks(200);
		s = this.state();
		this.check(s.well() && s.toPump < 20, "the generator is back: " + s);

		this.build_undo();
	}

	/** Doors that open by themselves, and a vault that is dark without power. */
	private void doors() {
		this.raise();
		VaultPlan plan = this.plan;
		BlockPos cog = this.door();
		this.sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).getInventory().clearContent());
		BlockPos gear = this.at(plan.doorZ() + 9, 0, 0);      // the three sliding doors behind the gear room
		this.sp.getServer().runCommand("gamemode survival @a");
		this.stand(plan.doorZ() - 12, 0);
		this.context.waitTicks(40);
		this.check(!this.cogOpen(cog), "the cog door is shut while nobody is near");
		this.stand(plan.doorZ() - 4, 0);
		this.context.waitTicks(30);
		this.check(this.cogOpen(cog), "it opens when somebody comes");
		this.context.waitTicks(190);
		this.shot("doors_cog");
		// walk in with the keys, up to the sliding doors and through them
		this.stand(plan.doorZ() + 5, 0);
		this.context.waitTicks(10);
		this.check(!this.slid(gear), "the sliding doors are shut");
		this.context.getInput().holdKeyFor(InputConstants.KEY_W, 14);
		this.context.waitTicks(3);
		boolean opened = this.slid(gear) && this.slid(this.at(plan.doorZ() + 9, 0, 1)) && this.slid(this.at(plan.doorZ() + 9, 0, -1));
		this.shot("doors_sliding");
		this.context.getInput().holdKeyFor(InputConstants.KEY_W, 40);
		double z = this.sp.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().get(0).getZ()) - this.builder.getZ();
		this.check(opened && z > plan.doorZ() + 11, "all three open and let the player through: z " + z + " of " + (plan.doorZ() + 9));
		this.context.waitTicks(40);
		this.check(!this.slid(gear), "they close behind the player");
		this.context.waitTicks(260);
		this.check(!this.cogOpen(cog), "and so does the cog door");
		// passing by along the wall, by hand, and turned off
		this.stand(plan.doorZ() + 7, 0);
		this.context.waitTicks(10);
		this.check(this.slid(gear), "open before the player");
		this.click(gear);
		this.context.waitTicks(20);
		this.check(!this.slid(gear), "shut by hand it stays shut");
		this.context.getInput().holdKey(InputConstants.KEY_LSHIFT);
		this.context.waitTicks(3);
		this.click(gear);
		this.context.getInput().releaseKey(InputConstants.KEY_LSHIFT);
		this.stand(plan.doorZ() + 3, 0);
		this.context.waitTicks(20);
		this.stand(plan.doorZ() + 7, 0);
		this.context.waitTicks(20);
		this.check(!this.slid(gear), "turned off it stays shut");
		this.sp.getServer().runOnServer(server -> this.doorEntity(server.overworld()).setLocked(true));
		this.stand(plan.doorZ() - 14, 0);
		this.context.waitTicks(200);
		this.stand(plan.doorZ() - 4, 0);
		this.context.waitTicks(30);
		this.check(!this.cogOpen(cog), "locked it does not open");
		this.sp.getServer().runOnServer(server -> this.doorEntity(server.overworld()).setLocked(false));
		this.stand(plan.doorZ() - 14, 0);
		this.context.waitTicks(40);
		this.stand(plan.doorZ() - 4, 0);
		this.context.waitTicks(30);
		this.sp.getServer().runOnServer(server -> this.doorEntity(server.overworld()).toggle());
		this.context.waitTicks(190);
		boolean kept = this.cogOpen(cog);
		this.stand(plan.doorZ() - 14, 0);
		this.context.waitTicks(140);
		this.check(kept && this.cogOpen(cog), "a button pressed while it opens keeps it open");

		// fallout outside
		this.sp.getServer().runOnServer(server -> {
			this.doorEntity(server.overworld()).setOpen(false);
			dev.radiation.api.RadiationApi.setEmitter(server.overworld(), this.at(plan.doorZ() - 5, 0, -3), 60, 20);
		});
		this.context.waitTicks(200);
		this.stand(plan.doorZ() + 3, 2);
		this.context.waitTicks(40);
		this.check(!this.cogOpen(cog), "with " + this.sp.getServer().computeOnServer(server -> dev.radiation.api.RadiationApi.exposureAt(server.overworld(),
				net.minecraft.world.phys.Vec3.atCenterOf(this.at(plan.doorZ() - 3, 2, 0)))) + " rad/s outside it stays shut for somebody inside");
		this.stand(plan.doorZ() - 4, 0);
		this.context.waitTicks(20);
		this.check(this.cogOpen(cog), "but lets in whoever is out there");
		this.sp.getServer().runOnServer(server -> dev.radiation.api.RadiationApi.removeEmitter(server.overworld(), this.at(plan.doorZ() - 5, 0, -3)));

		// every lamp hangs on the grid
		this.sp.getServer().runCommand("gamemode spectator @a");
		BlockPos middle = this.at(plan.endZ() / 2, 1, 0);
		this.sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).teleportTo(middle.getX() + 0.5, middle.getY(), middle.getZ() + 0.5));
		this.context.waitTicks(60);
		int dark = this.sp.getServer().computeOnServer(server -> this.dark(server.overworld()));
		this.check(dark == 0, "with power " + dark + " lamps are dark");
		this.lightViews("lit");
		this.sp.getServer().runOnServer(server -> {
			for (BlockPos p : BlockPos.betweenClosed(this.at(1, -plan.below(), -13), this.at(plan.endZ(), 14, 13))) {
				String id = id(server.overworld().getBlockState(p));
				if (id.startsWith("gridworks:") && (id.contains("generator") || id.contains("storage") || id.contains("solar"))) {
					server.overworld().setBlock(p.immutable(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
				}
			}
		});
		this.context.waitTicks(100);
		Map<String, Integer> shining = this.sp.getServer().computeOnServer(server -> {
			Map<String, Integer> m = new TreeMap<>();
			for (BlockPos p : BlockPos.betweenClosed(this.at(1, -plan.below(), -13), this.at(plan.endZ() + 2, this.depth + 4, 13))) {
				BlockState s = server.overworld().getBlockState(p);
				if (s.getLightEmission() > 0) {
					m.merge(id(s), 1, Integer::sum);
				}
			}
			return m;
		});
		this.check(shining.keySet().stream().noneMatch(k -> k.contains("light") || k.contains("neon") || k.contains("lamp")), "without power only this shines: " + shining);
		this.lightViews("dark");
	}

	private double[] player() {
		return this.sp.getServer().computeOnServer(server -> {
			ServerPlayer p = server.getPlayerList().getPlayers().get(0);
			return new double[]{p.getZ() - this.builder.getZ(), p.getY() - this.builder.getY() + this.depth, p.getHealth(), this.builder.getX() - p.getX()};
		});
	}

	/** Looks along (1) or against (-1) the way in. */
	private void face(int way) {
		this.context.runOnClient(mc -> {
			mc.player.setYRot(way > 0 ? 0 : 180);
			mc.player.setXRot(0);
		});
		this.context.waitTicks(2);
	}

	/** With the keys through the door, down, out, back in and up again. */
	private void elevator() {
		this.raise();
		VaultPlan plan = this.plan;
		BlockPos machine = this.at(4, -1, 8);
		BlockPos upper = this.at(2, this.depth, 8);
		BlockPos lower = this.at(6, 0, 8);
		this.sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).getInventory().clearContent());
		this.sp.getServer().runCommand("gamemode survival @a");
		this.view("elevator_outside", this.at(-7, this.depth + 2, 14).getX() + 0.5, this.builder.getY() + 2, this.at(-7, 0, 0).getZ() + 0.5, this.at(2, this.depth + 1, 6));
		this.sp.getServer().runCommand("gamemode survival @a");
		java.util.function.DoubleSupplier cabin = () -> this.sp.getServer().computeOnServer(server -> ((dev.radiation.vault.ElevatorBlockEntity) server.overworld().getBlockEntity(machine)).height(1));
		String stops = this.sp.getServer().computeOnServer(server -> ((dev.radiation.vault.ElevatorBlockEntity) server.overworld().getBlockEntity(machine)).stops().toString());
		this.check(stops.equals("[0, " + this.depth + "]"), "it stops at " + stops);
		// walk up to the door on the surface: the cabin comes
		this.stand(0, 8);
		BlockPos p0 = this.at(0, this.depth, 8);
		this.sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).teleportTo(p0.getX() + 0.5, p0.getY(), p0.getZ() + 0.3));
		this.context.waitTicks(3);
		this.face(1);
		this.check(!this.slid(upper) && cabin.getAsDouble() == 0, "the door on the surface is shut, the cabin below");
		this.context.getInput().holdKeyFor(InputConstants.KEY_W, 12);
		this.context.waitTicks(5);
		this.check(!this.slid(upper), "and stays shut until it is there");
		this.context.waitTicks(40 + (int) (this.depth / 0.4) + 60);
		this.check(cabin.getAsDouble() == this.depth && this.slid(upper), "called by walking up to it: at " + cabin.getAsDouble());
		this.shot("elevator_arrived");
		this.context.getInput().holdKeyFor(InputConstants.KEY_W, 10);
		double[] in = this.player();
		this.check(in[0] > 3 && in[0] < 6 && Math.abs(in[1] - this.depth) < 0.2, "inside: " + java.util.Arrays.toString(in));
		// the ride: the player stays on the floor of the cabin on both sides, every tick
		double[] worst = new double[3];
		int ride = 0;
		for (int i = 0; i < 400; i++) {
			this.context.waitTick();
			double[] c = this.context.computeOnClient(mc -> new double[]{mc.player.getY(), ((dev.radiation.vault.ElevatorBlockEntity) mc.level.getBlockEntity(machine)).height(1) + machine.getY() + 1});
			double server = this.player()[1];
			double h = cabin.getAsDouble();
			worst[0] = Math.max(worst[0], Math.abs(c[0] - c[1]));
			worst[1] = Math.max(worst[1], Math.abs(server - h));
			if (h > 0 && h < this.depth) {
				ride++;
				if (ride == 20) {
					this.shot("elevator_ride");
				}
			}
			if (h == 0 && i > 60) {
				break;
			}
		}
		this.context.waitTicks(30);
		double[] out = this.player();
		this.check(cabin.getAsDouble() == 0 && Math.abs(out[1]) < 0.1 && out[2] == 20, "down in " + ride / 20.0 + " s, unhurt: " + java.util.Arrays.toString(out));
		this.check(worst[0] < 0.01 && worst[1] < 2.5, "feet on the cabin's floor: off by up to " + worst[0] + " on the client, " + worst[1] + " on the server");
		this.check(this.slid(lower) && !this.slid(upper), "the lower door opens, the upper one is shut");
		this.context.waitTicks(100);
		this.check(cabin.getAsDouble() == 0, "it does not leave again with whoever has just arrived");
		this.face(1);
		this.shot("elevator_lobby");
		this.context.getInput().holdKeyFor(InputConstants.KEY_W, 36);
		double[] lobby = this.player();
		this.check(lobby[0] > 8 && Math.abs(lobby[1]) < 0.1, "out into the lobby: " + java.util.Arrays.toString(lobby));
		this.context.waitTicks(40);
		this.check(!this.slid(lower), "the door shuts behind the player");
		// back in and up, jumping on the way
		this.face(-1);
		this.context.getInput().holdKeyFor(InputConstants.KEY_W, 12);
		this.context.waitTicks(20);
		this.context.getInput().holdKeyFor(InputConstants.KEY_W, 20);
		this.context.waitTicks(80);
		this.context.getInput().holdKeyFor(InputConstants.KEY_SPACE, 15);
		this.context.waitTicks((int) (this.depth / 0.4) + 60);
		double[] up = this.player();
		this.check(cabin.getAsDouble() == this.depth && Math.abs(up[1] - this.depth) < 0.1 && up[2] == 20, "up again: " + java.util.Arrays.toString(up));
		this.context.getInput().holdKeyFor(InputConstants.KEY_W, 22);
		up = this.player();
		this.check(up[0] < 2 && Math.abs(up[1] - this.depth) < 0.1, "and out: " + java.util.Arrays.toString(up));
		// somebody below calls it by using the door; things in the cabin come along
		this.sp.getServer().runOnServer(server -> server.overworld().addFreshEntity(new net.minecraft.world.entity.item.ItemEntity(server.overworld(), machine.getX() + 0.5, this.builder.getY() + 0.3,
				machine.getZ() + 0.5, new ItemStack(net.minecraft.world.item.Items.DIAMOND), 0, 0, 0)));
		this.stand(9, 8);
		this.face(-1);
		this.click(lower);
		this.context.waitTicks(60 + (int) (this.depth / 0.4) + 60);
		int things = this.sp.getServer().computeOnServer(server -> server.overworld().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
				new net.minecraft.world.phys.AABB(machine.above()).inflate(1.5, 0.5, 1.5)).size());
		this.check(cabin.getAsDouble() == 0 && things == 1, "called with the door, with " + things + " thing in the cabin");
		// no power while going up
		this.stand(7, 8);
		this.face(-1);
		this.context.getInput().holdKeyFor(InputConstants.KEY_W, 14);
		this.context.waitTicks(85);
		double mid = cabin.getAsDouble();
		if (FabricLoader.getInstance().isModLoaded("gridworks")) {
			this.sp.getServer().runOnServer(server -> {
				for (BlockPos p : BlockPos.betweenClosed(this.at(1, -plan.below(), -13), this.at(plan.endZ(), 14, 13))) {
					String id = id(server.overworld().getBlockState(p));
					if (id.startsWith("gridworks:") && (id.contains("generator") || id.contains("storage"))) {
						server.overworld().setBlock(p.immutable(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
					}
				}
			});
			this.context.waitTicks(40 + (int) (mid / 0.1) + 200);
			double[] sunk = this.player();
			this.check(mid > 0 && cabin.getAsDouble() == 0 && Math.abs(sunk[1]) < 0.1 && sunk[2] == 20, "without power it sinks back from " + mid + ": " + java.util.Arrays.toString(sunk));
			this.context.waitTicks(20);
			this.check(this.slid(lower), "and lets the player out");
		}
	}

	private void lightViews(String name) {
		if (this.depth > 0) {
			this.view("entrance_" + name, this.at(this.plan.spiral() ? 5 : 2 + this.depth, 0, 0).getX() + 0.5, this.at(0, 1, 0).getY(), this.at(this.plan.spiral() ? 5 : 2 + this.depth, 0, 0).getZ() + 0.5,
					this.plan.spiral() ? this.at(8, 9, 2) : this.at(5, this.depth - 2, 0));
		}
		if (this.plan.levels() > 1) {
			this.inside("stairwell_" + name, this.plan.endZ() - 8, 0, 1, this.plan.endZ() - 1, -3, 1);
		}
	}

	private void stand(int z, int x) {
		BlockPos p = this.at(z, 0, x);
		this.sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).teleportTo(p.getX() + 0.5, p.getY(), p.getZ() + 0.5));
		this.context.waitTicks(3);
		this.context.runOnClient(mc -> {
			mc.player.setYRot(0);
			mc.player.setXRot(0);
		});
		this.context.waitTicks(2);
	}

	private void click(BlockPos p) {
		this.context.getInput().lookAt(p);
		this.context.waitTicks(3);
		this.context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
		this.context.waitTicks(5);
	}

	private boolean slid(BlockPos p) {
		return this.sp.getServer().computeOnServer(server -> server.overworld().getBlockState(p).getValueOrElse(dev.radiation.vault.SlidingDoorBlock.OPEN, false));
	}

	private boolean cogOpen(BlockPos p) {
		return this.sp.getServer().computeOnServer(server -> ((VaultDoorBlockEntity) server.overworld().getBlockEntity(p)).isOpen());
	}

	/** The overseer's console: the buttons pressed with the mouse, then what becomes of the reactor and of the office. */
	private void destruct(String what) {
		this.placeBuilder();
		VaultPlan plan = new VaultPlan(76, 16, 2, true, 2, true, false, java.util.EnumSet.of(VaultPlan.Room.ATRIUM, VaultPlan.Room.POWER, VaultPlan.Room.OVERSEER,
				VaultPlan.Room.CAFETERIA, VaultPlan.Room.CLINIC, VaultPlan.Room.WATER, VaultPlan.Room.STORAGE, VaultPlan.Room.REACTOR));
		this.reach = plan.endZ() + 4;
		this.down = plan.depth() + plan.below() + 2;
		this.plan = plan;
		this.sp.getServer().runOnServer(server -> {
			ServerPlayer p = server.getPlayerList().getPlayers().get(0);
			p.teleportTo(0.5, this.builder.getY(), -1.8);
			VaultConstruction.request(p, this.builder, plan, false, true);
		});
		this.waitUntilBuilt(plan);
		BlockPos console = this.find("radiation:reactor_destruct_console");
		BlockPos controller = this.hall(11, -4, 3);
		this.check(console != null, "a console on the desk: " + console);
		this.use(console);
		this.context.waitTicks(60);
		this.check(this.context.computeOnClient(mc -> mc.gui.screen() instanceof dev.radiation.client.vault.DestructScreen), "a right-click opens the screen");
		this.shot("destruct_ready");
		if (what.equals("abort")) {
			this.closeScreen();
			this.operator(false);
			this.use(console, "survival");
			this.check(this.context.computeOnClient(mc -> mc.gui.screen() == null), "nobody but operators can use it");
			this.operator(true);
			this.use(console);
		}
		int mode = what.equals("meltdown") || what.equals("abort") ? 0 : what.equals("both") ? 2 : 1;
		this.press(14 + mode * 94, 68);
		if (what.equals("breach")) {
			this.press(20, 92);
		}
		this.press(150, 176);      // the cover is still shut
		this.check(!this.running(controller), "the cover protects the button");
		for (int i = 0; i < 5; i++) {
			this.press(210, 92);      // 30 s -> 60 -> 120 -> 300 -> at once -> 10 s
		}
		this.press(20, 176);
		this.shot("destruct_armed");
		this.press(150, 176);
		this.context.waitTicks(20);
		this.check(this.phase(console) == dev.radiation.vault.SelfDestruct.COUNTDOWN, "counting down");
		this.shot("destruct_countdown");
		if (what.equals("abort")) {
			this.press(210, 176);
			this.context.waitTicks(10);
			this.check(this.phase(console) == dev.radiation.vault.SelfDestruct.READY, "called off during the countdown");
			this.context.waitTicks(240);
			State s = this.state();
			this.check(s.well(), "and the reactor runs on: " + s);
			this.press(20, 176);
			this.press(150, 176);
			this.context.waitTicks(200 + 500);
			s = this.state();
			this.check(this.phase(console) == dev.radiation.vault.SelfDestruct.HEATING, "heating up: " + s);
			this.press(210, 176);
			this.context.waitTicks(1200);
			s = this.state();
			CompoundTag c = this.sp.getServer().computeOnServer(server -> this.tag(server.overworld(), controller));
			this.check(this.phase(console) == dev.radiation.vault.SelfDestruct.READY && c.getDoubleOr("fuel_temp", 9999) < 600 && this.count("fission:corium") == 0,
					"called off while heating up, fuel now at " + c.getDoubleOr("fuel_temp", -1) + ": " + s);
			this.closeScreen();
			return;
		}
		this.closeScreen();
		Map<String, Integer> before = this.census();
		boolean fly = what.equals("breach");
		// from above, where the land over the core is
		BlockPos over = new BlockPos(this.hall(13, 0, 6).getX(), this.builder.getY(), this.hall(13, 0, 6).getZ());
		if (fly) {
			this.view("destruct_before", over.getX() - 45, over.getY() + 25, over.getZ() - 45, over);
		}
		int t = 0;
		int done = -1;
		double worst = 0;
		for (; t < 3000; t += 5) {
			this.context.waitTicks(5);
			int phase = this.phase(console);
			worst = Math.max(worst, this.sp.getServer().computeOnServer(server -> server.overworld().getBlockEntity(controller) == null ? 0
					: this.tag(server.overworld(), controller).getDoubleOr("pressure", 0)));
			if (phase == dev.radiation.vault.SelfDestruct.DESTROYED || phase == dev.radiation.vault.SelfDestruct.NO_REACTOR) {
				done = t;
				break;
			}
		}
		System.out.println("[vault-builder] " + what + ": over after " + done / 20.0 + " s, highest pressure " + worst + " bar");
		this.check(done >= 0, "the reactor is destroyed");
		this.context.waitTicks(fly ? 30 : 100);
		this.shot("destruct_" + what);
		this.context.waitTicks(200);
		Map<String, Integer> after = this.census();
		System.out.println("[vault-builder] " + what + " blocks before " + before);
		System.out.println("[vault-builder] " + what + " blocks after  " + after);
		Map<String, BlockPos> rooms = new java.util.LinkedHashMap<>();
		rooms.put("office", console.above());
		rooms.put("control room", this.hall(2, 0, -1));
		rooms.put("hall", this.hall(13, 0, -4));
		rooms.put("room above", this.at(plan.endZ() - 23, -8, -7));
		rooms.put("surface over the core", over.above(2));
		System.out.println("[vault-builder] " + what + " doses " + text(this.doses(rooms)));
		int open = this.sp.getServer().computeOnServer(server -> {
			int n = 0;
			for (int x = -3; x <= 3; x++) {
				for (int z = -3; z <= 3; z++) {
					boolean sky = true;
					for (int y = this.hall(13, 3, 6).getY(); y < over.getY() + 2; y++) {
						sky &= server.overworld().getBlockState(new BlockPos(over.getX() + x, y, over.getZ() + z)).isAir();
					}
					n += sky ? 1 : 0;
				}
			}
			return n;
		});
		int corium = after.getOrDefault("fission:corium", 0) + after.getOrDefault("fission:solid_corium", 0);
		this.check(corium > 0, "corium: " + corium);
		this.check(fly ? open > 10 : open == 0, "open to the sky: " + open + " of 49 columns over the core");
		this.view("destruct_hall_" + what, this.hall(8, 0, -2).getX() + 0.5, this.hall(8, 0, -2).getY(), this.hall(8, 0, -2).getZ() + 0.5, this.hall(13, 0, 2));
		this.view("destruct_above_" + what, over.getX() - 45, over.getY() + 25, over.getZ() - 45, over);
		this.use(console);
		this.shot("destruct_over_" + what);
		this.closeScreen();
	}

	private int phase(BlockPos console) {
		this.context.waitTicks(1);
		return this.sp.getServer().computeOnServer(server -> dev.radiation.vault.SelfDestruct.phase(server.overworld(), console));
	}

	private boolean running(BlockPos controller) {
		return this.context.computeOnClient(mc -> mc.gui.screen() instanceof dev.radiation.client.vault.DestructScreen s && s.phase() != dev.radiation.vault.SelfDestruct.READY);
	}

	/** A point of the console's screen, from its top left corner. */
	private void press(int x, int y) {
		double[] p = this.context.computeOnClient(mc -> {
			double scale = mc.getWindow().getGuiScale();
			return new double[]{((mc.gui.screen().width - dev.radiation.client.vault.DestructScreen.W) / 2 + x) * scale,
					((mc.gui.screen().height - dev.radiation.client.vault.DestructScreen.H) / 2 + y) * scale};
		});
		this.context.getInput().setCursorPos(p[0], p[1]);
		this.context.waitTicks(2);
		this.context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
		this.context.waitTicks(4);
	}

	private int count(String block) {
		return this.census().getOrDefault(block, 0);
	}

	/** Blocks of Fission and of the hull around the reactor. */
	private Map<String, Integer> census() {
		return this.sp.getServer().computeOnServer(server -> {
			Map<String, Integer> m = new TreeMap<>();
			for (BlockPos p : BlockPos.betweenClosed(this.hall(-2, -14, -12), this.hall(24, 24, 14))) {
				String id = id(server.overworld().getBlockState(p));
				if (id.startsWith("fission:") || id.contains("concrete") || id.equals("minecraft:fire")) {
					m.merge(id, 1, Integer::sum);
				}
			}
			return m;
		});
	}

	/** A used core: exchanged piece by piece from the racks. */
	private void used(VaultPlan plan, BlockPos desk) {
		State s;
		int[] fuel = {324, 0};
		this.burn(0.38, 0.66);
		this.context.waitTicks(40);
		for (int day = 0; day < 6; day++) {
			this.sprint(24000);
			s = this.state();
			fuel = this.fuel();
			this.check(s.well(), "used core, day " + (day + 1) + ": " + fuel[0] + " fresh and " + fuel[1] + " spent in store; " + s);
		}
		this.check(fuel[0] < 324 && fuel[0] + fuel[1] == 324, "refuelled by itself: " + (324 - fuel[0]) + " assemblies");
		Map<String, BlockPos> rooms = new java.util.LinkedHashMap<>();
		rooms.put("desk", desk);
		rooms.put("hall", this.hall(13, 0, -4));
		rooms.put("at the racks", this.hall(13, 0, -2));
		rooms.put("at the pipes", this.hall(15, 0, -3));
		rooms.put("at the turbine", this.hall(14, 0, -5));
		rooms.put("stairwell", this.at(plan.endZ() - 7, -16, 0));
		rooms.put("above the core", this.at(plan.endZ() - 23, -8, 0));
		rooms.put("room above", this.at(plan.endZ() - 23, -8, -7));
		rooms.put("atrium", this.at(plan.doorZ() + 15, 0, 3));
		Map<String, Float> doses = this.doses(rooms);
		// right at the racks one stands next to the basins with spent fuel: 1000 rads after an hour and a half
		float racks = doses.entrySet().stream().filter(e -> e.getKey().contains("racks")).map(Map.Entry::getValue).max(Float::compare).orElse(0F);
		float elsewhere = doses.entrySet().stream().filter(e -> !e.getKey().contains("racks")).map(Map.Entry::getValue).max(Float::compare).orElse(0F);
		this.check(elsewhere < 0.05 && racks < 0.25, "radiation, running with used fuel: " + text(doses));

		this.build_undo();
	}

	private void build_undo() {
		this.undo(this.before, "reactor");
		int left = this.sp.getServer().computeOnServer(server -> dev.radiation.world.RadiationTracker.sources().emitters.size());
		this.check(left == 0, "no radiation stays behind: " + left + " sources");
	}

	private void ground() {
		this.placeBuilder();
		// a chest with something in it where the vault is to go
		BlockPos chest = new BlockPos(3, this.builder.getY(), 14);
		this.sp.getServer().runOnServer(server -> {
			server.overworld().setBlock(chest, Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);
			((Container) server.overworld().getBlockEntity(chest)).setItem(5, new ItemStack(Items.DIAMOND, 7));
		});
		Map<BlockPos, BlockState> before = this.record();
		this.openMenu();
		VaultPlan plan = this.plan();
		this.check(plan.depth() == 0, "no depth left on the floor of the world: " + plan.depth());
		this.pressBuild();
		this.context.waitTicks(40);
		this.shot("in_the_way");
		this.check(this.context.computeOnClient(mc -> mc.gui.screen() instanceof VaultBuilderScreen) && this.changed(before) == 0, "asks before it builds over a chest");
		this.pressBuild();
		this.waitUntilBuilt(plan);
		this.inspect(plan, "ground", 5);
		this.undo(before, "ground");
		ItemStack back = this.sp.getServer().computeOnServer(server -> ((Container) server.overworld().getBlockEntity(chest)).getItem(5).copy());
		this.check(back.is(Items.DIAMOND) && back.getCount() == 7, "the chest is back with its contents: " + back);

		// nobody but operators
		this.operator(false);
		this.context.waitTicks(5);
		boolean allowed = this.sp.getServer().computeOnServer(server -> VaultConstruction.allowed(server.getPlayerList().getPlayers().get(0)));
		this.rightClickBuilder();
		boolean screen = this.context.computeOnClient(mc -> mc.gui.screen() != null);
		this.check(!allowed && !screen, "without operator rights: allowed " + allowed + ", menu opens " + screen);
		this.sp.getServer().runOnServer(server -> VaultConstruction.request(server.getPlayerList().getPlayers().get(0), this.builder, plan, false, true));
		this.context.waitTicks(40);
		this.check(this.changed(before) == 0, "nor does a request without the menu build anything");
	}

	private void build(String name, int roomsAtLeast) {
		this.placeBuilder();
		this.openMenu();
		this.shot(name + "_menu");
		this.build(this.plan(), name, Math.min(roomsAtLeast, 5));
	}

	private void build(VaultPlan plan, String name, int rooms) {
		this.reach = plan.endZ() + 4;
		this.down = plan.depth() + plan.below() + 2;
		// let the land settle where nobody has been yet (bushes that cannot stand drop sticks)
		for (int z : new int[]{this.reach / 3, this.reach * 3 / 4, 0}) {
			this.sp.getServer().runCommand("gamemode " + (z == 0 ? "creative" : "spectator") + " @a");
			this.sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).teleportTo(0.5, this.builder.getY(), z == 0 ? -1.8 : z));
			this.context.waitTicks(60);
		}
		Map<BlockPos, BlockState> before = this.record();
		this.before = before;
		this.openMenuAgain(plan);
		this.pressBuild();
		this.waitUntilBuilt(plan);
		this.check(this.items() == 0, "building drops nothing");
		this.inspect(plan, name, rooms);
		this.undo(before, name);
	}

	/** Builds the standard vault without the menu and returns the middle of each of its rooms (the first is the gear room). */
	private Map<String, BlockPos> raise() {
		this.placeBuilder();
		VaultPlan plan = this.standard(System.getProperty("radiation.scene").endsWith("_deep") ? Integer.getInteger("radiation.depth", 16) : 0);
		this.plan = plan;
		this.sp.getServer().runOnServer(server -> {
			ServerPlayer p = server.getPlayerList().getPlayers().get(0);
			p.teleportTo(0.5, this.builder.getY(), -1.8);
			VaultConstruction.request(p, this.builder, plan, false, true);
		});
		this.waitUntilBuilt(plan);
		Map<String, BlockPos> rooms = new java.util.LinkedHashMap<>();
		int i = 0;
		for (VaultPlan.Box b : plan.boxes()) {
			if (b.z0() > plan.doorZ()) {
				if (b.room() == null && b.x0() == -11) {
					continue;      // the core
				}
				int y = b.x0() == -5 ? 6 : -VaultPlan.PITCH * b.floor();
				rooms.put(i++ + "_" + (b.room() == null ? i == 1 ? "gear room" : "corridor" : b.room().name().toLowerCase(java.util.Locale.ROOT)),
						this.at((b.z0() + b.z1()) / 2, y, (b.x0() + b.x1()) / 2));
			}
		}
		return rooms;
	}

	private VaultPlan plan;

	/** The standard vault, or with more to it: {@code -PvaultPlan=floors3,spiral,reactor}. */
	private VaultPlan standard(int depth) {
		VaultPlan p = VaultPlan.standard(depth);
		String extra = System.getProperty("radiation.plan", "");
		Set<VaultPlan.Room> all = java.util.EnumSet.copyOf(p.rooms());
		if (extra.contains("reactor")) {
			all.add(VaultPlan.Room.REACTOR);
		}
		if (extra.contains("studio")) {
			all.add(VaultPlan.Room.STUDIO);
		}
		int floors = extra.contains("floors") ? extra.charAt(extra.indexOf("floors") + 6) - '0' : 1;
		return new VaultPlan(p.number(), depth, floors, extra.contains("spiral"), p.quarters(), true, extra.contains("computers"), all);
	}

	private BlockPos door() {
		return this.at(this.plan.doorZ(), 2, 0);
	}

	private void door(boolean open) {
		this.sp.getServer().runOnServer(server -> ((VaultDoorBlockEntity) server.overworld().getBlockEntity(this.door())).setOpen(open));
		this.context.waitTicks(200);
	}

	private Map<String, Float> doses(Map<String, BlockPos> rooms) {
		this.context.waitTicks(45);
		return this.sp.getServer().computeOnServer(server -> {
			Map<String, Float> m = new java.util.LinkedHashMap<>();
			rooms.forEach((n, p) -> m.put(n, dev.radiation.api.RadiationApi.exposureAt(server.overworld(), net.minecraft.world.phys.Vec3.atBottomCenterOf(p).add(0, 1, 0))));
			return m;
		});
	}

	private static String text(Map<String, Float> m) {
		StringBuilder b = new StringBuilder();
		m.forEach((k, v) -> b.append(k).append(String.format(java.util.Locale.ROOT, " %.5f, ", v)));
		return b.toString();
	}

	private static float worst(Map<String, Float> m) {
		return m.values().stream().max(Float::compare).orElse(0F);
	}

	// ------------------------------------------------------------------ computers, sensors, door lock, studio

	/** Looks at everything on the network and writes it down. */
	private static final String PROBE = """
			sleep(3)
			local out = {}
			for _, n in ipairs(peripheral.getNames()) do
			  local t = peripheral.getType(n)
			  local p = { type = t }
			  for _, m in ipairs { "getLabel", "isOutside", "getRadiation", "getStatus", "getNetwork", "getPower", "getWeather", "getContacts", "getStored" } do
			    local ok, v = pcall(peripheral.call, n, m)
			    if ok then p[m] = v end
			  end
			  out[n] = p
			end
			local f = fs.open("/out.json", "w") f.write(textutils.serialiseJSON(out)) f.close()
			while not fs.exists("/go") do sleep(0.5) end
			for _, n in ipairs(peripheral.getNames()) do
			  if peripheral.getType(n) == "radio" then
			    if not peripheral.call(n, "getStatus").broadcast then peripheral.call(n, "setMessage", "CQ CQ VAULT", 15) end
			    peripheral.call(n, "setOnAir", true)
			  end
			end
			""";

	private java.nio.file.Path disk(int id) {
		return this.sp.getServer().computeOnServer(server -> server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("computercraft/computer/" + id));
	}

	/** The computers in the vault by label. */
	private Map<String, BlockPos> terminals() {
		return this.sp.getServer().computeOnServer(server -> {
			Map<String, BlockPos> m = new TreeMap<>();
			ServerLevel l = server.overworld();
			for (BlockPos p : BlockPos.betweenClosed(this.builder.offset(-30, -this.plan.depth() - this.plan.below(), -4), this.builder.offset(30, 12, this.plan.endZ() + 6))) {
				if (id(l.getBlockState(p)).equals("computercraft:computer_advanced")) {
					m.put(l.getBlockEntity(p).saveWithoutMetadata(l.registryAccess()).getStringOr("Label", "?").replaceAll("^Vault \\d+ ", ""), p.immutable());
				}
			}
			return m;
		});
	}

	private BlockPos find(String block) {
		return this.sp.getServer().computeOnServer(server -> {
			for (BlockPos p : BlockPos.betweenClosed(this.builder.offset(-30, -this.plan.depth() - this.plan.below(), -4), this.builder.offset(30, 60, this.plan.endZ() + 12))) {
				if (id(server.overworld().getBlockState(p)).equals(block)) {
					return p.immutable();
				}
			}
			return null;
		});
	}

	private static String id(BlockState s) {
		return BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString();
	}

	private VaultDoorBlockEntity doorEntity(ServerLevel l) {
		return (VaultDoorBlockEntity) l.getBlockEntity(this.door());
	}

	private boolean locked() {
		return this.sp.getServer().computeOnServer(server -> this.doorEntity(server.overworld()).isLocked());
	}

	private void use(BlockPos p) {
		this.use(p, "creative");
	}

	private void use(BlockPos p, String mode) {
		this.sp.getServer().runCommand("gamemode " + mode + " @a");
		this.sp.getServer().runOnServer(server -> {
			ServerLevel l = server.overworld();
			Direction d = l.getBlockState(p).getOptionalValue(BlockStateProperties.HORIZONTAL_FACING).orElse(Direction.NORTH);
			double y = l.getBlockState(p).is(VaultBlocks.VAULT_CONSOLE) || l.getBlockState(p.below()).getCollisionShape(l, p.below()).isEmpty() ? p.getY() : p.getY() - 1;
			if (!l.getBlockState(p.relative(d)).getCollisionShape(l, p.relative(d)).isEmpty()) {
				d = d.getOpposite();
			}
			if (!l.getBlockState(BlockPos.containing(p.getX(), y - 1, p.getZ()).relative(d)).isAir()) {
				server.getPlayerList().getPlayers().get(0).teleportTo(p.getX() + 0.5 + 1.6 * d.getStepX(), y, p.getZ() + 0.5 + 1.6 * d.getStepZ());
			}
		});
		this.context.waitTicks(10);
		if (this.context.computeOnClient(mc -> mc.level.getBlockState(p).is(VaultBlocks.DESTRUCT_CONSOLE))) {
			this.context.runOnClient(mc -> mc.player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
					new net.minecraft.world.phys.Vec3(p.getX() + 0.5, p.getY() + 0.25, p.getZ() + 0.5)));      // it is low
		} else {
			this.context.getInput().lookAt(p);
		}
		this.context.waitTicks(5);
		this.context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
		this.context.waitTicks(15);
	}

	private void key(int... keys) {
		for (int k : keys) {
			this.context.getInput().pressKey(k);
			this.context.waitTicks(4);
		}
		this.context.waitTicks(15);
	}

	private void closeScreen() {
		this.context.runOnClient(mc -> {
			if (mc.gui.screen() != null) {
				mc.gui.screen().onClose();
			}
		});
		this.context.waitTicks(5);
	}

	private void computers() {
		this.raise();
		this.check(VaultConstruction.lastUnknown == 0, "every block is known and no wiring cuts another: " + VaultConstruction.lastUnknown);
		this.check(VaultConstruction.lastDropped == 0, "everything holds: " + VaultConstruction.lastDropped);
		int up = InputConstants.KEY_UP, down = InputConstants.KEY_DOWN, enter = InputConstants.KEY_RETURN, back = InputConstants.KEY_BACKSPACE;
		this.context.waitTicks(200);
		Map<String, BlockPos> terminals = this.terminals();
		this.check(terminals.size() >= (this.plan.reactor() ? 6 : 5), "terminals: " + terminals);
		int probe = this.sp.getServer().computeOnServer(server -> {
			int id = dev.radiation.computer.ComputerSetup.create(server, PROBE);
			BlockPos p = this.at(this.plan.doorZ() - 4, 0, -4);
			System.out.println("[vault-builder] the probe replaces " + id(server.overworld().getBlockState(p)));
			server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "setblock " + p.getX() + " " + p.getY() + " " + p.getZ()
					+ " computercraft:computer_advanced[facing=north]{ComputerId:" + id + ",On:1b}");
			return id;
		});
		this.context.waitTicks(160);
		java.nio.file.Path disk = this.disk(probe);
		try {
			var all = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(disk.resolve("out.json"))).getAsJsonObject();
			Map<String, Integer> types = new TreeMap<>();
			Map<String, String> sensors = new TreeMap<>();
			for (var e : all.entrySet()) {
				var o = e.getValue().getAsJsonObject();
				types.merge(o.get("type").getAsString(), 1, Integer::sum);
				if (o.has("isOutside")) {
					sensors.merge(o.get("getLabel").getAsString(), o.get("type").getAsString().replace("_sensor", "") + (o.has("getRadiation") ? " " + o.get("getRadiation") : "")
							+ (o.get("isOutside").getAsBoolean() ? " out" : ""), (a, b) -> a + " + " + b);
				} else if (o.has("getStatus") || o.has("getNetwork") || o.has("getPower")) {
					System.out.println("[vault-builder]   " + e.getKey() + " " + o);
				}
			}
			System.out.println("[vault-builder]   sensors " + sensors);
			boolean all5 = this.plan.reactor();
			this.check(types.getOrDefault("radiation_sensor", 0) >= 5 && types.containsKey("weather_sensor") && types.containsKey("seismic_sensor") && types.getOrDefault("motion_sensor", 0) >= 2
					&& types.containsKey("vault_door") && sensors.containsKey("AIRLOCK") && types.containsKey("monitor") && types.containsKey("grid_storage") && types.containsKey("water_purifier")
					&& types.getOrDefault("radio", 0) == 3 && (!all5 || types.containsKey("fission_reactor") && types.containsKey("power_diode")), "on the network: " + types);
		} catch (Exception e) {
			this.check(false, "the probe wrote nothing: " + e);
		}

		// what it looks like
		int zd = this.plan.doorZ();
		if (this.plan.spiral()) {
			BlockPos puddle = this.sp.getServer().computeOnServer(server -> {
				for (BlockPos p : BlockPos.betweenClosed(this.at(0, -1, -3), this.at(zd - 3, 1, 3))) {
					if (server.overworld().getBlockState(p).is(Blocks.WATER)) {
						return p.immutable();
					}
				}
				return null;
			});
			this.view("pc_spiral_up", puddle.getX() + 0.5, puddle.getY(), puddle.getZ() + 0.5, puddle.offset(1, 9, 1));
			this.view("pc_spiral_down", puddle.getX() + 0.5, puddle.getY() + this.plan.depth(), puddle.getZ() + 0.5, puddle.offset(0, 4, 1));
			this.view("pc_spiral_side", puddle.getX() + 0.5, puddle.getY() + 5, puddle.getZ() + 0.5, puddle.offset(3, 1, 3));
		}
		this.inside("pc_gate", zd - 1, 0, 2, zd - 3, 1, -4);
		this.inside("pc_gear", zd + 2, 0, 1, zd + 8, 1, -1);
		this.inside("pc_sensors", zd + 3, 0, 2, zd + 5, 2, -9);
		this.inside("pc_board_close", zd + 15, 3, 0, zd + 10, 5, 0);
		this.inside("pc_board", zd + 22, 2, 0, zd + 10, 5, 0);
		BlockPos post = this.find("radiation:weather_sensor");
		this.view("pc_post", post.getX() + 6, post.getY() + 1, post.getZ() - 5, post);
		BlockPos mast = this.find("hamradio:collinear");
		if (mast != null) {
			this.view("pc_antennas", mast.getX() + (mast.getX() > this.builder.getX() ? 18 : -18), mast.getY() + 3, mast.getZ() - 18, mast.below(2));
		}
		BlockPos portal = this.at(1, this.plan.depth() + 1, -3);
		this.view("pc_portal", this.builder.getX() - 1, this.builder.getY(), this.builder.getZ() - 2, portal);
		BlockPos rig = this.sp.getServer().computeOnServer(server -> {
			for (BlockPos p : BlockPos.betweenClosed(this.builder.offset(-30, -this.plan.depth(), 0), this.builder.offset(30, 2, this.plan.endZ()))) {
				if (id(server.overworld().getBlockState(p)).equals("hamradio:vu_transceiver")) {
					return p.immutable();
				}
			}
			return null;
		});
		this.check(rig != null, "the studio has a transceiver");
		if (rig != null) {
			int side = rig.getX() > this.builder.getX() ? -1 : 1;
			this.view("pc_studio", rig.getX() + 0.5 + side * 7, rig.getY() - 1, rig.getZ() + 2.5, rig.above());
			this.view("pc_studio_left", rig.getX() + 0.5 + side * 5, rig.getY() - 1, rig.getZ() + 0.5, rig.offset(0, 1, -3));
			this.view("pc_studio_right", rig.getX() + 0.5 + side * 5, rig.getY() - 1, rig.getZ() + 0.5, rig.offset(0, 1, 3));
			this.sp.getServer().runOnServer(server -> StudioCheck.radios(server.overworld(), rig, this::check));
		}

		// with the keyboard: seal the vault
		BlockPos overseer = terminals.get("overseer");
		this.use(overseer);
		this.shot("pc_menu");
		this.key(enter);
		this.shot("pc_overview");
		this.key(back, down, enter);
		this.shot("pc_door");
		this.key(down, enter);
		this.shot("pc_locked");
		this.check(this.locked(), "locked from the overseer's terminal");
		this.closeScreen();
		BlockPos console = this.sp.getServer().computeOnServer(server -> {
			for (BlockPos p : BlockPos.betweenClosed(this.at(zd, 0, -9), this.at(zd + 9, 3, 9))) {
				if (server.overworld().getBlockState(p).is(VaultBlocks.VAULT_CONSOLE)) {
					return p.immutable();
				}
			}
			return null;
		});
		this.use(console, "survival");
		this.context.waitTicks(3);
		this.shot("pc_console_refuses");
		this.context.waitTicks(40);
		this.check(this.locked() && !this.sp.getServer().computeOnServer(server -> this.doorEntity(server.overworld()).isOpen()), "the console does not open a locked door");
		this.sp.getServer().runCommand("gamemode creative @a");

		this.sp.getServer().runOnServer(server -> ((VaultDoorBlockEntity) server.overworld().getBlockEntity(this.door())).toggle());
		this.context.waitTicks(5);
		this.check(!this.sp.getServer().computeOnServer(server -> this.doorEntity(server.overworld()).isOpen()), "nor does redstone");

		// a code, set at the door, asked for at the gate; "SET ACCESS CODE" is the third
		BlockPos door = terminals.get("door");
		this.use(door);
		this.key(down, enter, down, down, enter);
		this.context.getInput().typeChars("1337");
		this.context.waitTicks(5);
		this.shot("pc_code");
		this.key(enter);
		this.check(this.sp.getServer().computeOnServer(server -> this.doorEntity(server.overworld()).isCode("1337")), "the code is set");
		this.closeScreen();
		BlockPos gate = terminals.get("gate");
		this.use(gate);
		this.shot("pc_gate_menu");
		this.key(enter);
		this.key(down, enter);
		this.context.getInput().typeChars("1234");
		this.key(enter);
		this.shot("pc_gate_refused");
		this.check(this.locked(), "the wrong code does not unlock");
		this.key(enter);
		this.context.getInput().typeChars("1337");
		this.key(enter);
		this.check(!this.locked(), "the right code unlocks");
		// Ctrl+T does not end the terminal outside
		this.context.getInput().holdControl();
		this.context.getInput().holdKeyFor(InputConstants.KEY_T, 30);
		this.context.getInput().releaseControl();
		this.context.waitTicks(20);
		this.shot("pc_gate_terminate");
		this.closeScreen();

		// pages
		this.use(overseer);
		for (String page : new String[]{"radiation", "surface", "security", "power", "reactor", "water", "radio", "log", "system"}) {
			if (!page.equals("radiation") || true) {
				int n = List.of("overview", "door", "radiation", "surface", "security", "power", "reactor", "water", "radio", "log", "system").indexOf(page);
				this.key(back);
				for (int i = 0; i < n; i++) {
					this.context.getInput().pressKey(down);
					this.context.waitTicks(1);
				}
				this.key(enter);
				this.shot("pc_page_" + page);
			}
		}
		this.closeScreen();
		// auto-seal is the last but one on the door's page
		this.use(overseer);
		this.key(back, down, enter, up, up, enter);
		this.shot("pc_autoseal");
		this.closeScreen();
		this.context.waitTicks(40);
		this.check(!this.locked(), "not sealed without a reason");
		this.sp.getServer().runOnServer(server -> server.overworld().explode(null, this.builder.getX() + 30, this.builder.getY() + 2, this.builder.getZ() + 20, 4,
				net.minecraft.world.level.Level.ExplosionInteraction.NONE));
		this.context.waitTicks(40);
		this.check(!this.locked(), "a small blast does not seal it");
		this.sp.getServer().runOnServer(server -> dev.radiation.api.RadiationApi.addSource(server.overworld(), "test",
				new net.minecraft.world.phys.Vec3(this.builder.getX(), this.builder.getY() + 5, this.builder.getZ() + 20), 20, 200, dev.radiation.api.RadiationApi.Falloff.CONSTANT, true));
		this.context.waitTicks(120);
		this.check(this.locked(), "radiation outside seals the vault");
		this.inside("pc_alarm_board", zd + 22, 2, 0, zd + 10, 5, 0);
		this.use(overseer);
		this.key(back, up, up, enter);
		this.shot("pc_log_after");
		this.closeScreen();
		this.forget();

		// on the air
		try {
			java.nio.file.Files.writeString(disk.resolve("go"), "");
		} catch (java.io.IOException e) {
			this.check(false, e.toString());
		}
		if (rig != null) {
			this.context.waitTicks(200);
			this.sp.getServer().runOnServer(server -> StudioCheck.onAir(server.overworld(), rig, this::check));
			this.view("pc_studio_on_air", rig.getX() + 0.5 + (rig.getX() > this.builder.getX() ? -7 : 7), rig.getY() - 1, rig.getZ() + 2.5, rig.above());
		}
	}

	private void shield() {
		Map<String, BlockPos> rooms = this.raise();
		int end = this.plan.endZ();
		this.check(this.sp.getServer().computeOnServer(server -> rooms.values().stream().noneMatch(p ->
				server.overworld().getHeight(Heightmap.Types.MOTION_BLOCKING, p.getX(), p.getZ()) <= p.getY() + 2)), "the roof counts as a roof (rain, lightning)");
		BlockPos mid = this.builder.offset(0, 0, end / 2);
		Map<String, BlockPos> out = Map.of("outside", this.sp.getServer().computeOnServer(server ->
				new BlockPos(40, server.overworld().getHeight(Heightmap.Types.MOTION_BLOCKING, 40, end / 2), end / 2)));
		var r = new Object() {
			void source(String name, double rads, double radius, boolean shielded, double x, double y, double z) {
				VaultBuilderTour.this.sp.getServer().runOnServer(server -> dev.radiation.api.RadiationApi.addSource(server.overworld(), name,
						new net.minecraft.world.phys.Vec3(x, y, z), (float) rads, (float) radius, dev.radiation.api.RadiationApi.Falloff.CONSTANT, shielded));
			}
		};
		// fallout of a Tsar's ground zero, 250 rad/s everywhere
		r.source("nuke_tsar_0_0", 250, 400, false, mid.getX(), mid.getY(), mid.getZ());
		Map<String, Float> closed = this.doses(rooms);
		Map<String, Float> outside = this.doses(out);
		this.check(worst(outside) > 200 && worst(closed) < 0.25, "ground zero, door closed: outside " + text(outside) + "inside " + text(closed));
		this.door(true);
		Map<String, Float> open = this.doses(rooms);
		this.check(this.depth > 0 ? worst(open) < 0.25 : open.get("0_gear room") > 10 * closed.get("0_gear room"), "ground zero, door open: " + text(open));
		this.door(false);
		Map<String, Float> again = this.doses(rooms);
		this.check(worst(again) < 0.25, "ground zero, door closed again: " + text(again));
		// a hole in the roof of the last room
		String last = rooms.keySet().stream().reduce((a, b) -> b).orElseThrow();
		BlockPos hole = rooms.get(last);
		Map<BlockPos, BlockState> cut = this.sp.getServer().computeOnServer(server -> {
			Map<BlockPos, BlockState> m = new HashMap<>();
			for (BlockPos p : BlockPos.betweenClosed(hole.offset(-1, 3, -1), hole.offset(1, 60, 1))) {
				m.put(p.immutable(), server.overworld().getBlockState(p));
				server.overworld().setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
			}
			return m;
		});
		Map<String, Float> holed = this.doses(rooms);
		this.check(holed.get(last) > 20 * again.get(last) + 0.01, "a hole in the roof of " + last + " lets it in: " + text(holed));
		this.sp.getServer().runOnServer(server -> cut.forEach((p, s) -> server.overworld().setBlock(p, s, Block.UPDATE_CLIENTS)));
		this.forget();
		// the same lying in the ground (Radiation 1.19)
		this.sp.getServer().runOnServer(server -> dev.radiation.api.RadiationApi.groundZero(server.overworld(),
				new net.minecraft.world.phys.Vec3(mid.getX(), mid.getY(), mid.getZ()), "tsar", 250, 1000));
		this.context.waitTicks(100);      // until it has settled on the land
		closed = this.doses(rooms);
		outside = this.doses(out);
		// deep water keeps to itself what is in it
		float there = this.sp.getServer().computeOnServer(server -> dev.radiation.api.RadiationApi.contaminationAt(server.overworld(), out.get("outside").below()));
		boolean sea = this.sp.getServer().computeOnServer(server -> server.overworld().getBlockState(out.get("outside").below()).is(Blocks.WATER));
		this.check((sea ? there : worst(outside)) > 180 && worst(closed) < 0.25, "ground zero in the ground, door closed: outside " + (sea ? "in the water " + there + ", above " : "") + text(outside) + "inside " + text(closed));
		this.door(true);
		open = this.doses(rooms);
		this.check(this.depth > 0 ? worst(open) < 0.25 : open.get("0_gear room") > closed.get("0_gear room"), "ground zero in the ground, door open: " + text(open));
		this.door(false);
		this.sp.getServer().runOnServer(server -> dev.radiation.world.Contamination.clear(server.overworld(), mid, 2000));
		// a zone over everything
		this.sp.getServer().runOnServer(server -> {
			var zone = new dev.radiation.world.RadiationSources.Zone();
			zone.name = "everything";
			zone.dimension = "minecraft:overworld";
			zone.minX = zone.minZ = -300;
			zone.maxX = zone.maxZ = 300;
			zone.minY = this.builder.getY() - 40;
			zone.maxY = 300;
			zone.rads = 100;
			dev.radiation.world.RadiationTracker.sources().zones.add(zone);
			dev.radiation.world.RadiationTracker.sources().markDirty();
		});
		closed = this.doses(rooms);
		outside = this.doses(out);
		this.check(worst(outside) > 99 && worst(closed) < 0.3, "zone of 100 rad/s: outside " + text(outside) + "inside " + text(closed));
		this.forget();
		// a cloud right over it, and a melted core beside it
		r.source("radioactive_cloud", 100, 300, true, mid.getX() + 5, mid.getY() + 60, mid.getZ());
		closed = this.doses(rooms);
		this.check(worst(closed) < 0.1, "a cloud of 100 rad/s overhead: outside " + text(this.doses(out)) + "inside " + text(closed));
		this.forget();
		this.sp.getServer().runOnServer(server -> dev.radiation.api.RadiationApi.setEmitter(server.overworld(), new BlockPos(18, this.builder.getY(), end / 2), 10000, 96));
		closed = this.doses(rooms);
		this.check(worst(closed) < 0.1, "10,000 rad/s at one metre, right outside the wall: inside " + text(closed));
		this.forget();

		// explosives on the hull and on the door
		Map<BlockPos, BlockState> before = this.hull();
		for (int z = 4; z <= end; z += 9) {
			for (int x : new int[]{-16, 0, 16}) {
				int fz = z, fx = x;
				this.sp.getServer().runOnServer(server -> {
					ServerLevel l = server.overworld();
					int top = l.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, fx, fz);
					l.explode(null, fx + 0.5, top + 0.5, fz + 0.5, 10, net.minecraft.world.level.Level.ExplosionInteraction.TNT);
				});
				this.context.waitTicks(2);
			}
		}
		for (int i = 0; i < 5; i++) {
			this.sp.getServer().runOnServer(server -> server.overworld().explode(null, this.door().getX() + 0.5, this.door().getY(), this.door().getZ() - 2, 10,
					net.minecraft.world.level.Level.ExplosionInteraction.TNT));
			this.context.waitTicks(2);
		}
		this.context.waitTicks(40);
		this.compare(before, "explosions of power 10 all over the hull and at the door");
		this.inspectShot("shield");
	}

	private void forget() {
		this.sp.getServer().runOnServer(server -> {
			var s = dev.radiation.world.RadiationTracker.sources();
			s.zones.clear();
			s.sources.clear();
			for (var e : java.util.List.copyOf(s.emitters)) {
				s.removeEmitter(e.key());
			}
			s.markDirty();
		});
	}

	/** Everything from the door on: walls, fittings and furniture. */
	private Map<BlockPos, BlockState> hull() {
		return this.sp.getServer().computeOnServer(server -> {
			Map<BlockPos, BlockState> m = new HashMap<>();
			for (BlockPos p : BlockPos.betweenClosed(this.at(this.plan.doorZ(), -this.plan.below() + 2, -12), this.at(this.plan.endZ() + 1, this.plan.height() - 1, 12))) {
				BlockState s = server.overworld().getBlockState(p);
				if (!s.isAir() && BuiltInRegistries.BLOCK.getKey(s.getBlock()).getNamespace().matches("radiation|gridworks")) {
					m.put(p.immutable(), s);
				}
			}
			return m;
		});
	}

	private void compare(Map<BlockPos, BlockState> before, String what) {
		this.sp.getServer().runOnServer(server -> {
			// what went, as a map per level: z along, x across
			Map<Integer, int[]> levels = new TreeMap<>();
			before.forEach((p, s) -> {
				if (server.overworld().getBlockState(p).getBlock() != s.getBlock()) {
					int[] n = levels.computeIfAbsent(p.getY() - this.builder.getY() + this.depth, k -> new int[]{0, 999, -999, 999, -999});
					n[0]++;
					n[1] = Math.min(n[1], p.getZ());
					n[2] = Math.max(n[2], p.getZ());
					n[3] = Math.min(n[3], p.getX());
					n[4] = Math.max(n[4], p.getX());
				}
			});
			levels.forEach((y, n) -> System.out.println("[vault-builder]   level " + y + ": " + n[0] + " lost, z " + n[1] + ".." + n[2] + ", x " + n[3] + ".." + n[4]));
		});
		int gone = this.sp.getServer().computeOnServer(server -> {
			int n = 0;
			for (var e : before.entrySet()) {
				BlockState now = server.overworld().getBlockState(e.getKey());
				if (now.getBlock() != e.getValue().getBlock() && n++ < 8) {
					System.out.println("[vault-builder]   lost: " + e.getValue().getBlock() + " -> " + now.getBlock() + " at z " + (e.getKey().getZ() - this.builder.getZ())
							+ ", y " + (e.getKey().getY() - this.builder.getY() + this.depth) + ", x " + (this.builder.getX() - e.getKey().getX()));
				}
			}
			return n;
		});
		this.check(gone == 0, what + ": " + gone + " of " + before.size() + " blocks of the vault lost");
	}

	private void inspectShot(String name) {
		this.view(name + "_outside", 45, this.builder.getY() + 30, -15, this.builder.offset(0, 0, this.plan.endZ() / 2));
		this.inside(name + "_atrium", this.plan.doorZ() + 10, 0, 7, this.plan.doorZ() + 23, 4, -4);
	}

	private void blast(String spec) {
		String[] a = spec.split(",");
		int nx = Integer.parseInt(a[1]), nz = Integer.parseInt(a[2]);
		Map<String, BlockPos> rooms = this.raise();
		this.sp.getServer().runOnServer(server -> {
			this.doorEntity(server.overworld()).setAuto(false);      // the player stands right behind it
			this.doorEntity(server.overworld()).setOpen(false);
		});
		this.context.waitTicks(200);
		Map<BlockPos, BlockState> before = this.hull();
		Map<String, net.minecraft.world.entity.LivingEntity> people = new java.util.LinkedHashMap<>();
		BlockPos zero = this.sp.getServer().computeOnServer(server -> new BlockPos(nx, server.overworld().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, nx, nz), nz));
		this.sp.getServer().runOnServer(server -> {
			ServerLevel l = server.overworld();
			rooms.forEach((n, p) -> {
				if (l.noCollision(new AABB(p).contract(0.1, 0, 0.1).expandTowards(0, 0.9, 0))) {      // not in the stairs
					people.put(n, this.villager(l, p));
				}
			});
			BlockPos o = new BlockPos(nx + 12, 0, nz);
			people.put("outside", this.villager(l, o.atY(l.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, o.getX(), o.getZ()))));
			ServerPlayer player = server.getPlayerList().getPlayers().get(0);
			player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
			BlockPos g = rooms.values().iterator().next();
			player.teleportTo(g.getX() + 0.5, g.getY(), g.getZ() + 0.5);
		});
		this.context.waitTicks(40);
		this.sp.getServer().runOnServer(server -> {
			try {
				Class<?> type = Class.forName("net.antwire.redbutton.missile.MissileType");
				Object warhead = null;
				for (Object t : type.getEnumConstants()) {
					if (type.getMethod("id").invoke(t).equals(a[0])) {
						warhead = t;
					}
				}
				Class.forName("net.antwire.redbutton.missile.Warheads").getMethod("detonate", ServerLevel.class, type, net.minecraft.world.phys.Vec3.class,
						net.minecraft.world.phys.Vec3.class, net.minecraft.world.entity.Entity.class, net.minecraft.world.entity.Entity.class)
						.invoke(null, server.overworld(), warhead, net.minecraft.world.phys.Vec3.atBottomCenterOf(zero), new net.minecraft.world.phys.Vec3(0, -1, 0), null, null);
			} catch (ReflectiveOperationException e) {
				throw new RuntimeException(e);
			}
		});
		this.context.waitTicks(500);
		StringBuilder b = new StringBuilder();
		boolean[] ok = {true};
		this.sp.getServer().runOnServer(server -> {
			people.forEach((n, v) -> {
				boolean fine = v.isAlive() && v.getHealth() >= v.getMaxHealth() && !v.isOnFire();
				b.append(n).append(v.isAlive() ? String.format(java.util.Locale.ROOT, " %.0f/%.0f, ", v.getHealth(), v.getMaxHealth()) : " dead, ");
				if (v.getLastDamageSource() != null && !n.equals("outside")) {
					b.append("(").append(v.getLastDamageSource().getMsgId()).append(") ");
				}
				ok[0] &= n.equals("outside") ? !v.isAlive() || !a[0].startsWith("nuke") : fine;
			});
			ServerPlayer p = server.getPlayerList().getPlayers().get(0);
			float rads = dev.radiation.api.RadiationApi.getRads(p);
			b.append("player ").append(p.getHealth()).append(" hearts/2, ").append(rads).append(" rads");
			ok[0] &= p.getHealth() >= 20 && rads < 5;
		});
		this.check(ok[0], spec + ", everyone inside unhurt, outside dead: " + b);
		this.compare(before, spec);
		Map<String, Float> after = this.doses(rooms);
		this.check(worst(after) < 0.25, "radiation inside afterwards: " + text(after));
		this.inspectShot("blast");
	}

	private net.minecraft.world.entity.LivingEntity villager(ServerLevel l, BlockPos p) {
		var v = net.minecraft.world.entity.EntityTypes.VILLAGER.create(l, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
		v.setNoAi(true);
		v.setPersistenceRequired();
		v.snapTo(p.getX() + 0.5, p.getY(), p.getZ() + 0.5, 0, 0);
		l.addFreshEntity(v);
		return v;
	}

	// ------------------------------------------------------------------ steps

	private void placeBuilder() {
		this.context.getInput().lookAt(this.builder.below());
		this.context.waitTicks(5);
		this.context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
		this.context.waitTicks(10);
		BlockState s = this.sp.getServer().computeOnServer(server -> server.overworld().getBlockState(this.builder));
		this.check(s.getBlock() instanceof VaultBuilderBlock && VaultBuilderBlock.forward(s) == Direction.SOUTH, "placed, facing the player: " + s);
		this.shot("block");
	}

	private void rightClickBuilder() {
		this.sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).teleportTo(0.5, this.builder.getY(), -1.8));
		this.context.waitTicks(10);
		this.context.getInput().lookAt(this.builder);
		this.context.waitTicks(5);
		this.context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_RIGHT);
		this.context.waitTicks(10);
	}

	private void operator(boolean on) {
		this.sp.getServer().runOnServer(server -> ((net.minecraft.client.server.IntegratedServer) server).setWorldAllowCommands(on));
	}

	private void openMenu() {
		this.rightClickBuilder();
		this.check(this.context.computeOnClient(mc -> mc.gui.screen() instanceof VaultBuilderScreen), "a right-click opens the menu");
	}

	/** The menu closes on a journey; it opens with the standard plan, or with the one that was sent before. */
	private void openMenuAgain(VaultPlan plan) {
		this.context.runOnClient(mc -> mc.gui.setScreen(new VaultBuilderScreen(new dev.radiation.network.VaultBuilderStatePayload(this.builder, plan, 300,
				FabricLoader.getInstance().isModLoaded("gridworks"), FabricLoader.getInstance().isModLoaded("fission"),
				FabricLoader.getInstance().isModLoaded("hamradio"), FabricLoader.getInstance().isModLoaded("computercraft"), false, 0))));
		this.context.waitTicks(3);
	}

	private VaultPlan plan() {
		return this.context.computeOnClient(mc -> ((VaultBuilderScreen) mc.gui.screen()).plan());
	}

	/** Moves the mouse to a point of the menu (from its top left corner). */
	private void move(int x, int y) {
		double[] p = this.context.computeOnClient(mc -> {
			double scale = mc.getWindow().getGuiScale();
			return new double[]{((mc.gui.screen().width - VaultBuilderScreen.W) / 2 + x) * scale, ((mc.gui.screen().height - VaultBuilderScreen.H) / 2 + y) * scale};
		});
		this.context.getInput().setCursorPos(p[0], p[1]);
		this.context.waitTicks(2);
	}

	private void click(int x, int y) {
		this.move(x, y);
		this.context.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
		this.context.waitTicks(2);
	}

	private void pressBuild() {
		this.click(230, VaultBuilderScreen.H - 14);
	}

	private BlockPos at(int z, int y, int x) {
		return this.builder.offset(-x, y - this.depth, z);
	}

	private void waitUntilBuilt(VaultPlan plan) {
		this.depth = plan.depth();
		VaultConstruction.lastDropped = -1;
		long t = System.nanoTime();
		for (int i = 0; i < 200 && VaultConstruction.lastDropped < 0; i++) {
			this.context.waitTicks(10);
			if (i > 5 && VaultConstruction.lastDropped < 0 && this.sp.getServer().computeOnServer(server -> VaultConstruction.idle())) {
				this.shot("refused");
				throw new AssertionError("the vault was not built: " + plan);
			}
		}
		this.check(VaultConstruction.lastDropped == 0 && VaultConstruction.lastUnknown == 0, "built in " + (System.nanoTime() - t) / 1_000_000 + " ms; fittings without hold "
				+ VaultConstruction.lastDropped + ", unknown blocks " + VaultConstruction.lastUnknown);
		this.context.waitTicks(60);
	}

	private void inspect(VaultPlan plan, String name, int rooms) {
		boolean grid = FabricLoader.getInstance().isModLoaded("gridworks");
		int end = plan.endZ();
		// lamps (those far from every player stay as they are, so stand in the middle)
		this.sp.getServer().runCommand("gamemode spectator @a");
		BlockPos middle = this.at(end * 2 / 3, 1, 0);
		this.sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).teleportTo(middle.getX() + 0.5, middle.getY(), middle.getZ() + 0.5));
		this.context.waitTicks(80);
		Map<String, int[]> lamps = this.sp.getServer().computeOnServer(server -> {
			Map<String, int[]> m = new TreeMap<>();
			for (BlockPos p : BlockPos.betweenClosed(this.at(1, -plan.below(), -13), this.at(end + 2, 14 + this.depth, 13))) {
				BlockState s = server.overworld().getBlockState(p);
				String id = BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString();
				if (id.startsWith("gridworks:") && s.hasProperty(BlockStateProperties.LIT)) {
					int[] n = m.computeIfAbsent(id, k -> new int[2]);
					n[s.getValue(BlockStateProperties.LIT) ? 0 : 1]++;
					if (!s.getValue(BlockStateProperties.LIT) && !id.equals("gridworks:generator")) {
						System.out.println("[vault-builder]   dark: " + id + " at z " + (p.getZ() - this.builder.getZ()) + ", y " + (p.getY() - this.builder.getY() + this.depth)
								+ ", x " + (this.builder.getX() - p.getX()));
					}
				} else if (id.equals("radiation:vault_light_panel")) {
					m.computeIfAbsent(id, k -> new int[2])[0]++;
				}
			}
			return m;
		});
		StringBuilder b = new StringBuilder();
		lamps.forEach((k, v) -> b.append(k).append(' ').append(v[0]).append('/').append(v[0] + v[1]).append("  "));
		boolean allLit = lamps.entrySet().stream().allMatch(e -> e.getKey().equals("gridworks:generator") || e.getValue()[1] == 0);
		this.check(allLit && lamps.containsKey("gridworks:light_panel") == grid && (grid || lamps.containsKey("radiation:vault_light_panel")), "lamps lit: " + b);
		if (grid) {
			String water = this.sp.getServer().computeOnServer(server -> {
				for (BlockPos p : BlockPos.betweenClosed(this.at(1, -plan.below(), -13), this.at(end, 1, 13))) {
					if (server.overworld().getBlockEntity(p) instanceof dev.radiation.purifier.WaterPurifierBlockEntity be) {
						return "tank " + be.tank();
					}
				}
				return "none";
			});
			this.check(water.startsWith("tank") && !water.equals("tank 0"), "the water purifier pumps (that takes power): " + water);
		}
		// on foot from in front of the block into every room
		Set<BlockPos> walked = this.sp.getServer().computeOnServer(server -> this.walk(server.overworld(), end));
		int reached = 0;
		StringBuilder missing = new StringBuilder();
		for (VaultPlan.Box box : plan.boxes()) {
			boolean up = box.room() == VaultPlan.Room.OVERSEER && plan.officeUpstairs();
			if (box.room() == null && box.x0() == -11) {
				continue;      // the core: nobody is to get there
			}
			boolean ok = false;
			for (int z = box.z0(); z <= box.z1(); z++) {
				for (int x = box.x0(); x <= box.x1(); x++) {
					ok |= walked.contains(this.at(z, up ? 6 : -VaultPlan.PITCH * box.floor(), x));
				}
			}
			if (ok && box.room() != null) {
				reached++;
			} else if (!ok && !(box.room() == null && box.z0() == 2)) {
				missing.append(box).append(' ');
			}
		}
		this.check(missing.isEmpty() && reached >= rooms, reached + " rooms can be walked to; not: " + missing);
		if (plan.spiral()) {
			this.spiral(plan);
			this.view(name + "_spiral_top", 0.5, this.builder.getY() + 1, 2.5, this.builder.offset(0, -6, 6));
			this.inside(name + "_spiral_bottom", 7, 0, 2, 5, -1, 0);
			this.view(name + "_spiral_up", 0.5, this.builder.getY() - plan.depth(), 5.5, this.builder.offset(0, 0, 6));
			this.view(name + "_spiral_middle", 0.5, this.builder.getY() - plan.depth() + 12, 5.5, this.builder.offset(3, -plan.depth() + 9, 5));
		}
		for (int k = 0; k < plan.levels() && plan.levels() > 1; k++) {
			this.inside(name + "_stairwell" + k, plan.endZ() - 8, -8 * k, 1, plan.endZ() - 1, -8 * k - (k < plan.levels() - 1 ? 3 : 0), k < plan.levels() - 1 ? 1 : -1);
			this.inside(name + "_corridor" + k, plan.endZ() - 10, -8 * k, 0, plan.endZ() - 20, -8 * k + 1, 0);
		}
		// nobody is to meet monsters: no dark corner to stand in
		int dim = this.sp.getServer().computeOnServer(server -> {
			int n = 0;
			for (BlockPos p : walked) {
				if (p.getZ() > 2 && !server.overworld().canSeeSky(p) && server.overworld().getBrightness(net.minecraft.world.level.LightLayer.BLOCK, p) == 0) {
					System.out.println("[vault-builder]   dark at z " + (p.getZ() - this.builder.getZ()) + ", y " + (p.getY() - this.builder.getY() + plan.depth()) + ", x "
							+ (this.builder.getX() - p.getX()));
					n++;
				}
			}
			return n;
		});
		this.check(dim == 0, "cells without any light: " + dim + " of " + walked.size());
		// closed hull: nothing but heavy concrete outside of it, and no water or lava gets out
		int leaks = this.sp.getServer().computeOnServer(server -> this.fluidLeaks(server.overworld(), plan));
		this.check(leaks == 0, "flowing water or lava inside: " + leaks);
		this.check(this.items() == 0, "nothing lies around: " + this.items() + " items");
		BlockPos door = this.at(plan.doorZ(), 2, 0);
		this.check(this.sp.getServer().computeOnServer(server -> server.overworld().getBlockEntity(door) instanceof VaultDoorBlockEntity d && d.number() == plan.number()),
				"the door has its number");

		// pictures
		this.view(name + "_entrance", 0.5, this.builder.getY() + 1, -5, this.builder.above());
		int zd = plan.doorZ();
		if (plan.depth() > 0 && !plan.spiral()) {
			this.inside(name + "_stairs", 3, plan.depth() - 1, 0, 3 + plan.depth(), 0, 0);
		}
		this.inside(name + "_antechamber", zd - 6, 0, -3, zd, 2, 0);
		this.sp.getServer().runOnServer(server -> ((VaultDoorBlockEntity) server.overworld().getBlockEntity(door)).setOpen(true));
		this.context.waitTicks(190);
		this.inside(name + "_door_open", zd - 6, 0, -3, zd, 2, 0);
		this.inside(name + "_gear_room", zd + 8, 0, 6, zd, 2, -2);
		int zg = zd + 9;
		if (plan.has(VaultPlan.Room.ATRIUM)) {
			this.inside(name + "_atrium", zg + 1, 0, 7, zg + 14, 4, -4);
			this.inside(name + "_atrium_back", zg + 13, 6, 5, zg + 2, 1, -3);
		}
		int zw = zg + (plan.has(VaultPlan.Room.ATRIUM) ? 16 : 0);
		if (plan.officeUpstairs()) {
			this.inside(name + "_office", zw + 8, 6, -4, zw, 6, 2);
			this.inside(name + "_office_desk", zw + 1, 6, -3, zw + 7, 6, 1);
		}
		this.inside(name + "_corridor", zw + 1, 0, 0, end, 1, 0);
		int i = 0;
		for (VaultPlan.Box box : plan.boxes()) {
			if (box.room() == null || box.room() == VaultPlan.Room.ATRIUM || box.room() == VaultPlan.Room.REACTOR || box.x0() == -5) {
				continue;
			}
			int inward = box.x0() > 0 ? 1 : -1;
			int near = inward > 0 ? box.x0() : box.x1();
			int c = (box.z0() + box.z1()) / 2;
			int fy = -VaultPlan.PITCH * box.floor();
			this.inside(name + "_room" + i++ + "_" + box.room().name().toLowerCase(java.util.Locale.ROOT), c + inward, fy, near, c - 2 * inward, fy, near + 6 * inward);
			if (box.room() == VaultPlan.Room.POWER || box.room() == VaultPlan.Room.WATER) {
				this.inside(name + "_room_back_" + box.room().name().toLowerCase(java.util.Locale.ROOT), c, fy, near + 7 * inward, c, fy + 1, near);
			}
		}
		if (name.equals("air")) {
			this.view(name + "_outside", -60, this.builder.getY() + 20, 20, new BlockPos(0, this.builder.getY() - 12, end / 2));
		}
	}

	/**
	 * Cells a player can get to on foot, without a jump, starting in front of the builder; doors count as open. A cell is
	 * the one the feet are in: on full blocks and stairs at its bottom, on a slab half a block up.
	 */
	private Set<BlockPos> walk(ServerLevel level, int end) {
		Set<BlockPos> seen = new HashSet<>();
		ArrayDeque<BlockPos> queue = new ArrayDeque<>();
		BlockPos start = this.builder.offset(1, 0, 0);
		seen.add(start);
		queue.add(start);
		while (!queue.isEmpty()) {
			BlockPos p = queue.poll();
			double h = this.stand(level, p);
			for (Direction d : Direction.Plane.HORIZONTAL) {
				for (int dy = 1; dy >= -1; dy--) {
					BlockPos q = p.relative(d).above(dy);
					int z = q.getZ() - this.builder.getZ();
					if (z < 0 || z > end || Math.abs(q.getX() - this.builder.getX()) > 12 || seen.contains(q)) {
						continue;
					}
					double to = this.stand(level, q);
					// stairs are climbed in two halves; anything else higher than half a block takes a jump
					boolean stairs = level.getBlockState(q.below()).getBlock() instanceof net.minecraft.world.level.block.StairBlock;
					if (Double.isNaN(to) || to - h > (stairs ? 1 : 0.5) + 1E-6 || h - to > 1 || !this.headroom(level, to > h ? p : q, Math.max(h, to))) {
						continue;
					}
					seen.add(q.immutable());
					queue.add(q.immutable());
				}
			}
		}
		return seen;
	}

	/** The height a player stands at with the feet in this cell, or NaN. */
	private double stand(ServerLevel level, BlockPos p) {
		double top = this.top(level, p);
		double h;
		if (top <= 0.1) {
			if (this.top(level, p.below()) < 1) {
				return Double.NaN;
			}
			h = p.getY();
		} else if (top <= 0.5) {
			h = p.getY() + 0.5;
		} else {
			return Double.NaN;
		}
		return this.headroom(level, p, h) ? h : Double.NaN;
	}

	/** Whether 1.8 blocks above this height are free in a column. */
	private boolean headroom(ServerLevel level, BlockPos column, double h) {
		for (int y = (int) Math.floor(h); y < h + 1.8; y++) {
			BlockPos q = column.atY(y);
			var shape = this.passable(level.getBlockState(q)) ? net.minecraft.world.phys.shapes.Shapes.empty() : level.getBlockState(q).getCollisionShape(level, q);
			if (!shape.isEmpty() && y + shape.max(Direction.Axis.Y) > h + 0.1 && y + shape.min(Direction.Axis.Y) < h + 1.8) {
				return false;
			}
		}
		return true;
	}

	private double top(ServerLevel level, BlockPos p) {
		BlockState s = level.getBlockState(p);
		var shape = s.getCollisionShape(level, p);
		return this.passable(s) || shape.isEmpty() ? 0 : shape.max(Direction.Axis.Y);
	}

	private boolean passable(BlockState s) {
		return s.getBlock() instanceof SlidingDoorBlock || s.getBlock() instanceof VaultDoorBlock || s.getBlock() instanceof VaultDoorPartBlock;
	}

	private int fluidLeaks(ServerLevel level, VaultPlan plan) {
		int n = 0;
		for (BlockPos p : BlockPos.betweenClosed(this.at(1, -plan.below(), -13), this.at(plan.endZ() + 2, 14, 13))) {
			var f = level.getFluidState(p);
			if (!f.isEmpty() && !f.isSource() && this.before.get(p) != level.getBlockState(p)) {
				n++;
			}
		}
		return n;
	}

	private int items() {
		return this.sp.getServer().computeOnServer(server -> {
			var list = new java.util.ArrayList<>(server.overworld().getEntitiesOfClass(ItemEntity.class, new AABB(this.builder).inflate(200)));
			list.removeIf(e -> this.clutter.contains(e.getUUID()) || Math.abs(e.getX() - this.builder.getX()) > 14 || e.getZ() < -4 || e.getZ() > this.reach);
			list.forEach(e -> System.out.println("[vault-builder]   lying around: " + e.getItem() + " at " + e.blockPosition().subtract(this.builder).toShortString()));
			return list.size();
		});
	}

	private Map<BlockPos, BlockState> before = Map.of();

	private Map<BlockPos, BlockState> record() {
		this.sp.getServer().runOnServer(server -> server.overworld().getEntitiesOfClass(ItemEntity.class, new AABB(this.builder).inflate(200))
				.forEach(e -> this.clutter.add(e.getUUID())));
		return this.sp.getServer().computeOnServer(server -> {
			Map<BlockPos, BlockState> m = new HashMap<>();
			for (BlockPos p : BlockPos.betweenClosed(this.builder.offset(-18, -this.down, -3), this.builder.offset(18, 20, this.reach))) {
				if (!server.overworld().isOutsideBuildHeight(p)) {
					m.put(p.immutable(), server.overworld().getBlockState(p));
				}
			}
			return m;
		});
	}

	private int changed(Map<BlockPos, BlockState> before) {
		return this.sp.getServer().computeOnServer(server -> {
			int n = 0;
			for (var e : before.entrySet()) {
				BlockState now = server.overworld().getBlockState(e.getKey());
				if (now != e.getValue()) {
					if (n++ < 5) {
						System.out.println("[vault-builder]   changed at " + e.getKey().subtract(this.builder).toShortString() + ": " + e.getValue() + " -> " + now);
					}
				}
			}
			return n;
		});
	}

	private void undo(Map<BlockPos, BlockState> before, String name) {
		this.sp.getServer().runCommand("gamemode creative @a");
		this.openMenu();
		this.shot(name + "_undo_menu");
		this.pressBuild();
		this.shot(name + "_undo_confirm");
		this.pressBuild();
		this.context.waitTicks(200);
		int left = this.changed(before);
		this.check(left == 0, "undo leaves " + left + " of " + before.size() + " blocks different");
		String what = this.sp.getServer().computeOnServer(server -> {
			StringBuilder b = new StringBuilder();
			server.overworld().getAllEntities().forEach(e -> {
				if (e instanceof net.minecraft.world.entity.item.ItemEntity i && !this.clutter.contains(e.getUUID())) {
					b.append(i.getItem()).append(" at z ").append(i.blockPosition().getZ() - this.builder.getZ()).append(", y ").append(i.blockPosition().getY() - this.builder.getY() + this.depth)
							.append(", x ").append(this.builder.getX() - i.blockPosition().getX()).append("; ");
				}
			});
			return b.toString();
		});
		this.check(this.items() == 0, "undo drops nothing: " + what);
		this.view(name + "_after_undo", 0.5, this.builder.getY() + 1, -5, this.builder.above());
	}

	// ------------------------------------------------------------------ pictures

	private void inside(String name, int z, int y, int x, int tz, int ty, int tx) {
		BlockPos p = this.at(z, y, x);
		this.view(name, p.getX() + 0.5, p.getY(), p.getZ() + 0.5, this.at(tz, ty, tx));
	}

	private void view(String name, double x, double y, double z, BlockPos target) {
		this.sp.getServer().runCommand("gamemode spectator @a");
		this.sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).teleportTo(x, y, z));
		this.context.waitTicks(12);
		this.context.getInput().lookAt(target);
		this.context.waitTicks(4);
		this.sp.getConnection().waitForChunksRender();
		this.context.waitTicks(4);
		this.shot(name);
	}

	private void shot(String name) {
		this.context.takeScreenshot("builder_" + name);
	}
}
