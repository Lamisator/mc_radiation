package dev.radiation.computer;

import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.PeripheralLookup;
import net.antwire.fission.block.entity.ReactorControllerBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;

import java.util.HashMap;
import java.util.Map;

/** Fission: a reactor, at its controller or at any of the panels in its control room (the nearest one within 32 blocks). */
public final class ReactorPeripheral extends Peripherals.AtBlock {
	private static final int RANGE = 32;

	private ReactorPeripheral(Level level, BlockPos pos) {
		super("fission_reactor", level, pos);
	}

	static void register() {
		String[] ids = {"reactor_controller", "reactor_console", "annunciator_panel", "core_map"};
		Block[] blocks = new Block[ids.length];
		for (int i = 0; i < ids.length; i++) {
			blocks[i] = BuiltInRegistries.BLOCK.getValue(Identifier.fromNamespaceAndPath("fission", ids[i]));
		}
		PeripheralLookup.get().registerForBlocks((level, pos, state, be, side) -> new ReactorPeripheral(level, pos.immutable()), blocks);
	}

	private ReactorControllerBlockEntity reactor() throws LuaException {
		if (this.level.getBlockEntity(this.pos) instanceof ReactorControllerBlockEntity r) {
			return r;
		}
		ReactorControllerBlockEntity best = null;
		if (this.level instanceof ServerLevel s) {
			for (ReactorControllerBlockEntity r : ReactorControllerBlockEntity.loaded(s)) {
				double d = r.getBlockPos().distSqr(this.pos);
				if (d <= RANGE * RANGE && (best == null || d < best.getBlockPos().distSqr(this.pos))) {
					best = r;
				}
			}
		}
		if (best == null) {
			throw new LuaException("No reactor within " + RANGE + " blocks");
		}
		return best;
	}

	/** Powers in watts, temperatures in °C, pressure in bar, water in kg, rods 0 (out) to 1 (in). */
	@LuaFunction(mainThread = true)
	public Map<String, Object> getStatus() throws LuaException {
		ReactorControllerBlockEntity r = this.reactor();
		Map<String, Object> m = new HashMap<>();
		m.put("power", r.thermalPower());
		m.put("nominal", r.nominal());
		m.put("setpoint", r.setpoint);
		m.put("auto", r.auto);
		m.put("scram", r.scram);
		m.put("trip", r.trip.isEmpty() ? "" : ReactorControllerBlockEntity.tripText(r.trip).getString());
		m.put("rods", r.rods);
		m.put("pressure", r.pressure);
		m.put("water", r.water);
		m.put("waterTemperature", r.waterTemp);
		m.put("fuelTemperature", r.fuelTemp);
		m.put("steam", r.steamOutRate);
		return m;
	}

	/** Drops the control rods. */
	@LuaFunction(mainThread = true)
	public void scram() throws LuaException {
		this.reactor().scram(ReactorControllerBlockEntity.tripKey("fission.trip.manual", "VAULT COMPUTER"));
	}

	/** After a SCRAM, once the rods are in and the cause is gone; true if it worked. */
	@LuaFunction(mainThread = true)
	public boolean reset() throws LuaException {
		return this.reactor().reset();
	}

	/** Lets the automatic control bring it to so many watts (thermal) and hold it there; false while it is tripped. */
	@LuaFunction(mainThread = true)
	public boolean setPower(double watts) throws LuaException {
		ReactorControllerBlockEntity r = this.reactor();
		if (r.scram) {
			return false;
		}
		r.setSetpoint(watts);
		r.setAuto(true);
		r.setChanged();
		return true;
	}
}
