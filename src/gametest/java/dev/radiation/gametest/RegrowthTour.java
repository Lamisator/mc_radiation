package dev.radiation.gametest;

import dev.radiation.api.RadiationApi;
import dev.radiation.config.RadiationConfig;
import dev.radiation.world.Contamination;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * A garden with a pond next to it is activated by neutrons and also irradiated until its soil turns to sand. A Minecraft day
 * later water and ground are clean together and the garden looks as before, except where somebody has built.
 * Run with {@code ./gradlew runClientGameTest -Pscene=regrowth}.
 */
public class RegrowthTour implements FabricClientGameTest {
	private int g;

	@Override
	public void runTest(ClientGameTestContext context) {
		if ("regrowth_big".equals(System.getProperty("radiation.scene", ""))) {
			this.big(context);
			return;
		}
		if (!"regrowth".equals(System.getProperty("radiation.scene", ""))) {
			return;
		}
		context.getInput().resizeWindow(1280, 720);
		try (TestSingleplayerContext sp = context.worldBuilder().setUseConsistentSettings(true)
				.adjustSettings(s -> s.getNormalPresetList().stream().filter(e -> e.preset() != null && e.preset().is(WorldPresets.FLAT)).findFirst()
						.ifPresent(s::setWorldType))
				.create()) {
			sp.getConnection().waitForChunksRender();
			for (String c : new String[]{"time set 6000", "weather clear", "gamerule advance_time false", "gamerule advance_weather false",
					"gamemode creative @a", "gamerule spawn_mobs false"}) {
				sp.getServer().runCommand(c);
			}
			RadiationConfig.get().ecology.samplesPerChunk = 128;
			RadiationConfig.get().ecology.changeChance = 1;
			this.g = sp.getServer().computeOnServer(server -> this.build(server.overworld()));
			sp.getServer().runCommand(String.format(Locale.ROOT, "tp @a -14 %d -16 -45 30", this.g + 12));
			// (let nature settle first: the grass under the trunk dies by itself)
			sp.getServer().runCommand("gamerule random_tick_speed 300");
			context.waitTicks(150);
			sp.getServer().runCommand("gamerule random_tick_speed 3");
			context.waitTicks(20);
			BlockState[] before = sp.getServer().computeOnServer(server -> this.blocks(server.overworld()));
			context.takeScreenshot("regrowth_before");
			sp.getServer().runOnServer(server -> {
				ServerLevel level = server.overworld();
				Contamination.activate(level, 8, 8, 80, 60);
			});
			context.waitTicks(400);
			String neutrons = sp.getServer().computeOnServer(server -> this.compare(before, this.blocks(server.overworld()), null));
			check("strongly activated ground withers, but does not turn to sand", neutrons.contains("Grass Block -> Dirt") && !neutrons.contains("-> Sand"), neutrons);
			sp.getServer().runOnServer(server -> {
				ServerLevel level = server.overworld();
				RadiationApi.addSource(level, "test_sand", new Vec3(8, this.g + 2, 8), 40, 40, RadiationApi.Falloff.LINEAR, false);
			});
			context.waitTicks(1000);      // (dose rates are remembered for half a minute)
			context.takeScreenshot("regrowth_withered");
			BlockPos built = new BlockPos(4, this.g + 1, 3);
			String lost = sp.getServer().computeOnServer(server -> {
				ServerLevel level = server.overworld();
				String d = this.compare(before, this.blocks(level), null);
				RadiationApi.removeSource("test_sand");
				for (int h = 1; h <= 7; h++) level.setBlock(new BlockPos(-26, this.g + h, 8), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
				level.setBlock(built, Blocks.BRICKS.defaultBlockState(), Block.UPDATE_ALL);
				return d;
			});
			System.out.println("[regrowth] withered: " + lost);
			check("grass, leaves, vines, crops, tall plants are gone and soil is sand", lost.contains("Grass Block -> Sand") && lost.contains("Leaves") && lost.contains("Vines")
					&& lost.contains("Wheat") && lost.contains("Tall Grass"), "");
			float[] half = this.rates(sp);
			check("the water is as radioactive as the ground beside it", half[0] > 2 && half[1] > 2 && half[1] > half[0] * 0.5 && half[1] < half[0] * 2, half[0] + " ground, " + half[1] + " water");
			// saved and loaded in between, as on a server restart
			sp.getServer().runOnServer(server -> {
				dev.radiation.world.RadiationTracker.onServerStopping(server);
				dev.radiation.world.RadiationTracker.onServerStarted(server);
			});
			this.later(sp, 12000);
			context.waitTicks(100);
			float[] later = this.rates(sp);
			check("half a day later both are still radioactive", later[0] > 0.1 && later[1] > 0.1, later[0] + " ground, " + later[1] + " water");
			String still = sp.getServer().computeOnServer(server -> this.compare(before, this.blocks(server.overworld()), built));
			check("and nothing has come back yet", still.contains("Grass Block -> ") && still.contains("Leaves"), still);
			this.later(sp, 12000);
			context.waitTicks(40);
			float[] end = this.rates(sp);
			check("after the day both are clean", end[0] == 0 && end[1] == 0, end[0] + " ground, " + end[1] + " water");
			context.waitTicks(700);
			String left = sp.getServer().computeOnServer(server -> this.compare(before, this.blocks(server.overworld()), built));
			check("the garden is back as it was", left.equals("{}"), left);
			check("what was built in the meantime stays", sp.getServer().computeOnServer(server -> server.overworld().getBlockState(built).is(Blocks.BRICKS)), "");
			int floating = sp.getServer().computeOnServer(server -> {
				int n = 0;
				for (BlockPos p : BlockPos.betweenClosed(-30, this.g + 1, 4, -22, this.g + 12, 12)) if (!server.overworld().getBlockState(p).isAir()) n++;
				return n;
			});
			check("the leaves of a tree felled in the meantime do not come back", floating == 0, floating + " blocks");
			context.takeScreenshot("regrowth_back");
			// and it holds: no leaves rot, no plants drop off
			sp.getServer().runCommand("gamerule random_tick_speed 300");
			context.waitTicks(200);
			left = sp.getServer().computeOnServer(server -> this.compare(before, this.blocks(server.overworld()), built));
			check("and it stays", left.equals("{}"), left);
		}
	}

	/** A whole neutron burst's worth of land (320 blocks across, leaves everywhere): what does it cost the server? */
	private void big(ClientGameTestContext context) {
		try (TestSingleplayerContext sp = context.worldBuilder().setUseConsistentSettings(true)
				.adjustSettings(s -> s.getNormalPresetList().stream().filter(e -> e.preset() != null && e.preset().is(WorldPresets.FLAT)).findFirst()
						.ifPresent(s::setWorldType))
				.create()) {
			sp.getConnection().waitForChunksRender();
			sp.getServer().runCommand("gamerule spawn_mobs false");
			sp.getServer().runCommand("gamemode spectator @a");
			sp.getServer().runCommand("forceload add -112 -112 111 111");
			context.waitTicks(200);
			long[] worst = new long[2];
			net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.START_SERVER_TICK.register(server -> worst[1] = System.nanoTime());
			net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> worst[0] = Math.max(worst[0], System.nanoTime() - worst[1]));
			RadiationConfig.get().ecology.samplesPerChunk = 128;
			RadiationConfig.get().ecology.changeChance = 1;
			sp.getServer().runOnServer(server -> {
				ServerLevel level = server.overworld();
				this.g = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, 0, 0) - 1;
				BlockState leaves = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
				for (BlockPos p : BlockPos.betweenClosed(-112, this.g + 5, -112, 111, this.g + 6, 111)) {
					if ((p.getX() >> 2) + (p.getZ() >> 2) % 2 != 0) level.setBlock(p, leaves, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
				}
				Contamination.activate(level, 0, 0, 80, 160);
			});
			context.waitTicks(60);
			String[] phase = {"withering", "withered", "coming back"};
			for (int i = 0; i < 3; i++) {
				if (i == 2) {
					this.later(sp, 24000);
					context.waitTicks(5);
				}
				worst[0] = 0;
				context.waitTicks(i == 1 ? 400 : 700);
				long ms = worst[0] / 1_000_000;
				int n = sp.getServer().computeOnServer(server -> dev.radiation.world.RadiationTracker.witheredBlocks());
				long save = sp.getServer().computeOnServer(server -> {
					long t = System.nanoTime();
					dev.radiation.world.RadiationTracker.onWorldSaved();
					return (System.nanoTime() - t) / 1_000_000;
				});
				check(phase[i] + ": no tick over 50 ms", ms < 50, "slowest tick " + ms + " ms, " + n + " blocks remembered, saving took " + save + " ms");
			}
		}
	}

