package dev.radiation.gametest;

import dev.radiation.api.RadiationApi;
import dev.radiation.registry.ModRegistry;
import dev.radiation.world.Breakdown;
import dev.radiation.world.Contamination;
import dev.radiation.world.RadiationTracker;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Set;

/** The Geiger counter names what the radiation comes from: {@code ./gradlew runClientGameTest -Pscene=geiger}. */
public class GeigerTour implements FabricClientGameTest {
	private int g;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!"geiger".equals(System.getProperty("radiation.scene", ""))) return;
		context.getInput().resizeWindow(1280, 720);
		try (TestSingleplayerContext sp = context.worldBuilder().setUseConsistentSettings(true)
				.adjustSettings(s -> s.getNormalPresetList().stream().filter(e -> e.preset() != null && e.preset().is(WorldPresets.FLAT)).findFirst().ifPresent(s::setWorldType))
				.create()) {
			sp.getConnection().waitForChunksRender();
			for (String c : new String[]{"time set 6000", "weather clear", "gamerule advance_time false", "gamerule advance_weather false", "gamemode survival @a",
					"gamerule spawn_mobs false", "effect give @a minecraft:resistance infinite 4 true", "effect give @a minecraft:water_breathing infinite 0 true", "radiation wind set 90 0"}) {
				sp.getServer().runCommand(c);
			}
			this.g = sp.getServer().computeOnServer(server -> {
				ServerLevel level = server.overworld();
				int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, 0, 0);
				ServerPlayer p = server.getPlayerList().getPlayers().get(0);
				p.getInventory().setItem(0, new ItemStack(ModRegistry.GEIGER_COUNTER));
				p.teleportTo(0.5, y, 0.5);
				return y;
			});
			context.waitTicks(30);
			this.use(context, "geiger_clean");
			this.check(sp, "a clean meadow", EnumSet.noneOf(Breakdown.Kind.class));

			// one kind after the other, far enough from each other, then everything at once
			for (String c : new String[]{"radiation zone add bog 190 -64 -10 210 100 10 2", "radiation source add lab 303 " + (this.g + 1) + " 0 5 20 linear false",
					"radiation cloud 400 " + (this.g + 60) + " 0 20 40 60"}) sp.getServer().runCommand(c);
			sp.getServer().runOnServer(server -> {
				ServerLevel level = server.overworld();
				for (int x = -8; x <= 8; x += 4) for (int z = -8; z <= 8; z += 4) RadiationApi.contaminate(level, new BlockPos(100 + x, this.g, z), 3);
				RadiationApi.activateGround(level, new Vec3(600, this.g, 0), 8, 30);
				RadiationApi.groundZero(level, new Vec3(700, this.g, 0), "tactical", 20, 30);
				for (int i = 0; i < 2; i++) {
					level.setBlockAndUpdate(new BlockPos(504, this.g, i), Blocks.GOLD_BLOCK.defaultBlockState());
					RadiationApi.setEmitter(level, new BlockPos(504, this.g, i), 20, 30);
				}
				level.setBlockAndUpdate(new BlockPos(496, this.g, 0), ModRegistry.NUCLEAR_WASTE_BARREL.defaultBlockState());
				RadiationApi.pulse(level, "test_item", new Vec3(500.5, this.g + 0.3, 5.5), 10, 30, 1200000);
				for (int x = -6; x <= 6; x++) for (int z = -6; z <= 6; z++) for (int y = 1; y <= 3; y++) {
					level.setBlock(new BlockPos(800 + x, this.g - y, z), Blocks.WATER.defaultBlockState(), 2);
				}
				for (int x = -6; x <= 6; x += 4) for (int z = -6; z <= 6; z += 4) RadiationApi.contaminate(level, new BlockPos(800 + x, this.g - 1, z), 4);
			});
			this.at(context, sp, 100.5, this.g, "ground", EnumSet.of(Breakdown.Kind.GROUND_LASTING));
			this.at(context, sp, 200.5, this.g, "zone", EnumSet.of(Breakdown.Kind.ZONE));
			this.at(context, sp, 300.5, this.g, "source", EnumSet.of(Breakdown.Kind.SOURCE));
			this.at(context, sp, 400.5, this.g, "cloud", EnumSet.of(Breakdown.Kind.CLOUD));
			this.at(context, sp, 500.5, this.g, "blocks", EnumSet.of(Breakdown.Kind.BLOCK, Breakdown.Kind.LOOSE));
			this.at(context, sp, 600.5, this.g, "activated", EnumSet.of(Breakdown.Kind.GROUND_ACTIVATED));
			this.at(context, sp, 700.5, this.g, "ground_zero", EnumSet.of(Breakdown.Kind.GROUND_ZERO));
			this.at(context, sp, 800.5, this.g - 3, "diving", EnumSet.of(Breakdown.Kind.WATER_LASTING, Breakdown.Kind.SWALLOWED));
			context.runOnClient(mc -> mc.getLanguageManager().setSelected("de_de"));
			context.runOnClient(mc -> mc.reloadResourcePacks());
			context.waitTicks(100);
			this.at(context, sp, 500.5, this.g, "blocks_de", EnumSet.of(Breakdown.Kind.BLOCK, Breakdown.Kind.LOOSE));
		}
	}

	private void at(ClientGameTestContext context, TestSingleplayerContext sp, double x, int y, String name, Set<Breakdown.Kind> expected) {
		sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).teleportTo(x, y, 0.5));
		context.waitTicks(40);
		this.use(context, "geiger_" + name);
		this.check(sp, name, expected);
	}

	private void use(ClientGameTestContext context, String shot) {
		context.getInput().pressKey(o -> o.keyHotbarSlots[0]);
		context.waitTicks(3);
		context.getInput().pressKey(o -> o.keyUse);
		context.waitTicks(10);
		context.takeScreenshot(shot);
		context.waitTicks(15);
	}

	/** The kinds named are those set up, and together they make up the whole dose. */
	private void check(TestSingleplayerContext sp, String name, Set<Breakdown.Kind> expected) {
		sp.getServer().runOnServer(server -> {
			ServerPlayer p = server.getPlayerList().getPlayers().get(0);
			Vec3 body = RadiationTracker.bodyCenter(p);
			Breakdown b = new Breakdown(body);
			float total = RadiationTracker.analyse(p.level(), body, b);
			double sum = b.origins().stream().mapToDouble(o -> o.rads).sum();
			float plain = RadiationTracker.exposureAt(p.level(), body, null);
			b.swallowed(RadiationTracker.swallowed(p, dev.radiation.config.RadiationConfig.get()));
			Set<Breakdown.Kind> kinds = EnumSet.noneOf(Breakdown.Kind.class);
			b.origins().stream().filter(o -> o.rads > 0.005).forEach(o -> kinds.add(o.kind));
			boolean ok = kinds.equals(expected) && Math.abs(sum - total) <= 0.001 + 0.001 * total && Math.abs(plain - total) <= 0.001 + 0.01 * total;
			System.out.println("[geiger] " + (ok ? "PASS " : "FAIL ") + name + ": " + kinds + ", parts " + sum + ", total " + total + ", without parts " + plain);
			for (var line : b.describe()) System.out.println("[geiger]   " + line.getString());
		});
	}
}
