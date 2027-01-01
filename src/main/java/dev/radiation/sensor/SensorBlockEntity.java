package dev.radiation.sensor;

import dev.radiation.sensor.SensorBlock.Kind;
import dev.radiation.world.Contamination;
import dev.radiation.world.RadiationTracker;
import dev.radiation.world.Wind;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Measures once a second and keeps the last reading. */
public class SensorBlockEntity extends BlockEntity {
	public static final int MOTION_RANGE = 16;
	private static final int MAX_CONTACTS = 32;
	/** Loaded seismic sensors, for {@link #blast}. */
	private static final Set<SensorBlockEntity> SEISMOMETERS = ConcurrentHashMap.newKeySet();

	private volatile String label = "";
	private volatile boolean outside;
	private volatile Reading reading;
	private float peak;
	private int signal;
	/** Called with every blast this sensor feels. */
	private final Map<Object, Consumer<Reading.Seismic>> listeners = new ConcurrentHashMap<>();

	public SensorBlockEntity(BlockPos pos, BlockState state) {
		super(Sensors.ENTITY, pos, state);
		this.reading = switch (this.kind()) {
			case RADIATION -> new Reading.Radiation(0, 0, 0);
			case WEATHER -> new Reading.Weather(false, false, "none", 15, 0, 0, 0);
			case MOTION -> new Reading.Motion(List.of());
			case SEISMIC -> Reading.Seismic.QUIET;
		};
	}

	public Kind kind() {
		return this.getBlockState().getBlock() instanceof SensorBlock b ? b.kind : Kind.RADIATION;
	}

	public Reading reading() {
		return this.reading;
	}

	public String label() {
		return this.label;
	}

	public void setLabel(String label) {
		this.label = label.strip().substring(0, Math.min(24, label.strip().length()));
		this.setChanged();
	}

	/** Whether it stands outside the shelter: the software compares what is outside with what is inside. */
	public boolean outside() {
		return this.outside;
	}

	public void setOutside(boolean outside) {
		this.outside = outside;
		this.setChanged();
	}

	public void resetPeak() {
		this.peak = 0;
	}

	public void listen(Object who, @Nullable Consumer<Reading.Seismic> listener) {
		if (listener == null) {
			this.listeners.remove(who);
		} else {
			this.listeners.put(who, listener);
		}
	}

	/** In front of the face, where it measures. */
	private Vec3 eye() {
		Direction d = this.getBlockState().getValue(SensorBlock.FACING);
		return Vec3.atCenterOf(this.worldPosition).add(0.7 * d.getStepX(), 0.7 * d.getStepY(), 0.7 * d.getStepZ());
	}

	static void tick(Level level, BlockPos pos, BlockState state, SensorBlockEntity sensor) {
		if (level instanceof ServerLevel server && Math.floorMod(level.getGameTime() + pos.asLong(), 20) == 0) {
			sensor.measure(server);
		}
	}

	private void measure(ServerLevel level) {
		Vec3 eye = this.eye();
		BlockPos front = BlockPos.containing(eye);
		switch (this.kind()) {
			case RADIATION -> {
				float rate = RadiationTracker.exposureAt(level, eye, null);
				this.peak = Math.max(this.peak, rate);
				this.reading = new Reading.Radiation(rate, this.peak, Contamination.at(level, front));
			}
			case WEATHER -> {
				Biome biome = level.getBiome(front).value();
				Biome.Precipitation p = level.isRaining() ? biome.getPrecipitationAt(front, level.getSeaLevel()) : Biome.Precipitation.NONE;
				// plains (0.8) have a pleasant 20 °C, snow falls below 0; nights are cooler, rain too
				double sun = Math.cos((level.getOverworldClockTime() % 24000 - 8000) / 24000.0 * 2 * Math.PI);
				double t = (biome.getBaseTemperature() - 0.15) * 30 - Math.max(0, front.getY() - level.getSeaLevel()) * 0.0375 + 4 * sun - (level.isRaining() ? 4 : 0);
				this.reading = new Reading.Weather(level.isRaining(), level.isThundering(), p.getSerializedName(), t,
						Mth.positiveModulo(Wind.towards(level) + 180, 360), Wind.speed(level), level.getBrightness(LightLayer.SKY, front));
			}
			case MOTION -> this.reading = new Reading.Motion(this.look(level, eye));
			case SEISMIC -> {
				SEISMOMETERS.add(this);
				Reading.Seismic s = (Reading.Seismic) this.reading;
				this.reading = new Reading.Seismic(s.time(), s.magnitude(), s.distance(), s.bearing(), level.getGameTime());
			}
		}
		this.signalChanged(level);
	}

