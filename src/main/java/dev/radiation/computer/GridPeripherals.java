package dev.radiation.computer;

import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.PeripheralLookup;
import net.antwire.gridworks.block.entity.GridStorageBlockEntity;
import net.antwire.gridworks.block.entity.MeterBlockEntity;
import net.antwire.gridworks.block.entity.PowerDiodeBlockEntity;
import net.antwire.gridworks.grid.GridManager;
import net.antwire.gridworks.grid.VoltageClass;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/** Gridworks: batteries, meters and diodes. */
final class GridPeripherals {
	private GridPeripherals() {
	}

	static void register() {
		at("grid_storage", be -> be instanceof GridStorageBlockEntity ? new Storage(be.getLevel(), be.getBlockPos()) : null);
		at("electricity_meter", be -> be instanceof MeterBlockEntity ? new Meter(be.getLevel(), be.getBlockPos()) : null);
		at("power_diode", be -> be instanceof PowerDiodeBlockEntity ? new Diode(be.getLevel(), be.getBlockPos()) : null);
	}

	private static void at(String id, Function<BlockEntity, Peripherals.AtBlock> f) {
		Block b = BuiltInRegistries.BLOCK.getValue(Identifier.fromNamespaceAndPath("gridworks", id));
		PeripheralLookup.get().registerForBlocks((level, pos, state, be, side) -> be == null ? null : f.apply(be), b);
	}

	/** The network a block hangs on, in watts and watt hours. */
	private static Map<String, Object> network(Level level, BlockPos pos) {
		Map<String, Object> m = new HashMap<>();
		GridManager grid = GridManager.get();
		GridManager.Network n = grid == null || !(level instanceof ServerLevel s) ? null : grid.network(s, pos, VoltageClass.AC_230V);
		if (n != null) {
			m.put("supply", n.offered);
			m.put("demand", n.demanded);
			m.put("delivered", n.delivered);
			m.put("charging", n.charging);
			m.put("discharging", n.discharging);
			m.put("stored", n.storedWh);
			m.put("capacity", n.capacityWh);
			m.put("volts", n.volts);
			m.put("id", n.id);
		}
		return m;
	}

	public static final class Storage extends Peripherals.AtBlock {
		Storage(Level level, BlockPos pos) {
			super("grid_storage", level, pos);
		}

		/** Watt hours in this battery. */
		@LuaFunction(mainThread = true)
		public double getStored() {
			return this.level.getBlockEntity(this.pos) instanceof GridStorageBlockEntity s ? s.storedWh() : 0;
		}

		/** The 230 V network it belongs to: {id, supply, demand, delivered, charging, discharging, stored, capacity, volts}. */
		@LuaFunction(mainThread = true)
		public Map<String, Object> getNetwork() {
			return network(this.level, this.pos);
		}
	}

	public static final class Meter extends Peripherals.AtBlock {
		Meter(Level level, BlockPos pos) {
			super("electricity_meter", level, pos);
		}

		/** {name, power (W), energy (Wh)}. */
		@LuaFunction(mainThread = true)
		public Map<String, Object> getStatus() {
			return this.level.getBlockEntity(this.pos) instanceof MeterBlockEntity m ? Map.of("name", m.name(), "power", m.watts(), "energy", m.totalWh()) : Map.of();
		}

		@LuaFunction(mainThread = true)
		public Map<String, Object> getNetwork() {
			return network(this.level, this.pos);
		}
	}

	public static final class Diode extends Peripherals.AtBlock {
		Diode(Level level, BlockPos pos) {
			super("power_diode", level, pos);
		}

		/** Watts it lets through. */
		@LuaFunction(mainThread = true)
		public double getPower() {
			return this.level.getBlockEntity(this.pos) instanceof PowerDiodeBlockEntity d ? d.lastWatts() : 0;
		}
	}
}
