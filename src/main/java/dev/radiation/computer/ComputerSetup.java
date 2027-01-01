package dev.radiation.computer;

import dan200.computercraft.api.ComputerCraftAPI;
import dan200.computercraft.api.filesystem.WritableMount;
import dev.radiation.RadiationMod;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;
import java.util.Set;

/** Gives a new computer its number and its startup file. */
public final class ComputerSetup {
	private static final long CAPACITY = 1_000_000;

	private ComputerSetup() {
	}

	/** @return the new computer's id, or -1 if that did not work */
	public static int create(MinecraftServer server, String startup) {
		int id = ComputerCraftAPI.createUniqueNumberedSaveDir(server, "computer");
		WritableMount mount = id < 0 ? null : ComputerCraftAPI.createSaveDirMount(server, "computer/" + id, CAPACITY);
		if (mount == null) {
			return -1;
		}
		try (var file = mount.openFile("startup.lua", Set.of(StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING))) {
			ByteBuffer bytes = ByteBuffer.wrap(startup.getBytes(StandardCharsets.UTF_8));
			while (bytes.hasRemaining()) {
				file.write(bytes);
			}
		} catch (IOException e) {
			RadiationMod.LOGGER.warn("Could not write the startup file of computer {}", id, e);
		}
		return id;
	}
}
