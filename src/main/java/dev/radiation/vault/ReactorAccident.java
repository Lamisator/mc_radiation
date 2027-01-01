package dev.radiation.vault;

import dev.radiation.RadiationMod;
import dev.radiation.network.DestructStatePayload;
import net.antwire.fission.block.entity.ReactorControllerBlockEntity;
import net.antwire.fission.world.ReactorExplosion;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Accidents on purpose, with the reactors of Fission. After the countdown either the reactor goes prompt critical at once,
 * or its protection system is bypassed, the cooling water drained and the fuel heats up until it melts, about half a minute
 * later - or, with both, until it is about to, and then it explodes. Everything after that is Fission's: the blast, the
 * corium, the fire and the clouds. Until the first fuel melts it can be called off. Not saved: a restart calls it off too.
 */
final class ReactorAccident {
	/** A console placed by hand finds a reactor this far away. */
	private static final int RANGE = 96;
	/** The whole core's rods out at once. */
	private static final double SEVERITY = 1.4;
	/** °C per tick once the core is dry. */
	private static final double HEATING_RATE = 3;
	private static final int GIVE_UP = 20 * 240;
	/** Keeps the reactor going when everybody has run away: that is what the countdown is for. */
	private static final TicketType TICKET = Registry.register(BuiltInRegistries.TICKET_TYPE, RadiationMod.id("reactor_accident"),
			new TicketType(60L, TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION | TicketType.FLAG_KEEP_DIMENSION_ACTIVE));

	private static final Map<String, Run> RUNS = new HashMap<>();

	private static final class Run {
		final ServerLevel level;
		final BlockPos console, reactor;
		final int mode;
		final boolean breach;
		int countdown, heating;
		boolean drained, melting;

		Run(ServerLevel level, BlockPos console, BlockPos reactor, int mode, boolean breach, int countdown) {
			this.level = level;
			this.console = console;
			this.reactor = reactor;
			this.mode = mode;
			this.breach = breach;
			this.countdown = countdown;
		}
	}

	private ReactorAccident() {
	}

	static void init() {
	}

	private static String key(ServerLevel level, BlockPos reactor) {
		return level.dimension().identifier() + "|" + reactor.asLong();
	}

	private static boolean works(@Nullable ReactorControllerBlockEntity r) {
		return r != null && !r.destroyed && r.core != null && r.core.valid();
	}

	/** The console's own reactor, whatever has become of it, or for one without the nearest that works. */
	private static @Nullable ReactorControllerBlockEntity reactor(ServerLevel level, BlockPos console) {
		if (level.getBlockEntity(console) instanceof DestructConsoleBlockEntity c && c.reactor() != null) {
			return level.getBlockEntity(c.reactor()) instanceof ReactorControllerBlockEntity r ? r : null;
		}
		ReactorControllerBlockEntity best = null;
		for (ReactorControllerBlockEntity r : ReactorControllerBlockEntity.loaded(level)) {
			double d = r.getBlockPos().distSqr(console);
			if (works(r) && d <= RANGE * RANGE && (best == null || d < best.getBlockPos().distSqr(console))) {
				best = r;
			}
		}
		return best;
	}

	static DestructStatePayload state(ServerLevel level, BlockPos console, boolean open) {
		ReactorControllerBlockEntity r = reactor(level, console);
		if (r == null) {
			return new DestructStatePayload(console, open, SelfDestruct.NO_REACTOR, BlockPos.ZERO, 0, 0, 0, 0, false, 0);
		}
		Run run = RUNS.get(key(level, r.getBlockPos()));
		int phase = !works(r) ? SelfDestruct.DESTROYED : run == null ? SelfDestruct.READY : run.countdown > 0 ? SelfDestruct.COUNTDOWN
				: run.melting ? SelfDestruct.MELTING : SelfDestruct.HEATING;
		return new DestructStatePayload(console, open, phase, r.getBlockPos(), (float) r.thermalPower(), (float) r.nominal(), (float) r.hotTemp,
				run == null ? 0 : run.mode, run != null && run.breach, run == null ? 0 : run.countdown);
	}

	static void start(ServerPlayer player, BlockPos console, int mode, boolean breach, int seconds) {
		ServerLevel level = player.level();
		ReactorControllerBlockEntity r = reactor(level, console);
		if (!works(r) || RUNS.containsKey(key(level, r.getBlockPos()))) {
			return;
		}
		RadiationMod.LOGGER.warn("{} set the reactor at {} to self-destruct: {}{}, in {} s", player.getName().getString(), r.getBlockPos().toShortString(),
				new String[]{"meltdown", "prompt critical", "meltdown and explosion"}[mode], breach ? " through the containment" : "", seconds);
		RUNS.put(key(level, r.getBlockPos()), new Run(level, console.immutable(), r.getBlockPos().immutable(), mode, breach, 20 * seconds));
	}

