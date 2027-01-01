package dev.radiation.vault;

import dev.radiation.network.DestructPayload;
import dev.radiation.network.DestructStatePayload;
import dev.radiation.vault.build.VaultConstruction;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** The overseer's console without touching a class of Fission, which may not be there ({@link ReactorAccident} does the work). */
public final class SelfDestruct {
	/** Phases. */
	public static final int NO_REACTOR = 0, READY = 1, COUNTDOWN = 2, HEATING = 3, MELTING = 4, DESTROYED = 5;
	/** What is to happen. */
	public static final int MELTDOWN = 0, PROMPT = 1, BOTH = 2;
	public static final int MAX_SECONDS = 600;
	private static final boolean FISSION = FabricLoader.getInstance().isModLoaded("fission");

	private SelfDestruct() {
	}

	/** Registers what has to be there before the registries are frozen. */
	static void init() {
		if (FISSION) {
			ReactorAccident.init();
		}
	}

	public static boolean allowed(ServerPlayer player) {
		return VaultConstruction.allowed(player);
	}

	public static int phase(net.minecraft.server.level.ServerLevel level, BlockPos console) {
		return FISSION ? ReactorAccident.state(level, console, false).phase() : NO_REACTOR;
	}

	static void show(ServerPlayer player, BlockPos console, boolean open) {
		ServerPlayNetworking.send(player, FISSION ? ReactorAccident.state(player.level(), console, open)
				: new DestructStatePayload(console, open, NO_REACTOR, BlockPos.ZERO, 0, 0, 0, 0, false, 0));
	}

	public static void receive(ServerPlayer player, DestructPayload p) {
		if (!allowed(player) || player.blockPosition().distSqr(p.pos()) > 10 * 10 || !(player.level().getBlockEntity(p.pos()) instanceof DestructConsoleBlockEntity)) {
			return;
		}
		if (FISSION && p.action() == DestructPayload.START && p.mode() >= MELTDOWN && p.mode() <= BOTH) {
			ReactorAccident.start(player, p.pos(), p.mode(), p.breach() && p.mode() != MELTDOWN, Math.clamp(p.seconds(), 0, MAX_SECONDS));
		} else if (FISSION && p.action() == DestructPayload.ABORT) {
			ReactorAccident.abort(player, p.pos());
		}
		show(player, p.pos(), false);
	}

	public static void tick(MinecraftServer server) {
		if (FISSION) {
			ReactorAccident.tick();
		}
	}

	public static void clear() {
		if (FISSION) {
			ReactorAccident.clear();
		}
	}
}