	/** Lets that much time pass at once. */
	private void later(TestSingleplayerContext sp, int ticks) {
		sp.getServer().runOnServer(server -> server.getWorldData().overworldData().setGameTime(server.overworld().getGameTime() + ticks));
	}

	private static void check(String what, boolean ok, String detail) {
		System.out.println("[regrowth] " + (ok ? "PASS " : "FAIL ") + what + " - " + detail);
	}

	/** Ground and water at the same distance from the centre. */
	private float[] rates(TestSingleplayerContext sp) {
		return sp.getServer().computeOnServer(server -> new float[]{RadiationApi.contaminationAt(server.overworld(), new BlockPos(-6, this.g + 1, 8)),
				RadiationApi.contaminationAt(server.overworld(), new BlockPos(22, this.g, 8))});
	}

	private BlockState[] blocks(ServerLevel level) {
		java.util.List<BlockState> out = new java.util.ArrayList<>();
		for (BlockPos p : BlockPos.betweenClosed(-20, this.g - 2, -20, 36, this.g + 14, 36)) out.add(level.getBlockState(p));
		return out.toArray(new BlockState[0]);
	}

	private String compare(BlockState[] a, BlockState[] b, BlockPos except) {
		Map<String, Integer> n = new TreeMap<>();
		int i = 0;
		for (BlockPos p : BlockPos.betweenClosed(-20, this.g - 2, -20, 36, this.g + 14, 36)) {
			if (a[i].getBlock() != b[i].getBlock() && !p.equals(except) && !(except != null && p.equals(except.below())) && !a[i].isAir()) {
				n.merge(a[i].getBlock().getName().getString() + " -> " + b[i].getBlock().getName().getString(), 1, Integer::sum);
			}
			i++;
		}
		return n.toString();
	}

