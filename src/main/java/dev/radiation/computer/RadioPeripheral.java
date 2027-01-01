package dev.radiation.computer;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.PeripheralLookup;
import dev.hamradio.block.RadioBlock;
import dev.hamradio.block.RadioBlockEntity;
import dev.hamradio.power.GridPower;
import dev.hamradio.radio.LogLine;
import dev.hamradio.radio.Mode;
import dev.hamradio.radio.RadioModel;
import dev.hamradio.radio.RadioSettings;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Ham Radio: transceivers and broadcast stations. */
public final class RadioPeripheral extends Peripherals.AtBlock {
	private static final int MAX_TEXT = 200;

	private RadioPeripheral(Level level, BlockPos pos) {
		super("radio", level, pos);
	}

	static void register() {
		List<Block> radios = new ArrayList<>();
		for (Block b : BuiltInRegistries.BLOCK) {
			if (b instanceof RadioBlock) {
				radios.add(b);
			}
		}
		PeripheralLookup.get().registerForBlocks((level, pos, state, be, side) -> new RadioPeripheral(level, pos.immutable()), radios.toArray(new Block[0]));
	}

	private RadioBlockEntity radio() throws LuaException {
		if (this.level.getBlockEntity(this.pos) instanceof RadioBlockEntity r) {
			return r;
		}
		throw new LuaException("The radio is gone");
	}

	private static boolean broadcaster(RadioBlockEntity r) {
		return r.model() == RadioModel.STUDIO || r.model() == RadioModel.BROADCAST;
	}

	/** {model, broadcast, frequency (Hz), mode, power (W), on, powered, onAir, station, text}. */
	@LuaFunction(mainThread = true)
	public Map<String, Object> getStatus() throws LuaException {
		RadioBlockEntity r = this.radio();
		RadioSettings s = r.settings();
		Map<String, Object> m = new HashMap<>();
		m.put("model", r.model().displayName);
		m.put("kind", r.model().name().toLowerCase(java.util.Locale.ROOT));
		m.put("broadcast", broadcaster(r));
		m.put("frequency", s.frequency());
		m.put("mode", s.mode().label);
		m.put("power", s.power());
		m.put("on", s.on());
		m.put("powered", GridPower.isPowered(this.level, this.pos));
		m.put("onAir", r.beacon);
		m.put("station", broadcaster(r) ? r.stationName : r.stationCall);
		m.put("text", r.beaconText);
		return m;
	}

	@LuaFunction(mainThread = true)
	public void setOn(boolean on) throws LuaException {
		RadioBlockEntity r = this.radio();
		RadioSettings s = r.settings();
		r.setSettings(new RadioSettings(s.frequency(), s.mode(), s.power(), s.squelch(), s.shift(), s.tone(), on, s.wpm(), s.decoder(), s.volume(), s.att()));
	}

	/** In Hz; returns the one it is tuned to now. */
	@LuaFunction(mainThread = true)
	public double setFrequency(double hz) throws LuaException {
		RadioBlockEntity r = this.radio();
		r.setSettings(r.settings().withFrequency(Math.round(hz)));
		return r.settings().frequency();
	}

	/** "FM", "USB", "CW"... */
	@LuaFunction(mainThread = true)
	public void setMode(String mode) throws LuaException {
		RadioBlockEntity r = this.radio();
		for (Mode m : Mode.values()) {
			if (m.name().equalsIgnoreCase(mode) || m.label.equalsIgnoreCase(mode)) {
				r.setSettings(r.settings().withMode(m));
				return;
			}
		}
		throw new LuaException("No such mode: " + mode);
	}

	@LuaFunction(mainThread = true)
	public void setPower(int watts) throws LuaException {
		RadioBlockEntity r = this.radio();
		r.setSettings(r.settings().withPower(watts));
	}

	/** The name of a broadcast station, or the callsign a transceiver gives with its messages. */
	@LuaFunction(mainThread = true)
	public void setStation(String name) throws LuaException {
		RadioBlockEntity r = this.radio();
		String n = name.strip();
		if (broadcaster(r)) {
			r.stationName = n.substring(0, Math.min(32, n.length()));
		} else {
			r.stationCall = n.substring(0, Math.min(12, n.length()));
		}
		r.setChanged();
	}

	/** Puts a broadcast station on the air or takes it off; a transceiver repeats its message while it is on. */
	@LuaFunction(mainThread = true)
	public void setOnAir(boolean on) throws LuaException {
		RadioBlockEntity r = this.radio();
		r.beacon = on;
		r.nextBeacon = this.level.getGameTime();
		r.setChanged();
	}

	/** setMessage(text [, seconds]): what a transceiver repeats, and how often. */
	@LuaFunction(mainThread = true)
	public void setMessage(IArguments args) throws LuaException {
		RadioBlockEntity r = this.radio();
		if (broadcaster(r)) {
			throw new LuaException("A broadcast station plays its programme; messages are for transceivers");
		}
		String text = args.getString(0).replaceAll("\\p{Cntrl}", " ").strip();
		r.beaconText = text.substring(0, Math.min(MAX_TEXT, text.length()));
		r.beaconSeconds = Math.clamp(args.optInt(1, 60), 15, 3600);
		r.setChanged();
	}

	/** What it has heard and sent: a list of {time, call, text, mode, frequency, report, sent}, the latest last. */
	@LuaFunction(mainThread = true)
	public List<Map<String, Object>> getLog() throws LuaException {
		List<Map<String, Object>> out = new ArrayList<>();
		for (LogLine l : this.radio().log()) {
			if (l.kind() == LogLine.RX || l.kind() == LogLine.TX) {
				out.add(Map.of("time", l.time(), "call", l.callsign(), "text", l.text(), "mode", l.mode().label, "frequency", l.frequency(), "report", l.report(),
						"sent", l.kind() == LogLine.TX));
			}
		}
		return out;
	}
}
