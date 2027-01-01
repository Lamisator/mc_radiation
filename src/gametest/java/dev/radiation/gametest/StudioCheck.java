package dev.radiation.gametest;

import dev.hamradio.block.RadioBlockEntity;
import dev.hamradio.power.GridPower;
import dev.hamradio.propagation.Station;
import dev.hamradio.radio.LogLine;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;

/** What Ham Radio makes of the vault's studio. Only loaded when that mod is there. */
final class StudioCheck {
	private StudioCheck() {
	}

	private static List<RadioBlockEntity> all(ServerLevel l, BlockPos middle) {
		List<RadioBlockEntity> out = new ArrayList<>();
		for (BlockPos p : BlockPos.betweenClosed(middle.offset(-4, -1, -4), middle.offset(4, 2, 4))) {
			if (l.getBlockEntity(p) instanceof RadioBlockEntity r) {
				out.add(r);
			}
		}
		return out;
	}

	/** Power, antennas and matching on the bands people will want. */
	static void radios(ServerLevel l, BlockPos middle, BiConsumer<Boolean, String> check) {
		List<RadioBlockEntity> radios = all(l, middle);
		check.accept(radios.size() == 3, "radios in the studio: " + radios.size());
		for (RadioBlockEntity r : radios) {
			Station s = Station.forRadio(l, r.getBlockPos(), r.model());
			long[] bands = switch (r.model()) {
				case HF_RIG -> new long[]{3_700_000, 7_150_000, 14_200_000, 21_300_000, 28_500_000};
				case STUDIO, BROADCAST -> new long[]{88_000_000, r.settings().frequency(), 107_000_000};
				default -> new long[]{145_500_000, 433_500_000};
			};
			StringBuilder t = new StringBuilder(r.model() + " " + s.antenna + " " + s.path.cableLength() + " m of cable, antenna " + (int) s.height + " m up, " + s.overhead + " overhead");
			boolean ok = s.path.antennaPos() != null && s.overhead == 0 && GridPower.isPowered(l, r.getBlockPos());
			for (long hz : bands) {
				var c = s.chain(hz, Math.min(r.settings().power(), 250));
				t.append(String.format(Locale.ROOT, "; %.1f MHz: %d W in, %.0f W radiated, SWR %.1f/%.1f", hz / 1e6, r.settings().power(), c.radiated(), c.radioSwr(), c.antennaSwr()));
				ok &= c.radioSwr() < 2 && c.radiated() > 20;
			}
			check.accept(ok, (GridPower.isPowered(l, r.getBlockPos()) ? "powered " : "NO POWER ") + t);
		}
	}

	static void onAir(ServerLevel l, BlockPos middle, BiConsumer<Boolean, String> check) {
		for (RadioBlockEntity r : all(l, middle)) {
			String last = "";
			int sent = 0;
			for (LogLine line : r.log()) {
				if (line.kind() == LogLine.TX) {
					sent++;
					last = line.callsign() + ": " + line.text();
				}
			}
			check.accept(r.beacon && (sent > 0 || r.model() == dev.hamradio.radio.RadioModel.STUDIO) && GridPower.isPowered(l, r.getBlockPos()),
					r.model() + " on the air, powered " + GridPower.isPowered(l, r.getBlockPos()) + ", sent " + sent + " " + last);
		}
	}
}
