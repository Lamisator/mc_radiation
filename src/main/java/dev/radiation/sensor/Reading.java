package dev.radiation.sensor;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Mth;

import java.util.List;
import java.util.Locale;

/** What a sensor last measured. Immutable, so that computers can read it from their own threads. */
public sealed interface Reading {
	/** The strength of the comparator signal, 0 to 15. */
	int signal();

	MutableComponent describe();

	default Component text(String label) {
		MutableComponent t = this.describe().withStyle(ChatFormatting.YELLOW);
		return label.isEmpty() ? t : Component.literal(label + ": ").append(t);
	}

	/** Dose rate in rad/s, the highest since the sensor was loaded or reset, and the contamination of the ground. */
	record Radiation(float rate, float peak, float ground) implements Reading {
		@Override
		public int signal() {
			// 1 from 0.01 rad/s, then three steps for every factor of ten
			return this.rate < 0.01F ? 0 : Mth.clamp(1 + (int) Math.floor(3 * (Math.log10(this.rate) + 2)), 1, 15);
		}

		@Override
		public MutableComponent describe() {
			return Component.translatable("sensor.radiation.radiation", String.format(Locale.ROOT, "%.2f", this.rate), String.format(Locale.ROOT, "%.2f", this.peak));
		}
	}

	/** Temperature in °C, wind direction in degrees it blows from, wind speed in m/s; rain is what falls right here. */
	record Weather(boolean raining, boolean thundering, String falling, double temperature, double windFrom, double windSpeed, int light) implements Reading {
		@Override
		public int signal() {
			return this.thundering ? 15 : this.raining ? 8 : 0;
		}

		@Override
		public MutableComponent describe() {
			String sky = this.thundering ? "thunder" : this.falling.equals("none") ? this.raining ? "overcast" : "clear" : this.falling;
			return Component.translatable("sensor.radiation.weather", Component.translatable("sensor.radiation.sky." + sky),
					String.format(Locale.ROOT, "%.0f", this.temperature), String.format(Locale.ROOT, "%.0f", this.windFrom), String.format(Locale.ROOT, "%.1f", this.windSpeed));
		}
	}

	/** Who and what the sensor sees. */
	record Motion(List<Contact> contacts) implements Reading {
		public record Contact(String name, String kind, double distance) {
		}

		public int count(String kind) {
			int n = 0;
			for (Contact c : this.contacts) {
				n += c.kind.equals(kind) ? 1 : 0;
			}
			return n;
		}

		@Override
		public int signal() {
			return Math.min(15, this.contacts.size());
		}

		@Override
		public MutableComponent describe() {
			return Component.translatable("sensor.radiation.motion", this.count("player"), this.count("monster"), this.count("animal"));
		}
	}

	/** The last blast; {@code time} is the game time, -1 before the first one. */
	record Seismic(long time, double magnitude, double distance, double bearing, long now) implements Reading {
		static final Seismic QUIET = new Seismic(-1, 0, 0, 0, 0);

		@Override
		public int signal() {
			return this.time >= 0 && this.now - this.time < 60 ? Mth.clamp((int) Math.round(this.magnitude * 2), 1, 15) : 0;
		}

		@Override
		public MutableComponent describe() {
			return this.time < 0 ? Component.translatable("sensor.radiation.seismic.quiet") : Component.translatable("sensor.radiation.seismic",
					String.format(Locale.ROOT, "%.1f", this.magnitude), (int) this.distance, (int) this.bearing, (this.now - this.time) / 20);
		}
	}
}
