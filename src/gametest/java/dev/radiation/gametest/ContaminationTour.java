package dev.radiation.gametest;

import dev.radiation.item.DecontaminationSprayerItem;
import dev.radiation.registry.ModRegistry;
import dev.radiation.world.Contamination;
import dev.radiation.world.RadiationTracker;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;

/**
 * Contaminated ground and water (Radiation 1.10): fallout lands on a meadow and a pond, the player washes a patch of the
 * meadow with the decontamination sprayer (part of the runoff goes into the pond) and then swims in the pond.
 * Run with {@code ./gradlew runClientGameTest -Pscene=contamination}.
 */
public class ContaminationTour implements FabricClientGameTest {
	private int g;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!"contamination".equals(System.getProperty("radiation.scene", ""))) {
			return;
		}
		context.getInput().resizeWindow(1280, 720);
		try (TestSingleplayerContext sp = context.worldBuilder()
				.setUseConsistentSettings(true)
				.adjustSettings(s -> s.getNormalPresetList().stream().filter(e -> e.preset() != null && e.preset().is(WorldPresets.FLAT)).findFirst()
						.ifPresent(s::setWorldType))
				.create()) {
			sp.getConnection().waitForChunksRender();
			for (String c : new String[]{"time set 6000", "weather clear", "gamerule advance_time false", "gamerule advance_weather false",
					"gamemode survival @a", "gamerule spawn_mobs false", "gamerule keep_inventory true", "effect give @a minecraft:resistance infinite 4 true"}) {
				sp.getServer().runCommand(c);
			}
			this.g = sp.getServer().computeOnServer(server -> this.build(server.overworld()));
			context.waitTicks(40);
			System.out.println("[contamination] before: " + sp.getServer().computeOnServer(server -> this.measure(server.overworld())));

			// the ambient clicks: what the config file became, then /geiger volume 50, off, on
			System.out.println("[contamination] geiger config on start: " + context.computeOnClient(mc -> geiger()));
			for (String c : new String[]{"geiger volume 50", "geiger off", "geiger on", "geiger volume 30"}) {
				context.runOnClient(mc -> mc.player.connection.sendCommand(c));
				context.waitTicks(2);
				System.out.println("[contamination] /" + c + " -> " + context.computeOnClient(mc -> geiger()));
			}

			// the Geiger counter's probe: sneak + right-click on the meadow
			sp.getServer().runOnServer(server -> {
				ServerPlayer p = server.getPlayerList().getPlayers().get(0);
				p.getInventory().setItem(1, new ItemStack(ModRegistry.GEIGER_COUNTER));
				p.teleportTo(0.5, this.g + 1, -3.5);
			});
			context.waitTicks(10);
			context.getInput().pressKey(o -> o.keyHotbarSlots[1]);
			context.waitTicks(5);
			context.getInput().lookAt(new BlockPos(0, this.g, 0));
			context.waitTicks(5);
			context.getInput().holdShift();
			context.waitTicks(3);
			context.getInput().pressKey(o -> o.keyUse);
			context.waitTicks(5);
			context.getInput().releaseShift();
			context.waitTicks(10);
			context.takeScreenshot("contamination_probe");
			context.getInput().pressKey(o -> o.keyHotbarSlots[0]);

			// spray the meadow in front of the player for 5 seconds
			sp.getServer().runOnServer(server -> {
				ServerPlayer p = server.getPlayerList().getPlayers().get(0);
				ItemStack sprayer = new ItemStack(ModRegistry.DECONTAMINATION_SPRAYER);
				sprayer.set(DecontaminationSprayerItem.WATER, 32);
				p.getInventory().setItem(0, sprayer);
				p.getInventory().setSelectedSlot(0);
				p.teleportTo(0.5, this.g + 1, -3.5);
			});
			context.waitTicks(10);
			context.getInput().lookAt(new BlockPos(0, this.g, 0));
			context.waitTicks(5);
			context.getInput().holdKey(o -> o.keyUse);
			context.waitTicks(40);
			context.takeScreenshot("contamination_spraying");
			context.waitTicks(60);
			context.getInput().releaseKey(o -> o.keyUse);
			context.waitTicks(5);
			System.out.println("[contamination] after spraying: " + sp.getServer().computeOnServer(server -> this.measure(server.overworld()))
					+ " | water left in the sprayer " + context.computeOnClient(mc -> DecontaminationSprayerItem.water(mc.player.getInventory().getItem(0))));

			// ground activated by neutrons: in the ground, the stronger counts, saved and loaded, gone after a day
			String act = sp.getServer().computeOnServer(server -> {
				ServerLevel level = server.overworld();
				BlockPos p = new BlockPos(0, this.g + 1, -60);
				Contamination.activate(level, 0, -60, 16, 30);
				Contamination.activate(level, 0, -60, 10, 30);
				Contamination.Reading now = Contamination.read(level, p);
				Contamination.save();
				Contamination.load(server);
				Contamination.Reading again = Contamination.read(level, p);
				boolean ok = now.activated() > 12 && now.activated() <= 16 && now.fallout() == 0 && Math.abs(again.activated() - now.activated()) < 0.01;
				return (ok ? "PASS" : "FAIL") + " activated ground " + now + ", loaded again " + again + "; meadow " + this.measure(level);
			});
			System.out.println("[contamination] " + act);

			for (String line : sp.getServer().computeOnServer(server -> this.groundZero(server))) {
				System.out.println("[contamination] " + line);
			}

			// a swim in the pond: rads before and after 10 seconds under water
			float before = sp.getServer().computeOnServer(server -> RadiationTracker.getRads(server.getPlayerList().getPlayers().get(0)));
			sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().get(0).teleportTo(24.5, this.g - 1.5, 4.5));
			context.waitTicks(200);
			context.takeScreenshot("contamination_swimming");
			float after = sp.getServer().computeOnServer(server -> RadiationTracker.getRads(server.getPlayerList().getPlayers().get(0)));
			System.out.println(String.format(Locale.ROOT, "[contamination] swimming 10 s in the pond: %.1f -> %.1f rad", before, after));
		}
	}

	/** Ground zeros in the ground: the decay of every warhead, craters, slopes, drained ponds, saving (also the older file). */
	private java.util.List<String> groundZero(net.minecraft.server.MinecraftServer server) {
		ServerLevel level = server.overworld();
		var data = server.getWorldData().overworldData();
		java.util.List<String> out = new java.util.ArrayList<>();
		long t0 = level.getGameTime();
		int z = -400, i = 0;
		for (String w : new String[]{"tactical", "fission", "thermonuclear", "tsar", "fusion"}) {
			int x = 200 * i++;
			level.getChunk(x >> 4, z >> 4);
			BlockPos p = new BlockPos(x + 2, this.g + 1, z + 2);
			dev.radiation.api.RadiationApi.groundZero(level, new Vec3(x + 2, this.g + 1, z + 2), w, 100, 40);
			var src = new dev.radiation.world.RadiationSources.PointSource();
			src.name = "nuke_" + w + "_0_0";
			src.rads = 100;
			dev.radiation.world.Clouds.nuclear(src, t0);
			StringBuilder s = new StringBuilder();
			boolean ok = true;
			for (double f : new double[]{0, 0.1, 0.5, 0.9, 1.01}) {
				data.setGameTime(t0 + (long) (src.lifetimeTicks * f));
				float now = Contamination.read(level, p).groundZero(), was = src.radsAt(level.getGameTime());
				ok &= Math.abs(now - was) < 0.01 + was * 0.001;
				s.append(String.format(Locale.ROOT, " %.2f (source %.2f)", now, was));
			}
			data.setGameTime(t0);
			out.add((ok ? "PASS " : "FAIL ") + w + " fades as its source did:" + s);
		}
		// two kinds on one spot add up and keep their own clocks; an even field irradiates as much as it says
		Vec3 both = new Vec3(2, this.g + 1, -800);
		level.getChunk(0, -50);
		level.getChunk(-1, -50);
		level.getChunk(0, -51);
		level.getChunk(-1, -51);
		dev.radiation.api.RadiationApi.groundZero(level, both, "tactical", 100, 40);
		dev.radiation.api.RadiationApi.groundZero(level, both, "tsar", 100, 40);
		BlockPos b = new BlockPos(2, this.g + 1, -799);
		float sum = Contamination.at(level, b);
		Contamination.save();
		Contamination.load(server);
		float again = Contamination.at(level, b);
		data.setGameTime(t0 + 25000);
		float tsar = Contamination.at(level, b);
		data.setGameTime(t0);
		out.add((sum > 150 && Math.abs(again - sum) < 0.01 && tsar > sum * 0.4 && tsar < sum * 0.5 ? "PASS " : "FAIL ") + "tactical and Tsar together " + sum + ", loaded again " + again
				+ ", a day later only the Tsar's " + tsar);
		// a crater: what lay on the surface lies on its floor and its walls, once
		for (BlockPos q : BlockPos.betweenClosed(-12, this.g - 2, -812, 15, this.g, -789)) {
			double r = Math.hypot(q.getX() - 2, q.getZ() + 800);
			if (r < 8 && q.getY() > this.g - 3 + r / 3) level.setBlock(q, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
		}
		float hanging = RadiationTracker.exposureAt(level, new Vec3(2.5, this.g - 0.5, -799.5), null);
		dev.radiation.api.RadiationApi.settleGround(level, both, 40);
		int floor = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 2, -799);
		float settled = Contamination.at(level, new BlockPos(2, floor, -799));
		int miss = 0, all = 0;
		for (int x = -10; x <= 14; x++) for (int zz = -812; zz <= -788; zz++) {
			all++;
			int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, zz);
			if (Contamination.read(level, new BlockPos(x, y, zz)).groundZero() <= 0) miss++;
		}
		out.add((floor < this.g && Math.abs(settled - sum) < 0.01 && miss == 0 ? "PASS " : "FAIL ") + "crater floor at " + floor + " (land " + (this.g + 1) + "): " + settled
				+ " rad/s, the probe misses " + miss + " of " + all + " places; exposure before settling " + hanging + ", after "
				+ RadiationTracker.exposureAt(level, new Vec3(2.5, floor + 1, -799.5), null));
		float washed = Contamination.wash(level, new BlockPos(2, floor, -799), 2.5, 0.5f, 0);
		float left = Contamination.at(level, new BlockPos(2, floor, -799));
		out.add((washed > 0 && Math.abs(left - settled / 2) < 0.1 ? "PASS " : "FAIL ") + "washing the crater: " + settled + " -> " + left);
		// water in the crater, then drained again
		for (int y = floor; y <= this.g; y++) for (int x = -1; x <= 5; x++) for (int zz = -803; zz <= -797; zz++) {
			level.setBlock(new BlockPos(x, y, zz), Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
		}
		dev.radiation.api.RadiationApi.settleGround(level, both, 40);
		BlockPos in = new BlockPos(2, this.g, -799);
		float wet = Contamination.read(level, in).water() ? Contamination.at(level, in) : -1;
		for (int y = floor; y <= this.g; y++) for (int x = -1; x <= 5; x++) for (int zz = -803; zz <= -797; zz++) {
			level.setBlock(new BlockPos(x, y, zz), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
		}
		dev.radiation.api.RadiationApi.settleGround(level, both, 40);
		float dry = Contamination.at(level, new BlockPos(2, floor, -799));
		out.add((Math.abs(wet - left) < 0.1 && Math.abs(dry - left) < 0.1 ? "PASS " : "FAIL ") + "flooded: " + wet + " rad/s in the water, drained again: " + dry + " on the ground");
		// a file of Radiation 1.18
		try {
			java.nio.file.Path f = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("radiation_contamination.dat");
			Contamination.save();
			byte[] mine = java.nio.file.Files.readAllBytes(f);
			try (var o = new java.io.DataOutputStream(new java.util.zip.GZIPOutputStream(java.nio.file.Files.newOutputStream(f)))) {
				o.writeInt(2);
				o.writeInt(1);
				o.writeUTF("minecraft:overworld");
				o.writeInt(2);
				for (int k = 0; k < 2; k++) {
					o.writeInt(0);
					o.writeInt(-250 + k);
					o.writeInt(this.g + 1);
					o.writeFloat(3);
					o.writeFloat(0.15f);
					o.writeLong(t0);
					o.writeFloat(2);
					o.writeLong(t0);
					o.writeFloat(1);
					o.writeLong(t0);
				}
				o.writeInt(0);
			}
			Contamination.load(server);
			Contamination.Reading r = Contamination.read(level, new BlockPos(2, this.g + 1, -998));
			out.add((Math.abs(r.total() - 6) < 0.01 && Contamination.groundPatches() == 2 ? "PASS " : "FAIL ") + "a file of 1.18: " + r);
			java.nio.file.Files.write(f, mine);
			Contamination.load(server);
		} catch (java.io.IOException e) {
			out.add("FAIL " + e);
		}
		return out;
	}

	private static String geiger() {
		dev.radiation.client.ClientConfig c = dev.radiation.client.ClientConfig.get();
		return String.format(Locale.ROOT, "sound %s, %.0f %%, click volume %.3f", c.geigerSound, c.geigerVolumePercent, c.clickVolume());
	}

	private int build(ServerLevel level) {
		int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, 0, 0) - 1;
		// a pond 12 x 12, 3 deep, 18 blocks east of the meadow
		for (int x = 18; x < 30; x++) {
			for (int z = -2; z < 10; z++) {
				for (int d = 0; d < 3; d++) {
					level.setBlock(new BlockPos(x, y - d, z), Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
			}
		}
		// fallout over both, 1 rad/s in the middle
		Contamination.depositFallout(level, 10, 4, 1.0, 40, 0.15f);
		return y;
	}

	private String measure(ServerLevel level) {
		return String.format(Locale.ROOT, "meadow at the sprayed spot %.3f rad/s, meadow 10 blocks away %.3f rad/s, in the pond %.3f rad/s",
				RadiationTracker.exposureAt(level, new Vec3(0.5, this.g + 2, 0.5), null),
				RadiationTracker.exposureAt(level, new Vec3(0.5, this.g + 2, 10.5), null),
				RadiationTracker.exposureAt(level, new Vec3(24.5, this.g - 0.5, 4.5), null));
	}
}
