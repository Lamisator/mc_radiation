package dev.radiation.world;

import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** What the radiation at a place is made of: for {@code /radiation check} and, in plain words, for the Geiger counter. */
public final class Breakdown {
	/** Where radiation can come from; {@code located}: from one spot, so distance and direction help to find it. */
	public enum Kind {
		GROUND_FALLOUT(false), GROUND_ACTIVATED(false), GROUND_ZERO(false), GROUND_LASTING(false),
		WATER_FALLOUT(false), WATER_ACTIVATED(false), WATER_ZERO(false), WATER_LASTING(false), SHALLOW_WATER(false), SWALLOWED(false),
		CLOUD(true), OLD_GROUND_ZERO(true), ZONE(false), SOURCE(true), BLOCK(true), LOOSE(true);

		public final boolean located;

		Kind(boolean located) {
			this.located = located;
		}

		String key() {
			return "message.radiation.origin." + name().toLowerCase(Locale.ROOT);
		}
	}

	/** Contributions of the same kind and name, taken together; {@code nearest} is the closest of them. */
	public static final class Origin {
		public final Kind kind;
		public final String name;
		public double rads;
		public int count;
		@Nullable Vec3 nearest;

		Origin(Kind kind, String name) {
			this.kind = kind;
			this.name = name;
		}
	}

	/** At most this many lines; what is left is summed up in one more. */
	private static final int LINES = 8;
	/** Weaker than this (rad/s) is not worth a line of its own. */
	private static final double FAINT = 0.0005;

	private final Vec3 pos;
	private final List<Component> lines = new ArrayList<>();
	private final Map<String, Origin> origins = new LinkedHashMap<>();

	public Breakdown(Vec3 pos) {
		this.pos = pos;
	}

	void line(Component line) {
		lines.add(line);
	}

	void add(Kind kind, String name, @Nullable Vec3 at, double rads) {
		if (!(rads > 0)) return;
		Origin o = origins.computeIfAbsent(kind + "|" + name, k -> new Origin(kind, name));
		o.rads += rads;
		o.count++;
		if (at != null && (o.nearest == null || at.distanceToSqr(pos) < o.nearest.distanceToSqr(pos))) o.nearest = at;
	}

	/** What a diver swallows ({@link RadiationTracker#swallowed}), on top of what comes from outside. */
	public void swallowed(double rads) {
		add(Kind.SWALLOWED, "", null, rads);
	}

	/** One technical line per contribution ({@code /radiation check}). */
	public List<Component> lines() {
		return lines;
	}

	/** Strongest first. */
	public List<Origin> origins() {
		List<Origin> list = new ArrayList<>(origins.values());
		list.sort((a, b) -> Double.compare(b.rads, a.rads));
		return list;
	}

	/** What the Geiger counter says: where the radiation comes from, strongest first, each with its share. */
	public List<Component> describe() {
		List<Origin> list = origins();
		double total = 0;
		for (Origin o : list) total += o.rads;
		List<Component> out = new ArrayList<>();
		if (total < FAINT) {
			out.add(Component.translatable("message.radiation.origin.none").withStyle(ChatFormatting.GREEN));
			return out;
		}
		out.add(Component.translatable("message.radiation.origin.header").withStyle(ChatFormatting.GOLD));
		double rest = 0;
		for (Origin o : list) {
			if (out.size() > LINES || o.rads < FAINT) {
				rest += o.rads;
				continue;
			}
			out.add(row(text(o), o.rads, total));
		}
		if (rest >= FAINT) out.add(row(Component.translatable("message.radiation.origin.others"), rest, total));
		return out;
	}

	private static Component row(Component what, double rads, double total) {
		double share = rads / total * 100;
		return Component.translatable("message.radiation.origin.line", what, format(rads), share < 1 ? "<1" : String.format(Locale.ROOT, "%.0f", share))
				.withStyle(ChatFormatting.GRAY);
	}

	private Component text(Origin o) {
		MutableComponent what = switch (o.kind) {
			case BLOCK -> {
				Identifier id = Identifier.tryParse(o.name);
				Component block = id == null ? Component.literal(o.name) : BuiltInRegistries.BLOCK.getValue(id).getName();
				yield o.count > 1 ? Component.translatable("message.radiation.origin.blocks", o.count, block) : Component.translatable(o.kind.key(), block);
			}
			case ZONE, SOURCE -> Component.translatable(o.kind.key(), o.name);
			default -> Component.translatable(o.kind.key());
		};
		return o.kind.located && o.nearest != null ? what.append(", ").append(where(o, o.nearest)) : what;
	}

	/** "12 m north-east", "3 m below you"; for several, the nearest of them. */
	private Component where(Origin o, Vec3 at) {
		double dx = at.x - pos.x, dy = at.y - pos.y, dz = at.z - pos.z;
		double flat = Math.sqrt(dx * dx + dz * dz);
		String direction;
		double distance = Math.sqrt(flat * flat + dy * dy);
		if (distance < 1.5) {
			direction = "here";
		} else if (Math.abs(dy) > 2 * flat) {
			direction = dy > 0 ? "above" : "below";
		} else {
			String[] names = {"south", "south_west", "west", "north_west", "north", "north_east", "east", "south_east"};
			direction = names[Math.floorMod(Math.round((float) (Math.toDegrees(Math.atan2(-dx, dz)) / 45)), 8)];
		}
		Component where = Component.translatable("message.radiation.origin.at." + direction, String.format(Locale.ROOT, "%.0f", distance));
		return o.count > 1 ? Component.translatable("message.radiation.origin.nearest", where) : where;
	}

	public static String format(double rads) {
		return String.format(Locale.ROOT, rads >= 10 ? "%.1f" : rads >= 0.1 ? "%.2f" : "%.4f", rads);
	}
}
