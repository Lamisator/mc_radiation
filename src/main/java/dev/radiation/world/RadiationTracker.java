package dev.radiation.world;

import dev.radiation.RadiationMod;
import dev.radiation.config.RadiationConfig;
import dev.radiation.network.RadiationSettingsPayload;
import dev.radiation.network.RadiationStatusPayload;
import dev.radiation.registry.ModRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Iterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Server-side heart of the mod: computes exposure, accumulates rads and applies sickness. */
public final class RadiationTracker {
	private static final Identifier SICKNESS_MODIFIER = RadiationMod.id("radiation_sickness");
	private static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
	private static final int VISUALIZE_RANGE = 64;

	private static @Nullable RadiationSources sources;
	private static final Map<UUID, PlayerState> STATES = new HashMap<>();
	private static final Map<UUID, Long> VISUALIZERS = new HashMap<>();
	private static long ticks;

	private RadiationTracker() {
	}

	private static final class PlayerState {
		int stage = -1;
	}

	// ------------------------------------------------------------------ lifecycle

	public static void onServerStarted(MinecraftServer server) {
		sources = RadiationSources.load(server);
		RadiationEcology.reset();
		EmitterIndex.reset();
		Pulses.clear();
		Contamination.load(server);
		Regrowth.load(server);
		clearAbsorptionCache();
		STATES.clear();
		VISUALIZERS.clear();
		RadiationMod.LOGGER.info("Loaded {} radiation zones, {} sources and {} barrels",
				sources.zones.size(), sources.sources.size(), sources.barrels.size());
	}

	public static void onServerStopping(MinecraftServer server) {
		if (sources != null) {
			sources.save();
		}
		sources = null;
		Contamination.unload();
		Regrowth.unload();
		RadiationEcology.reset();
		EmitterIndex.reset();
		Pulses.clear();
		STATES.clear();
		VISUALIZERS.clear();
	}

	public static void saveSources() {
		if (sources != null) {
			sources.saveIfDirty();
			Contamination.saveIfDirty();
		}
	}

	/** The world has just been saved: what has withered in it is saved with it, so that the two always match. */
	public static void onWorldSaved() {
		Regrowth.save();
	}

	/** How many blocks withered by radiation are remembered, in all dimensions. */
	public static int witheredBlocks() {
		return Regrowth.count();
	}

	/** Re-reads radiation_sources.json, e.g. after it was edited by hand. */
	public static void reloadSources(MinecraftServer server) {
		sources = RadiationSources.load(server);
		RadiationEcology.reset();
	}

	public static RadiationSources sources() {
		if (sources == null) {
			throw new IllegalStateException("Radiation sources accessed while no server is running");
		}
		return sources;
	}

	public static void onPlayerJoin(ServerPlayer player) {
		STATES.remove(player.getUUID());
		ServerPlayNetworking.send(player, RadiationSettingsPayload.fromConfig(RadiationConfig.get()));
	}

	public static void onPlayerRespawn(ServerPlayer player) {
		STATES.remove(player.getUUID());
	}

	public static void onPlayerLeave(ServerPlayer player) {
		STATES.remove(player.getUUID());
		VISUALIZERS.remove(player.getUUID());
	}