	static void abort(ServerPlayer player, BlockPos console) {
		ServerLevel level = player.level();
		ReactorControllerBlockEntity r = reactor(level, console);
		Run run = r == null ? null : RUNS.get(key(level, r.getBlockPos()));
		if (run == null || run.melting) {
			return;
		}
		RUNS.remove(key(level, r.getBlockPos()));
		if (run.heating > 0) {
			// protection back on, rods in, and water from the emergency tanks
			r.rps = true;
			r.water = Math.max(r.water, 0.8 * r.capacity());
			r.scram(ReactorControllerBlockEntity.tripKey("fission.trip.manual", "OVERSEER"));
			r.setChanged();
		}
		RadiationMod.LOGGER.warn("{} called off the self-destruction of the reactor at {}", player.getName().getString(), r.getBlockPos().toShortString());
		tell(run, Component.translatable("vault.radiation.destruct.aborted").withStyle(ChatFormatting.GREEN));
	}

	private static void tell(Run run, Component text) {
		for (ServerPlayer p : run.level.players()) {
			if (Math.min(p.blockPosition().distSqr(run.console), p.blockPosition().distSqr(run.reactor)) < 160 * 160) {
				p.sendOverlayMessage(text);
			}
		}
	}

	private static void alarm(Run run) {
		run.level.playSound(null, run.console, VaultBlocks.VAULT_ALARM, SoundSource.BLOCKS, 3.0F, 1.0F);
		run.level.playSound(null, run.reactor.above(4), VaultBlocks.VAULT_ALARM, SoundSource.BLOCKS, 3.0F, 1.0F);
	}

	static void clear() {
		RUNS.clear();
	}

	static void tick() {
		for (Iterator<Run> it = RUNS.values().iterator(); it.hasNext(); ) {
			Run run = it.next();
			if (run.level.getGameTime() % 20 == 0) {
				run.level.getChunkSource().addTicketWithRadius(TICKET, ChunkPos.containing(run.reactor), 5);
			}
			if (!(run.level.getBlockEntity(run.reactor) instanceof ReactorControllerBlockEntity r) || !works(r) || run.heating > GIVE_UP) {
				it.remove();
			} else if (step(run, r)) {
				it.remove();
			}
		}
	}

	/** One tick; true when nothing is left to do. */
	private static boolean step(Run run, ReactorControllerBlockEntity r) {
		if (run.countdown > 0) {
			if (run.countdown % 20 == 0) {
				int s = run.countdown / 20;
				tell(run, Component.translatable("vault.radiation.destruct.count." + run.mode, s).withStyle(s <= 10 ? ChatFormatting.RED : ChatFormatting.GOLD));
				if (s % 4 == 0 || s <= 3) {
					alarm(run);
				}
			}
			run.countdown--;
			return false;
		}
		if (run.mode == SelfDestruct.PROMPT) {
			return explode(run, r);
		}
		run.melting |= r.scram && r.trip.startsWith("fission.trip.core_damage");
		if (run.heating++ % 80 == 0) {
			alarm(run);
		}
		if (run.heating % 20 == 0) {
			tell(run, Component.translatable(run.melting ? "vault.radiation.destruct.melting" : "vault.radiation.destruct.heating", Math.round(r.hotTemp)).withStyle(ChatFormatting.RED));
		}
		r.rps = false;
		r.auto = false;
		if (!run.melting) {
			// whoever presses SCRAM finds the button dead
			r.scram = false;
			r.trip = "";
			r.rodTarget = r.rods;
		}
		// nothing the feedwater pump still delivers stays in: on the hot fuel it would only burst the vessel
		run.drained |= r.water <= r.capacity() / 200;
		r.water = run.drained ? 0 : r.water - r.capacity() / 200;
		r.primePower(0.3 * r.nominal());      // neither dies out nor runs away while the water goes
		if (r.pressure > 70) {
			r.steam *= 70 / r.pressure;      // through the drain
		}
		if (run.drained) {
			r.setFuelTemp(Math.min(3600, r.fuelTemp + HEATING_RATE));
		}
		r.setChanged();
		if (run.mode == SelfDestruct.BOTH && (run.melting || r.hotTemp > ReactorControllerBlockEntity.MELT_TEMP - 60)) {
			return explode(run, r);
		}
		return false;
	}

	private static boolean explode(Run run, ReactorControllerBlockEntity r) {
		ReactorExplosion.explode(run.level, r, run.breach ? ReactorExplosion.EXTERNAL_MAX : SEVERITY, ReactorControllerBlockEntity.tripKey("fission.trip.excursion"), run.breach);
		return true;
	}
}
