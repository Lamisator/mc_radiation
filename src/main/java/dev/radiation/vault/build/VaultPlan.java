package dev.radiation.vault.build;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What the vault builder is to build, and where each part lies. Lengths are in blocks; z runs away from the builder
 * block into the vault, x to the right.
 */
public record VaultPlan(int number, int depth, int quarters, boolean furnished, Set<Room> rooms) {
	public static final int MAX_DEPTH = 40;
	public static final int MAX_QUARTERS = 4;

	/** The rooms that can be chosen; the colour is that of the floor plan in the menu. */
	public enum Room {
		ATRIUM(0xFF8FA0AC), POWER(0xFFF0605A), OVERSEER(0xFFF2B33D), CAFETERIA(0xFFE08A4A), CLINIC(0xFFE4EAEE), WATER(0xFF58B4F0), HYDROPONICS(0xFF4CD07D),
		STORAGE(0xFFA98A5C), SECURITY(0xFF7E7BD8), CLASSROOM(0xFFD27BC8), WORKSHOP(0xFF9AA45A), RECREATION(0xFF45C4B8), QUARTERS(0xFF6C86B5);

		public final int color;

		Room(int color) {
			this.color = color;
		}

		public String key() {
			return "vault.radiation.room." + this.name().toLowerCase(Locale.ROOT);
		}
	}

	/** A part of the floor plan, walls not included. */
	public record Box(Room room, int x0, int z0, int x1, int z1) {
	}

	public VaultPlan {
		number = Mth.clamp(number, 0, 999);
		depth = Mth.clamp(depth, 0, MAX_DEPTH);
		quarters = Mth.clamp(quarters, 0, MAX_QUARTERS);
		rooms = rooms.isEmpty() ? EnumSet.noneOf(Room.class) : EnumSet.copyOf(rooms);
		rooms.remove(Room.QUARTERS);
	}

	public static VaultPlan standard(int depth) {
		return new VaultPlan(76, depth, 2, true, EnumSet.of(Room.ATRIUM, Room.POWER, Room.OVERSEER, Room.CAFETERIA, Room.CLINIC, Room.WATER, Room.STORAGE));
	}

	public boolean has(Room r) {
		return this.rooms.contains(r);
	}

	/** Whether the overseer looks down into the atrium from above the corridor. */
	public boolean officeUpstairs() {
		return this.has(Room.ATRIUM) && this.has(Room.OVERSEER);
	}

	/** The rooms along the corridor: the first on the right, the second on the left, and so on. */
	public List<Room> sideRooms() {
		List<Room> out = new ArrayList<>();
		for (Room r : Room.values()) {
			if (this.has(r) && r != Room.ATRIUM && !(r == Room.OVERSEER && this.officeUpstairs())) {
				out.add(r);
			}
		}
		for (int i = 0; i < this.quarters; i++) {
			out.add(Room.QUARTERS);
		}
		return out;
	}

	/** The front wall with the way in. */
	int frontZ() {
		return this.depth == 0 ? 2 : 3 + this.depth;
	}

	public int doorZ() {
		return this.frontZ() + 7;
	}

	/** The wall behind the gear room. */
	int gearWallZ() {
		return this.doorZ() + 9;
	}

	/** The wall where the corridor begins. */
	int corridorWallZ() {
		return this.gearWallZ() + (this.has(Room.ATRIUM) ? 16 : 0);
	}

	/** The wall at the far end. */
	public int endZ() {
		int pairs = (this.sideRooms().size() + 1) / 2;
		return Math.max(this.corridorWallZ() + 10 * pairs, this.corridorWallZ() + (this.officeUpstairs() ? 9 : 0));
	}

	/** The highest cell of the hull above the vault's floor. */
	public int height() {
		return (this.has(Room.ATRIUM) ? 11 : 7) + Blueprint.HULL_LAYERS;
	}

	/** The floor plan; the entrance and the corridor have no room. */
	public List<Box> boxes() {
		List<Box> out = new ArrayList<>();
		if (this.depth > 0) {
			out.add(new Box(null, -1, 2, 1, this.frontZ() - 1));
		}
		out.add(new Box(null, -4, this.frontZ() + 1, 4, this.doorZ() - 1));
		out.add(new Box(null, -8, this.doorZ() + 1, 8, this.gearWallZ() - 1));
		if (this.has(Room.ATRIUM)) {
			out.add(new Box(Room.ATRIUM, -8, this.gearWallZ() + 1, 8, this.corridorWallZ() - 1));
		}
		List<Room> side = this.sideRooms();
		int zw = this.corridorWallZ();
		if (!side.isEmpty()) {
			out.add(new Box(null, -1, zw + 1, 1, zw + 10 * ((side.size() + 1) / 2) - 1));
		}
		for (int i = 0; i < side.size(); i++) {
			int z = zw + 1 + 10 * (i / 2);
			out.add(i % 2 == 0 ? new Box(side.get(i), 3, z, 11, z + 8) : new Box(side.get(i), -11, z, -3, z + 8));
		}
		if (this.officeUpstairs()) {
			out.add(new Box(Room.OVERSEER, -5, zw + 1, 5, zw + 8));
		}
		return out;
	}

	public void write(FriendlyByteBuf buf) {
		buf.writeVarInt(this.number);
		buf.writeVarInt(this.depth);
		buf.writeVarInt(this.quarters);
		buf.writeBoolean(this.furnished);
		int mask = 0;
		for (Room r : this.rooms) {
			mask |= 1 << r.ordinal();
		}
		buf.writeVarInt(mask);
	}

	public static VaultPlan read(FriendlyByteBuf buf) {
		int number = buf.readVarInt();
		int depth = buf.readVarInt();
		int quarters = buf.readVarInt();
		boolean furnished = buf.readBoolean();
		int mask = buf.readVarInt();
		Set<Room> rooms = EnumSet.noneOf(Room.class);
		for (Room r : Room.values()) {
			if ((mask & 1 << r.ordinal()) != 0) {
				rooms.add(r);
			}
		}
		return new VaultPlan(number, depth, quarters, furnished, rooms);
	}
}
