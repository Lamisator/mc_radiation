package dev.radiation.computer;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.AttachedComputerSet;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import dan200.computercraft.api.peripheral.PeripheralLookup;
import dev.radiation.purifier.PurifierBlocks;
import dev.radiation.purifier.WaterPurifierBlockEntity;
import dev.radiation.sensor.Reading;
import dev.radiation.sensor.SensorBlock;
import dev.radiation.sensor.SensorBlockEntity;
import dev.radiation.sensor.Sensors;
import dev.radiation.vault.VaultAlarmLightBlock;
import dev.radiation.vault.VaultBlocks;
import dev.radiation.vault.VaultConsoleBlock;
import dev.radiation.vault.VaultDoorBlockEntity;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What computers can do with the blocks of this mod, and with those of Gridworks, Fission and Ham Radio in a vault. */
final class Peripherals {
	private Peripherals() {
	}

	static void register() {
		PeripheralLookup.get().registerForBlocks((level, pos, state, be, side) -> be instanceof SensorBlockEntity s ? sensor(s) : null, Sensors.BLOCKS.values().toArray(new Block[0]));
		PeripheralLookup.get().registerForBlocks((level, pos, state, be, side) -> new Door(level, pos.immutable()), VaultBlocks.VAULT_CONSOLE, VaultBlocks.VAULT_DOOR);
		PeripheralLookup.get().registerForBlocks((level, pos, state, be, side) -> new Alarm(level, pos.immutable()), VaultBlocks.ALARM_LIGHT);
		PeripheralLookup.get().registerForBlocks((level, pos, state, be, side) -> be instanceof WaterPurifierBlockEntity p ? new Purifier(p) : null, PurifierBlocks.WATER_PURIFIER);
		// other mods may register their blocks after this one
		ServerLifecycleEvents.SERVER_STARTING.register(server -> others());
	}

	private static boolean done;

	private static void others() {
		if (done) {
			return;
		}
		done = true;
		if (FabricLoader.getInstance().isModLoaded("gridworks")) {
			GridPeripherals.register();
		}
		if (FabricLoader.getInstance().isModLoaded("gridworks") && FabricLoader.getInstance().isModLoaded("fission")) {
			ReactorPeripheral.register();
		}
		if (FabricLoader.getInstance().isModLoaded("hamradio")) {
			RadioPeripheral.register();
		}
	}

	private static IPeripheral sensor(SensorBlockEntity s) {
		return switch (s.kind()) {
			case RADIATION -> new Radiation(s);
			case WEATHER -> new Weather(s);
			case MOTION -> new Motion(s);
			case SEISMIC -> new Seismic(s);
		};
	}

	/** A peripheral that stands for one block. */
	abstract static class AtBlock implements IPeripheral {
		final Level level;
		final BlockPos pos;
		private final String type;

		AtBlock(String type, Level level, BlockPos pos) {
			this.type = type;
			this.level = level;
			this.pos = pos;
		}

		@Override
		public String getType() {
			return this.type;
		}

		@Override
		public Object getTarget() {
			return this.level.getBlockEntity(this.pos);
		}

		@Override
		public boolean equals(@Nullable IPeripheral other) {
			return other != null && other.getClass() == this.getClass() && ((AtBlock) other).level == this.level && ((AtBlock) other).pos.equals(this.pos);
		}
	}

	// ------------------------------------------------------------------ sensors: their readings wait for nobody

	public abstract static class Sensor extends AtBlock {
		final SensorBlockEntity sensor;

		Sensor(SensorBlockEntity sensor) {
			super(sensor.kind().id, sensor.getLevel(), sensor.getBlockPos());
			this.sensor = sensor;
		}

		@Override
		public Object getTarget() {
			return this.sensor;
		}

		@LuaFunction
		public final String getLabel() {
			return this.sensor.label();
		}

		@LuaFunction(mainThread = true)
		public final void setLabel(String label) {
			this.sensor.setLabel(label);
		}