	private void tree(ServerLevel level, int x, int y, int z) {
		for (int h = 1; h <= 7; h++) level.setBlock(new BlockPos(x, y + h, z), Blocks.OAK_LOG.defaultBlockState(), Block.UPDATE_ALL);
		for (int r = 1; r <= 4; r++) {
			for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) for (int h = 6; h <= 8; h++) {
				BlockPos p = new BlockPos(x + dx, y + h, z + dz);
				if (Math.abs(dx) + Math.abs(dz) + Math.abs(h - 7) == r && Math.abs(dx) + Math.abs(dz) <= 4 && level.getBlockState(p).isAir()) {
					level.setBlock(p, Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.DISTANCE, Math.min(7, r)), Block.UPDATE_ALL);
				}
			}
		}
	}

	private int build(ServerLevel level) {
		int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, 0, 0) - 1;
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 4; z++) {
				BlockPos p = new BlockPos(x, y + 1, z);
				if (x % 3 == 0) {
					level.setBlock(p, Blocks.TALL_GRASS.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
					level.setBlock(p.above(), Blocks.TALL_GRASS.defaultBlockState().setValue(DoublePlantBlock.HALF, net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER),
							Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
				} else {
					level.setBlock(p, (x % 3 == 1 ? Blocks.POPPY : Blocks.SHORT_GRASS).defaultBlockState(), Block.UPDATE_CLIENTS);
				}
			}
		}
		// a tree whose leaves would rot without their trunk, with vines hanging down one side
		this.tree(level, 8, y, 12);
		this.tree(level, -26, y, 8);
		BlockState vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(Direction.EAST), true);
		for (int h = 7; h >= 3; h--) level.setBlock(new BlockPos(3, y + h, 12), vine, Block.UPDATE_ALL);
		// a wheat field
		for (int x = 0; x < 5; x++) for (int z = 6; z < 9; z++) {
			BlockPos p = new BlockPos(x, y, z);
			level.setBlock(p, z == 7 && x == 2 ? Blocks.WATER.defaultBlockState() : Blocks.FARMLAND.defaultBlockState().setValue(net.minecraft.world.level.block.FarmlandBlock.MOISTURE, 7), Block.UPDATE_CLIENTS);
			if (z != 7 || x != 2) level.setBlock(p.above(), Blocks.WHEAT.defaultBlockState(), Block.UPDATE_CLIENTS);
		}
		for (int x = 18; x < 30; x++) for (int z = 2; z < 14; z++) for (int d = 0; d < 2; d++) {
			level.setBlock(new BlockPos(x, y - d, z), Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS);
		}
		return y;
	}
}