	/** Resends the settings to everyone, e.g. after /radiation reload. */
	public static void broadcastSettings(MinecraftServer server) {
		RadiationSettingsPayload payload = RadiationSettingsPayload.fromConfig(RadiationConfig.get());
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			ServerPlayNetworking.send(player, payload);
			STATES.remove(player.getUUID());
		}
	}

	public static void tick(MinecraftServer server) {
		if (sources == null) {
			return;
		}
		ticks++;
		RadiationConfig config = RadiationConfig.get();
		if (ticks % config.updateIntervalTicks == 0) {
			float seconds = config.updateIntervalTicks / 20f;
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				updatePlayer(player, seconds, config);
			}
		}
		if (ticks % 10 == 0 && !VISUALIZERS.isEmpty()) {
			visualize(server);
		}
		if (config.ecology.enabled) {
			RadiationEcology.tick(server, config);
		}
		if (ticks % 100 == 0) {
			validateBarrels(server);
			validateEmitters(server);
			removeDecayed(server);
			sources.saveIfDirty();
			Contamination.saveIfDirty();
		}
	}

	// ------------------------------------------------------------------ per-player update

	private static void updatePlayer(ServerPlayer player, float seconds, RadiationConfig config) {
		PlayerState state = STATES.computeIfAbsent(player.getUUID(), id -> new PlayerState());
		boolean immune = !config.affectCreativeAndSpectator && (player.isCreative() || player.isSpectator());

		float protection = protection(player, config);
		float exposure = player.isAlive() ? exposureAt(player.level(), bodyCenter(player), null) * (1 - protection) : 0;
		if (player.isAlive() && player.isEyeInFluid(net.minecraft.tags.FluidTags.WATER)) {
			// diving in contaminated water: some of it gets swallowed, and a suit does not help with that
			exposure += swallowed(player, config);
		}

		float rads = getRads(player);
		float gain = immune ? 0 : exposure * seconds;
		float decay = config.naturalDecayPerSecond * seconds;
		float newRads = Mth.clamp(rads + gain - decay, 0, config.maxRads);
		setRads(player, newRads);

		float netRate = (immune ? 0 : exposure) - config.naturalDecayPerSecond;
		MobEffectInstance radAway = player.getEffect(ModRegistry.RADAWAY);
		if (radAway != null) {
			netRate -= config.radAwayTotalRads / config.radAwayDurationSeconds * (radAway.getAmplifier() + 1);
		}

		updateStage(player, state, newRads, config);

		if (newRads >= config.maxRads && !immune && player.isAlive()) {
			ServerLevel level = player.level();
			player.hurtServer(level, level.damageSources().source(ModRegistry.RADIATION_DAMAGE), Float.MAX_VALUE);
		}

		boolean canMeasure = !config.requireGeigerCounter || hasGeigerCounter(player);
		ServerPlayNetworking.send(player, new RadiationStatusPayload(newRads, canMeasure ? exposure : -1f, netRate, protection));
	}

	private static void updateStage(ServerPlayer player, PlayerState state, float rads, RadiationConfig config) {
		int stage = player.isAlive() ? config.stageIndexFor(rads) : -1;

		if (stage != state.stage) {
			int previous = state.stage;
			state.stage = stage;
			applyMaxHealthModifier(player, stage >= 0 ? config.stages.get(stage).maxHealthModifier : 0);
			if (stage > previous) {
				RadiationConfig.Stage info = config.stages.get(stage);
				player.sendOverlayMessage(Component.translatable("message.radiation.stage_worse", info.displayName()).withColor(info.argb() & 0xFFFFFF));
				player.level().playSound(null, player.getX(), player.getY(), player.getZ(), ModRegistry.RAD_WARNING, SoundSource.PLAYERS, 0.8f, 1f);
			} else if (stage >= 0) {
				RadiationConfig.Stage info = config.stages.get(stage);
				player.sendOverlayMessage(Component.translatable("message.radiation.stage_better", info.displayName()).withStyle(ChatFormatting.GREEN));
			} else if (previous >= 0 && player.isAlive()) {
				player.sendOverlayMessage(Component.translatable("message.radiation.cured").withStyle(ChatFormatting.GREEN));
			}
		}

		if (stage >= 0) {
			int duration = config.updateIntervalTicks + 60;
			player.addEffect(new MobEffectInstance(ModRegistry.RADIATION_SICKNESS, duration, stage, true, false, true));
			for (RadiationConfig.EffectEntry entry : config.stages.get(stage).effects) {
				Holder<MobEffect> effect = lookupEffect(entry.effect);
				if (effect != null) {
					player.addEffect(new MobEffectInstance(effect, duration, Math.max(0, entry.amplifier), true, false, true));
				}
			}
		}
	}

	/**
	 * A sick animal or villager: the effects of its stage, and the same share of its health lost as a player's (a
	 * stage that takes 8 of a player's 20 half-hearts takes 40 % of a cow's).
	 */
	public static void applySickness(net.minecraft.world.entity.LivingEntity mob, int stage, RadiationConfig config, int duration) {
		AttributeInstance maxHealth = mob.getAttribute(Attributes.MAX_HEALTH);
		double share = stage >= 0 ? config.stages.get(stage).maxHealthModifier / 20.0 : 0;
		if (maxHealth != null) {
			if (share == 0) {
				maxHealth.removeModifier(SICKNESS_MODIFIER);
			} else {
				maxHealth.addOrUpdateTransientModifier(new AttributeModifier(SICKNESS_MODIFIER, Math.max(-0.95, share), AttributeModifier.Operation.ADD_MULTIPLIED_BASE));
				if (mob.getHealth() > mob.getMaxHealth()) {
					mob.setHealth(mob.getMaxHealth());
				}
			}
		}
		if (stage < 0) {
			return;
		}
		mob.addEffect(new MobEffectInstance(ModRegistry.RADIATION_SICKNESS, duration, stage, true, false, true));
		for (RadiationConfig.EffectEntry entry : config.stages.get(stage).effects) {
			Holder<MobEffect> effect = lookupEffect(entry.effect);
			if (effect != null) {
				mob.addEffect(new MobEffectInstance(effect, duration, Math.max(0, entry.amplifier), true, false, true));
			}
		}
	}

	private static void applyMaxHealthModifier(ServerPlayer player, double amount) {
		AttributeInstance maxHealth = player.getAttribute(Attributes.MAX_HEALTH);
		if (maxHealth == null) {
			return;
		}
		if (amount == 0) {
			maxHealth.removeModifier(SICKNESS_MODIFIER);
		} else {
			maxHealth.addOrUpdateTransientModifier(new AttributeModifier(SICKNESS_MODIFIER, amount, AttributeModifier.Operation.ADD_VALUE));
			if (player.getHealth() > player.getMaxHealth()) {
				player.setHealth(player.getMaxHealth());
			}
		}
	}

	private static final Map<String, Optional<Holder<MobEffect>>> EFFECT_CACHE = new HashMap<>();

	private static @Nullable Holder<MobEffect> lookupEffect(String id) {
		return EFFECT_CACHE.computeIfAbsent(id, key -> {
			Identifier identifier = Identifier.tryParse(key);
			Optional<Holder<MobEffect>> holder = identifier == null ? Optional.empty()
					: BuiltInRegistries.MOB_EFFECT.get(identifier).map(h -> h);
			if (holder.isEmpty()) {
				RadiationMod.LOGGER.warn("Unknown effect '{}' in radiation config", key);
			}
			return holder;
		}).orElse(null);
	}

	public static void pulse(ServerLevel level, String key, Vec3 pos, float rads, float radius, int ticks) {
		Pulses.put(key, new Pulses.Pulse(dimensionId(level), pos.x, pos.y, pos.z, rads, radius, level.getGameTime() + ticks));
	}

	public static void endPulse(String key) {
		Pulses.remove(key);
	}

	public static void clearCaches() {
		EFFECT_CACHE.clear();
		clearAbsorptionCache();
		RadiationEcology.reset();
	}

	// ------------------------------------------------------------------ rads

	public static float getRads(ServerPlayer player) {
		Float rads = player.getAttached(ModRegistry.RADS);
		return rads == null ? 0 : rads;
	}

	public static void setRads(ServerPlayer player, float rads) {
		player.setAttached(ModRegistry.RADS, Mth.clamp(rads, 0, RadiationConfig.get().maxRads));
	}

	public static void addRads(ServerPlayer player, float delta) {
		setRads(player, getRads(player) + delta);
	}

	// ------------------------------------------------------------------ exposure

	public static Vec3 bodyCenter(ServerPlayer player) {
		return player.position().add(0, player.getBbHeight() * 0.5, 0);
	}

	/**
	 * Game time in a dimension. Worlds added by other mods may keep their own, months behind or ahead of the overworld's, and
	 * whatever decays there is stamped with it, so it must be compared with the same one. 0 while the dimension is not loaded:
	 * nothing ages (or is forgotten) there in the meantime.
	 */
	public static long timeIn(MinecraftServer server, String dimension) {
		Identifier id = Identifier.tryParse(dimension);
		ServerLevel level = id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
		return level == null ? 0 : level.getGameTime();
	}

	public static String dimensionId(Level level) {
		return level.dimension().identifier().toString();
	}

	/**
	 * Raw radiation (before personal protection) at a position.
	 *
	 * @param breakdown if not null, receives a human-readable line per contributing zone/source
	 */
	public static float exposureAt(ServerLevel level, Vec3 pos, @Nullable List<Component> breakdown) {
		// Atlas calls this one: the signature has to stay
		if (breakdown == null) return exposureAt(level, pos, null, false);
		Breakdown parts = new Breakdown(pos);
		float total = exposureAt(level, pos, parts, false);
		breakdown.addAll(parts.lines());
		return total;
	}

	/** {@link #exposureAt}, with what it is made of going into {@code breakdown}. */
	public static float analyse(ServerLevel level, Vec3 pos, Breakdown breakdown) {
		return exposureAt(level, pos, breakdown, false);
	}

	/**
	 * The part of the radiation at a position that gets into what grows or is stored there. By default (since 1.8.0)
	 * that is all of it: fallout, ground zero, zones and every point source, and with {@code food.gammaContaminates}
	 * also radiating blocks (corium, spent fuel...) and waste barrels. {@code food.notContaminating} leaves point sources
	 * out by name prefix, and {@code food.gammaContaminates = false} leaves out blocks and barrels (the 1.7.2 rules).
	 */
	public static float contaminationAt(ServerLevel level, Vec3 pos) {
		return exposureAt(level, pos, null, true);
	}

	/** Dose rate (rad/s) from the water swallowed while diving; protection does not help against it. */
	public static float swallowed(ServerPlayer player, RadiationConfig config) {
		if (!player.isAlive() || !player.isEyeInFluid(net.minecraft.tags.FluidTags.WATER)) return 0;
		return (float) (Contamination.waterDose(player.level(), player.getEyePosition()) * config.contamination.swallowedFactor);
	}

	private static boolean contaminates(RadiationSources.PointSource source, RadiationConfig config) {
		for (String prefix : config.food.notContaminating) {
			if (source.name.startsWith(prefix)) return false;
		}
		return true;
	}

	private static float exposureAt(ServerLevel level, Vec3 pos, @Nullable Breakdown breakdown, boolean forFood) {
		if (sources == null) {
			return 0;
		}
		RadiationConfig config = RadiationConfig.get();
		String dimension = dimensionId(level);
		float total = 0;

		for (RadiationSources.Zone zone : sources.zones) {
			if (zone.dimension.equals(dimension) && zone.contains(pos.x, pos.y, pos.z)) {
				// a hull of heavy shielding keeps out the part of the zone that lies outside it
				float value = zone.radsAt(pos.x, pos.y, pos.z) * Shelter.fromZone(level, pos, zone, config);
				total += value;
				if (breakdown != null) {
					breakdown.add(Breakdown.Kind.ZONE, zone.name, null, value);
					breakdown.line(Component.translatable("commands.radiation.check.zone", zone.name, String.format(Locale.ROOT, "%.2f", value)));
				}
			}
		}

		for (RadiationSources.PointSource source : sources.sources) {
			if (!source.dimension.equals(dimension) || forFood && !contaminates(source, config)) {
				continue;
			}
			Vec3 center = new Vec3(source.x, source.y, source.z);
			float value = pointExposure(level, center, null, pos, source.radsAt(level.getGameTime()), source.radius, source.falloff, source.shielded, config);
			if (value > 0 && !source.shielded && source.name.startsWith("nuke_")) {
				// ground zero of a nuclear blast lies all over the land: what counts is how well this place is enclosed
				value *= Shelter.fromFallout(level, pos, config);
			}
			if (value > 0) {
				total += value;
				if (breakdown != null) {
					Breakdown.Kind kind = source.name.startsWith("radioactive_cloud") ? Breakdown.Kind.CLOUD
							: source.name.startsWith("nuke_") ? Breakdown.Kind.OLD_GROUND_ZERO : Breakdown.Kind.SOURCE;
					breakdown.add(kind, kind == Breakdown.Kind.SOURCE ? source.name : "", center, value);
					breakdown.line(Component.translatable("commands.radiation.check.source", source.name, String.format(Locale.ROOT, "%.2f", value)));
				}
			}
		}

		double ground = Contamination.groundDose(level, pos, config, breakdown);
		if (ground > 0) {
			total += (float) ground;
			if (breakdown != null) {
				breakdown.line(Component.translatable("commands.radiation.check.ground", String.format(Locale.ROOT, "%.2f", ground)));
			}
		}
		double water = Contamination.waterDose(level, pos);
		if (water > 0) {
			total += (float) water;
			if (breakdown != null) {
				Contamination.waterOrigins(level, pos, water, breakdown);
				breakdown.line(Component.translatable("commands.radiation.check.water", String.format(Locale.ROOT, "%.2f", water)));
			}
		}

		if (forFood && !config.food.gammaContaminates) {
			return total;
		}

		total += (float) Pulses.exposure(level, pos, dimension, config, breakdown);

		if (breakdown == null) {
			total += (float) EmitterIndex.exposure(level, pos, sources, dimension, config);
		} else {
			// block by block, so the breakdown can name each one
			for (RadiationSources.Emitter e : sources.emitters) {
				if (!e.dimension.equals(dimension)) {
					continue;
				}
				double value = EmitterIndex.unshielded(e, pos);
				if (value <= EmitterIndex.NEGLIGIBLE) {
					continue;
				}
				BlockPos blockPos = new BlockPos(e.x, e.y, e.z);
				value *= transmission(level, Vec3.atCenterOf(blockPos), pos, blockPos, config);
				if (value > EmitterIndex.NEGLIGIBLE) {
					total += (float) value;
					breakdown.add(Breakdown.Kind.BLOCK, e.block, Vec3.atCenterOf(blockPos), value);
					breakdown.line(Component.translatable("commands.radiation.check.block", e.block,
							String.format(Locale.ROOT, "%d %d %d", e.x, e.y, e.z), String.format(Locale.ROOT, "%.2f", value)));
				}
			}
		}

		if (config.barrelRads > 0 && config.barrelRadius > 0) {
			for (RadiationSources.Barrel barrel : sources.barrels) {
				if (!barrel.dimension.equals(dimension)) {
					continue;
				}
				BlockPos blockPos = new BlockPos(barrel.x, barrel.y, barrel.z);
				float value = pointExposure(level, Vec3.atCenterOf(blockPos), blockPos, pos, config.barrelRads, config.barrelRadius,
						RadiationSources.Falloff.LINEAR, true, config);
				if (value > 0) {
					total += value;
					if (breakdown != null) {
						breakdown.add(Breakdown.Kind.BLOCK, BuiltInRegistries.BLOCK.getKey(ModRegistry.NUCLEAR_WASTE_BARREL).toString(), Vec3.atCenterOf(blockPos), value);
						breakdown.line(Component.translatable("commands.radiation.check.barrel",
								String.format(Locale.ROOT, "%d %d %d", barrel.x, barrel.y, barrel.z), String.format(Locale.ROOT, "%.2f", value)));
					}
				}
			}
		}
		return total;
	}

	private static float pointExposure(ServerLevel level, Vec3 center, @Nullable BlockPos ownBlock, Vec3 target, float rads, float radius,
			RadiationSources.Falloff falloff, boolean shielded, RadiationConfig config) {
		double distanceSqr = center.distanceToSqr(target);
		if (distanceSqr >= radius * radius) {
			return 0;
		}
		double value = rads * falloff.apply(Math.sqrt(distanceSqr), radius);
		if (shielded && value > 0) {
			value *= transmission(level, center, target, ownBlock, config);
		}
		return (float) value;
	}

	/** Fraction of a block's radiation that is absorbed by it as a shield; 0 for air and things that do not shield. */
	public static float absorption(BlockState state, RadiationConfig config) {
		float[] cache = absorptionCache;
		int id = net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.getId(state);
		if (id < 0 || id >= cache.length) {
			return computeAbsorption(state, config);
		}
		float a = cache[id];
		if (Float.isNaN(a)) {
			a = computeAbsorption(state, config);
			cache[id] = a;
		}
		return a;
	}

	private static float computeAbsorption(BlockState state, RadiationConfig config) {
		if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN)
				&& state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN)) {
			return 0;
		}
		if (isVaultDoor(state)) {
			return config.vaultDoorShielding;
		}
		if (state.is(SHIELDING_HEAVY)) {
			return config.heavyShielding;
		}
		if (state.is(SHIELDING_CONCRETE)) {
			return config.concreteShielding;
		}
		if (state.getFluidState().is(net.minecraft.tags.FluidTags.WATER)) {
			return state.isSolidRender() ? Math.max(config.waterShielding, config.shieldingPerBlock) : config.waterShielding;
		}
		return state.isSolidRender() ? config.shieldingPerBlock : 0;
	}

	static boolean isHeavy(BlockState state) {
		return state.is(SHIELDING_HEAVY) || isVaultDoor(state);
	}

	private static boolean isVaultDoor(BlockState state) {
		return state.is(dev.radiation.vault.VaultBlocks.VAULT_DOOR) || state.is(dev.radiation.vault.VaultBlocks.VAULT_DOOR_PART)
				|| state.is(dev.radiation.vault.VaultBlocks.VAULT_DOOR_FRAME);
	}

	/** Absorption per block state id (NaN = not looked up yet); emptied when the config or the block tags change. */
	private static volatile float[] absorptionCache = new float[0];

	public static void clearAbsorptionCache() {
		float[] fresh = new float[net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.size()];
		java.util.Arrays.fill(fresh, Float.NaN);
		absorptionCache = fresh;
		Shelter.clear();
	}

	public static final net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> SHIELDING_HEAVY =
			net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BLOCK, RadiationMod.id("shielding_heavy"));
	public static final net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> SHIELDING_CONCRETE =
			net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BLOCK, RadiationMod.id("shielding_concrete"));

	/** Fraction of radiation that gets through every block on the line between two points (each block counted once, 48 at most). */
	public static double transmission(ServerLevel level, Vec3 from, Vec3 to, @Nullable BlockPos ignore, RadiationConfig config) {
		double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
		int steps = (int) Math.ceil(Math.sqrt(dx * dx + dy * dy + dz * dz) * 4);
		int tx = Mth.floor(to.x), ty = Mth.floor(to.y), tz = Mth.floor(to.z);
		boolean skipOwn = ignore != null;
		int ix = skipOwn ? ignore.getX() : 0, iy = skipOwn ? ignore.getY() : 0, iz = skipOwn ? ignore.getZ() : 0;
		int minY = level.getMinY(), maxY = level.getMaxY();
		var chunks = level.getChunkSource();
		int chunkX = Integer.MIN_VALUE, chunkZ = Integer.MIN_VALUE;
		net.minecraft.world.level.chunk.LevelChunk chunk = null;
		int lx = Integer.MIN_VALUE, ly = Integer.MIN_VALUE, lz = Integer.MIN_VALUE;
		double through = 1;
		int count = 0;
		for (int i = 1; i < steps; i++) {
			double t = (double) i / steps;
			int x = Mth.floor(from.x + dx * t), y = Mth.floor(from.y + dy * t), z = Mth.floor(from.z + dz * t);
			if (x == lx && y == ly && z == lz) {
				continue;
			}
			lx = x;
			ly = y;
			lz = z;
			if (x == tx && y == ty && z == tz || skipOwn && x == ix && y == iy && z == iz || y < minY || y > maxY) {
				continue;
			}
			if (x >> 4 != chunkX || z >> 4 != chunkZ) {
				chunkX = x >> 4;
				chunkZ = z >> 4;
				chunk = chunks.getChunkNow(chunkX, chunkZ);
			}
			if (chunk == null) {
				continue;
			}
			var section = chunk.getSection(chunk.getSectionIndex(y));
			if (section.hasOnlyAir()) {
				continue;
			}
			float a = absorption(section.getBlockState(x & 15, y & 15, z & 15), config);
			if (a > 0) {
				through *= 1 - a;
				if (++count >= 48 || through < 1e-6) {
					break;
				}
			}
		}
		return through;
	}

	/** Counts distinct full solid blocks on the line between two points (capped at 32). */
	private static int solidBlocksBetween(ServerLevel level, Vec3 from, Vec3 to, @Nullable BlockPos ignore) {
		Vec3 delta = to.subtract(from);
		int steps = (int) Math.ceil(delta.length() * 4);
		BlockPos targetBlock = BlockPos.containing(to);
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		long last = Long.MIN_VALUE;
		int count = 0;
		for (int i = 1; i < steps; i++) {
			double t = (double) i / steps;
			cursor.set(from.x + delta.x * t, from.y + delta.y * t, from.z + delta.z * t);
			long packed = cursor.asLong();
			if (packed == last || cursor.equals(ignore) || cursor.equals(targetBlock)) {
				continue;
			}
			last = packed;
			if (level.isLoaded(cursor) && level.getBlockState(cursor).isSolidRender()) {
				if (++count >= 32) {
					break;
				}
			}
		}
		return count;
	}

	// ------------------------------------------------------------------ protection

	public static float protection(ServerPlayer player, RadiationConfig config) {
		float armor = 0;
		for (EquipmentSlot slot : ARMOR_SLOTS) {
			ItemStack stack = player.getItemBySlot(slot);
			if (!stack.isEmpty()) {
				Float value = config.protectiveItems.get(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
				if (value != null) {
					armor += value;
				}
			}
		}
		armor = Mth.clamp(armor, 0, 1);

		float radX = 0;
		MobEffectInstance resistance = player.getEffect(ModRegistry.RAD_RESISTANCE);
		if (resistance != null) {
			radX = (float) (1 - Math.pow(1 - config.radXResistance, resistance.getAmplifier() + 1));
		}
		float total = 1 - (1 - armor) * (1 - radX);
		return Mth.clamp(total, 0, config.maxProtection);
	}

	public static boolean hasGeigerCounter(ServerPlayer player) {
		return player.getInventory().contains(stack -> stack.is(ModRegistry.GEIGER_COUNTER));
	}

	// ------------------------------------------------------------------ barrels

	public static void addBarrel(ServerLevel level, BlockPos pos) {
		if (sources == null) {
			return;
		}
		String dimension = dimensionId(level);
		for (RadiationSources.Barrel barrel : sources.barrels) {
			if (barrel.is(dimension, pos.getX(), pos.getY(), pos.getZ())) {
				return;
			}
		}
		sources.barrels.add(new RadiationSources.Barrel(dimension, pos.getX(), pos.getY(), pos.getZ()));
		sources.markDirty();
	}

	/** Forgets emitters whose block was replaced by something else (only checked where the chunk is loaded). */
	private static void validateEmitters(MinecraftServer server) {
		List<String> gone = new ArrayList<>();
		for (RadiationSources.Emitter e : sources.emitters) {
			Identifier dimensionId = Identifier.tryParse(e.dimension);
			ServerLevel level = dimensionId == null ? null
					: server.getLevel(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, dimensionId));
			if (level == null) {
				continue;
			}
			BlockPos p = new BlockPos(e.x, e.y, e.z);
			if (!level.isLoaded(p)) {
				continue;
			}
			String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(level.getBlockState(p).getBlock()).toString();
			if (!id.equals(e.block)) {
				gone.add(e.key());
			}
		}
		for (String key : gone) {
			sources.removeEmitter(key);
		}
	}

	/** Forgets decaying sources once they are down to practically nothing (0.0005 rad/s). */
	private static void removeDecayed(MinecraftServer server) {
		boolean removed = sources.sources.removeIf(s -> {
			long now = timeIn(server, s.dimension);
			return s.halfLifeTicks > 0 && s.radsAt(now) < 0.0005f || s.lifetimeTicks > 0 && now - s.startTime >= s.lifetimeTicks;
		});
		if (removed) {
			sources.markDirty();
		}
	}

	/** Forgets barrels whose block is gone (broken, exploded, replaced by commands...). */
	private static void validateBarrels(MinecraftServer server) {
		Iterator<RadiationSources.Barrel> iterator = sources.barrels.iterator();
		while (iterator.hasNext()) {
			RadiationSources.Barrel barrel = iterator.next();
			Identifier dimensionId = Identifier.tryParse(barrel.dimension);
			ServerLevel level = dimensionId == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, dimensionId));
			if (level == null) {
				continue;
			}
			BlockPos pos = new BlockPos(barrel.x, barrel.y, barrel.z);
			if (level.isLoaded(pos) && !level.getBlockState(pos).is(ModRegistry.NUCLEAR_WASTE_BARREL)) {
				iterator.remove();
				sources.markDirty();
			}
		}
	}

	// ------------------------------------------------------------------ visualisation (/radiation show)

	public static void setVisualizing(ServerPlayer player, int seconds) {
		if (seconds <= 0) {
			VISUALIZERS.remove(player.getUUID());
		} else {
			VISUALIZERS.put(player.getUUID(), ticks + seconds * 20L);
		}
	}

	private static void visualize(MinecraftServer server) {
		Iterator<Map.Entry<UUID, Long>> iterator = VISUALIZERS.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<UUID, Long> entry = iterator.next();
			ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
			if (player == null || entry.getValue() < ticks) {
				iterator.remove();
				continue;
			}
			ServerLevel level = player.level();
			String dimension = dimensionId(level);
			Vec3 eye = player.position();
			DustParticleOptions zoneDust = new DustParticleOptions(0x40FF40, 1.5f);
			DustParticleOptions sourceDust = new DustParticleOptions(0xFF3030, 1.5f);
			DustParticleOptions barrelDust = new DustParticleOptions(0xFFD020, 1.2f);

			for (RadiationSources.Zone zone : sources.zones) {
				if (!zone.dimension.equals(dimension)) {
					continue;
				}
				double x0 = zone.minX, y0 = zone.minY, z0 = zone.minZ, x1 = zone.maxX + 1, y1 = zone.maxY + 1, z1 = zone.maxZ + 1;
				double[][] edges = {
						{x0, y0, z0, x1, y0, z0}, {x0, y1, z0, x1, y1, z0}, {x0, y0, z1, x1, y0, z1}, {x0, y1, z1, x1, y1, z1},
						{x0, y0, z0, x0, y1, z0}, {x1, y0, z0, x1, y1, z0}, {x0, y0, z1, x0, y1, z1}, {x1, y0, z1, x1, y1, z1},
						{x0, y0, z0, x0, y0, z1}, {x1, y0, z0, x1, y0, z1}, {x0, y1, z0, x0, y1, z1}, {x1, y1, z0, x1, y1, z1}};
				for (double[] e : edges) {
					line(level, player, zoneDust, eye, e[0], e[1], e[2], e[3], e[4], e[5]);
				}
			}
			for (RadiationSources.PointSource source : sources.sources) {
				if (source.dimension.equals(dimension)) {
					ring(level, player, sourceDust, eye, source.x, source.y, source.z, source.radius);
					line(level, player, sourceDust, eye, source.x, source.y - 1, source.z, source.x, source.y + 2, source.z);
				}
			}
			RadiationConfig config = RadiationConfig.get();
			for (RadiationSources.Barrel barrel : sources.barrels) {
				if (barrel.dimension.equals(dimension)) {
					ring(level, player, barrelDust, eye, barrel.x + 0.5, barrel.y + 0.5, barrel.z + 0.5, config.barrelRadius);
				}
			}
		}
	}

	private static void line(ServerLevel level, ServerPlayer player, DustParticleOptions dust, Vec3 eye,
			double x0, double y0, double z0, double x1, double y1, double z1) {
		double length = Math.sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0));
		int points = (int) Math.min(256, Math.ceil(length));
		for (int i = 0; i <= points; i++) {
			double t = points == 0 ? 0 : (double) i / points;
			particle(level, player, dust, eye, x0 + (x1 - x0) * t, y0 + (y1 - y0) * t, z0 + (z1 - z0) * t);
		}
	}

	private static void ring(ServerLevel level, ServerPlayer player, DustParticleOptions dust, Vec3 eye, double x, double y, double z, double radius) {
		int points = (int) Math.min(256, Math.max(16, radius * Math.PI * 2));
		for (int i = 0; i < points; i++) {
			double angle = Math.PI * 2 * i / points;
			particle(level, player, dust, eye, x + Math.cos(angle) * radius, y, z + Math.sin(angle) * radius);
		}
	}

	private static void particle(ServerLevel level, ServerPlayer player, DustParticleOptions dust, Vec3 eye, double x, double y, double z) {
		if (eye.distanceToSqr(x, y, z) < VISUALIZE_RANGE * VISUALIZE_RANGE) {
			level.sendParticles(player, dust, true, true, x, y, z, 1, 0, 0, 0, 0);
		}
	}
}