		/** Whether it stands outside the shelter. */
		@LuaFunction
		public final boolean isOutside() {
			return this.sensor.outside();
		}

		@LuaFunction(mainThread = true)
		public final void setOutside(boolean outside) {
			this.sensor.setOutside(outside);
		}
	}

	public static final class Radiation extends Sensor {
		Radiation(SensorBlockEntity s) {
			super(s);
		}

		private Reading.Radiation r() {
			return (Reading.Radiation) this.sensor.reading();
		}

		/** rad/s. */
		@LuaFunction
		public double getRadiation() {
			return this.r().rate();
		}

		@LuaFunction
		public double getPeak() {
			return Math.max(this.r().peak(), this.r().rate());
		}

		/** rad/s from the ground (or water) right in front of the sensor. */
		@LuaFunction
		public double getContamination() {
			return this.r().ground();
		}

		@LuaFunction(mainThread = true)
		public void resetPeak() {
			this.sensor.resetPeak();
		}
	}

	public static final class Weather extends Sensor {
		Weather(SensorBlockEntity s) {
			super(s);
		}

		@LuaFunction
		public Map<String, Object> getWeather() {
			Reading.Weather w = (Reading.Weather) this.sensor.reading();
			Map<String, Object> m = new HashMap<>();
			m.put("raining", w.raining());
			m.put("thundering", w.thundering());
			m.put("falling", w.falling());
			m.put("temperature", w.temperature());
			m.put("windFrom", w.windFrom());
			m.put("windSpeed", w.windSpeed());
			m.put("skyLight", w.light());
			return m;
		}
	}

	public static final class Motion extends Sensor {
		Motion(SensorBlockEntity s) {
			super(s);
		}

		/** A list of {name, kind, distance}; the kind is "player", "monster" or "animal". */
		@LuaFunction
		public List<Map<String, Object>> getContacts() {
			List<Map<String, Object>> out = new ArrayList<>();
			for (Reading.Motion.Contact c : ((Reading.Motion) this.sensor.reading()).contacts()) {
				out.add(Map.of("name", c.name(), "kind", c.kind(), "distance", c.distance()));
			}
			return out;
		}

		@LuaFunction
		public int getRange() {
			return SensorBlockEntity.MOTION_RANGE;
		}
	}

	/** Queues an event for every blast: "seismic_event", name, magnitude, distance, bearing. */
	public static final class Seismic extends Sensor {
		private final AttachedComputerSet computers = new AttachedComputerSet();

		Seismic(SensorBlockEntity s) {
			super(s);
		}

		private void felt(Reading.Seismic e) {
			this.computers.forEach(c -> c.queueEvent("seismic_event", c.getAttachmentName(), e.magnitude(), e.distance(), e.bearing()));
		}

		@Override
		public void attach(IComputerAccess computer) {
			this.computers.add(computer);
			this.sensor.listen(this, this::felt);
		}

		@Override
		public void detach(IComputerAccess computer) {
			this.computers.remove(computer);
			if (!this.computers.hasComputers()) {
				this.sensor.listen(this, null);
			}
		}

		/** The last blast {magnitude, distance, bearing, age in seconds}, or nil. */
		@LuaFunction
		public @Nullable Map<String, Object> getLastEvent() {
			Reading.Seismic e = (Reading.Seismic) this.sensor.reading();
			return e.time() < 0 ? null : Map.of("magnitude", e.magnitude(), "distance", e.distance(), "bearing", e.bearing(), "age", (e.now() - e.time()) / 20.0);
		}
	}

	// ------------------------------------------------------------------ the vault

	/** The door itself, or the one a console works. */
	public static final class Door extends AtBlock {
		Door(Level level, BlockPos pos) {
			super("vault_door", level, pos);
		}

		private VaultDoorBlockEntity door() throws LuaException {
			VaultDoorBlockEntity d = this.level.getBlockEntity(this.pos) instanceof VaultDoorBlockEntity here ? here : VaultConsoleBlock.nearestDoor(this.level, this.pos);
			if (d == null) {
				throw new LuaException("No vault door within " + VaultConsoleBlock.RANGE + " blocks");
			}
			return d;
		}