	private void signalChanged(ServerLevel level) {
		int now = this.reading.signal();
		if (now != this.signal) {
			this.signal = now;
			level.updateNeighbourForOutputSignal(this.worldPosition, this.getBlockState().getBlock());
		}
	}

	/** Living things in front of the sensor that it has a clear view of. */
	private List<Reading.Motion.Contact> look(ServerLevel level, Vec3 eye) {
		Direction d = this.getBlockState().getValue(SensorBlock.FACING);
		List<Reading.Motion.Contact> out = new ArrayList<>();
		for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, new AABB(eye, eye).inflate(MOTION_RANGE), e -> e.isAlive() && !e.isSpectator() && !(e instanceof ArmorStand))) {
			Vec3 to = e.getBoundingBox().getCenter().subtract(eye);
			double distance = to.length();
			if (distance > MOTION_RANGE || to.dot(new Vec3(d.getStepX(), d.getStepY(), d.getStepZ())) < -0.5) {
				continue;
			}
			if (level.clip(new ClipContext(eye, eye.add(to), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, CollisionContext.empty())).getType() != HitResult.Type.MISS) {
				continue;
			}
			String kind = e instanceof Player ? "player" : e instanceof Enemy ? "monster" : "animal";
			out.add(new Reading.Motion.Contact(e.getName().getString(), kind, distance));
		}
		out.sort(Comparator.comparingDouble(Reading.Motion.Contact::distance));
		return List.copyOf(out.subList(0, Math.min(MAX_CONTACTS, out.size())));
	}

	/**
	 * An explosion goes off somewhere. Its magnitude grows by one for every factor of ten in energy (the cube of the
	 * power): a creeper makes 2, TNT 2.3. It is felt as far as the ground carries it: 64 blocks for a creeper, 20 times the
	 * power or more for what is bigger.
	 */
	public static void blast(ServerLevel level, Vec3 at, float power) {
		if (power <= 0.5F || SEISMOMETERS.isEmpty()) {
			return;
		}
		double magnitude = Math.log10(Math.pow(power, 3)) + 0.2;
		double range = power * Math.max(20, power);
		for (SensorBlockEntity s : SEISMOMETERS) {
			if (s.isRemoved() || s.level != level) {
				if (s.isRemoved()) {
					SEISMOMETERS.remove(s);
				}
				continue;
			}
			Vec3 to = at.subtract(Vec3.atCenterOf(s.worldPosition));
			double distance = to.length();
			if (distance > range) {
				continue;
			}
			Reading.Seismic last = (Reading.Seismic) s.reading;
			if (last.time() >= 0 && level.getGameTime() - last.time() < 40 && last.magnitude() >= magnitude) {
				continue;      // one large blast is many small ones in the game
			}
			double bearing = Mth.positiveModulo(Math.toDegrees(Math.atan2(to.x, -to.z)), 360);
			Reading.Seismic felt = new Reading.Seismic(level.getGameTime(), magnitude, distance, bearing, level.getGameTime());
			s.reading = felt;
			s.signalChanged(level);
			s.listeners.values().forEach(l -> l.accept(felt));
		}
	}

	@Override
	public void setRemoved() {
		super.setRemoved();
		SEISMOMETERS.remove(this);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		this.label = input.getStringOr("label", "");
		this.outside = input.getBooleanOr("outside", false);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putString("label", this.label);
		output.putBoolean("outside", this.outside);
	}
}