		/** {number, open, moving, locked, code (whether one is set)}. */
		@LuaFunction(mainThread = true)
		public Map<String, Object> getStatus() throws LuaException {
			VaultDoorBlockEntity d = this.door();
			return Map.of("number", d.number(), "open", d.isOpen(), "moving", d.isMoving(), "locked", d.isLocked(), "code", d.hasCode());
		}

		/** True, or false and why not. */
		@LuaFunction(mainThread = true)
		public Object[] open() throws LuaException {
			return this.move(true);
		}

		@LuaFunction(mainThread = true)
		public Object[] close() throws LuaException {
			return this.move(false);
		}

		private Object[] move(boolean open) throws LuaException {
			VaultDoorBlockEntity d = this.door();
			if (d.isLocked()) {
				return new Object[]{false, "locked"};
			}
			d.setOpen(open);
			return new Object[]{true};
		}

		/** Closes and locks it: no console opens it any more. */
		@LuaFunction(mainThread = true)
		public void lock() throws LuaException {
			this.door().setLocked(true);
		}

		/** unlock([code]): the code is needed if one is set. */
		@LuaFunction(mainThread = true)
		public Object[] unlock(IArguments args) throws LuaException {
			VaultDoorBlockEntity d = this.door();
			if (d.hasCode() && !d.isCode(args.optString(0, ""))) {
				return new Object[]{false, "wrong code"};
			}
			d.setLocked(false);
			return new Object[]{true};
		}

		@LuaFunction(mainThread = true)
		public boolean checkCode(String code) throws LuaException {
			return this.door().isCode(code);
		}

		/** setCode(new [, old]): the old one is needed if one is set; an empty one takes it away. */
		@LuaFunction(mainThread = true)
		public Object[] setCode(IArguments args) throws LuaException {
			VaultDoorBlockEntity d = this.door();
			String code = args.getString(0);
			if (code.length() > 16) {
				throw new LuaException("A code has up to 16 characters");
			}
			if (d.hasCode() && !d.isCode(args.optString(1, ""))) {
				return new Object[]{false, "wrong code"};
			}
			d.setCode(code);
			return new Object[]{true};
		}

		/** Switches the alarm lights around the door. */
		@LuaFunction(mainThread = true)
		public void setAlarm(boolean on) throws LuaException {
			VaultAlarmLightBlock.setNearby(this.level, this.door().getBlockPos(), on);
		}
	}

	public static final class Alarm extends AtBlock {
		Alarm(Level level, BlockPos pos) {
			super("alarm_light", level, pos);
		}

		@LuaFunction(mainThread = true)
		public void setLit(boolean on) {
			var s = this.level.getBlockState(this.pos);
			if (s.getBlock() instanceof VaultAlarmLightBlock) {
				this.level.setBlock(this.pos, s.setValue(VaultAlarmLightBlock.LIT, on), Block.UPDATE_ALL);
			}
		}

		@LuaFunction(mainThread = true)
		public boolean isLit() {
			var s = this.level.getBlockState(this.pos);
			return s.getBlock() instanceof VaultAlarmLightBlock && s.getValue(VaultAlarmLightBlock.LIT);
		}
	}

	public static final class Purifier extends AtBlock {
		private final WaterPurifierBlockEntity purifier;

		Purifier(WaterPurifierBlockEntity p) {
			super("water_purifier", p.getLevel(), p.getBlockPos());
			this.purifier = p;
		}

		/** {tank (bottles), pumping, working, progress (0-1), removedRads, power (share of what it needs)}. */
		@LuaFunction(mainThread = true)
		public Map<String, Object> getStatus() {
			return Map.of("tank", this.purifier.tank(), "pumping", this.purifier.pumping(), "working", this.purifier.working(), "progress", (double) this.purifier.progress(),
					"removedRads", (double) this.purifier.removedRads(), "power", this.purifier.power());
		}
	}
}
