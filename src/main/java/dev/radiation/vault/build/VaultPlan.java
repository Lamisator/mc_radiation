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
public record VaultPlan(int number, int depth, int floors, boolean spiral, int quarters, boolean furnished, boolean computers, Set<Room> rooms) {
	public static final int MAX_DEPTH = 120;
	public static final int MAX_FLOORS = 4;
	public static final int MAX_QUARTERS = 8;
	/** From one floor to the next: the room, its ceiling, the concrete between, the cable duct and the floor above. */
	public static final int PITCH = 8;
	/** One and a half turns of the spiral staircase, with enough headroom between them. */
	public static final int MIN_SPIRAL = 7;
	/** From the corridors to the far wall of the stairwell. */
	private static final int STAIRWELL = 9;

	/** The rooms that can be chosen; the colour is that of the floor plan in the menu. */
	public enum Room {
		ATRIUM(0xFF8FA0AC), POWER(0xFFF0605A), OVERSEER(0xFFF2B33D), CAFETERIA(0xFFE08A4A), CLINIC(0xFFE4EAEE), WATER(0xFF58B4F0), HYDROPONICS(0xFF4CD07D),
		STORAGE(0xFFA98A5C), SECURITY(0xFF7E7BD8), CLASSROOM(0xFFD27BC8), WORKSHOP(0xFF9AA45A), RECREATION(0xFF45C4B8), QUARTERS(0xFF6C86B5),
		/** Not a room along the corridor, but a level of its own below the last floor. */
		REACTOR(0xFF7CF0E0),
		STUDIO(0xFFF08FB0);

		public final int color;

		Room(int color) {
			this.color = color;
		}

		public String key() {
			return "vault.radiation.room." + this.name().toLowerCase(Locale.ROOT);
		}
	}

	/** Where the rooms go when there are several floors: living space first, machines at the bottom. */
	private static final List<Room> DOWNWARDS = List.of(Room.OVERSEER, Room.STUDIO, Room.SECURITY, Room.CLINIC, Room.CAFETERIA, Room.RECREATION, Room.CLASSROOM, Room.QUARTERS,
			Room.HYDROPONICS, Room.STORAGE, Room.WORKSHOP, Room.WATER, Room.POWER);

	/** A part of the floor plan, walls not included; floor 0 is the one with the entrance, the reactor's comes last. */
	public record Box(int floor, Room room, int x0, int z0, int x1, int z1) {
	}

	public VaultPlan {
		number = Mth.clamp(number, 0, 999);
		depth = Mth.clamp(depth, 0, MAX_DEPTH);
		floors = Mth.clamp(floors, 1, MAX_FLOORS);
		spiral = spiral && depth >= MIN_SPIRAL;
		quarters = Mth.clamp(quarters, 0, MAX_QUARTERS);
		rooms = rooms.isEmpty() ? EnumSet.noneOf(Room.class) : EnumSet.copyOf(rooms);
		rooms.remove(Room.QUARTERS);
	}

	public static VaultPlan standard(int depth) {
		return new VaultPlan(76, depth, 1, false, 2, true, false, EnumSet.of(Room.ATRIUM, Room.POWER, Room.OVERSEER, Room.CAFETERIA, Room.CLINIC, Room.WATER, Room.STORAGE));
	}

	public boolean has(Room r) {
		return this.rooms.contains(r);
	}

	/** Whether the overseer looks down into the atrium from above the corridor. */
	public boolean officeUpstairs() {
		return this.has(Room.ATRIUM) && this.has(Room.OVERSEER);
	}

	public boolean reactor() {
		return this.has(Room.REACTOR);
	}

	/** The same without what this game cannot build. */
	public VaultPlan without(Room r) {
		Set<Room> left = EnumSet.noneOf(Room.class);
		left.addAll(this.rooms);
		left.remove(r);
		return new VaultPlan(this.number, this.depth, this.floors, this.spiral, this.quarters, this.furnished, this.computers, left);
	}

	public VaultPlan withComputers(boolean on) {
		return new VaultPlan(this.number, this.depth, this.floors, this.spiral, this.quarters, this.furnished, on, this.rooms);
	}

	/** All rooms along the corridors. */
	public List<Room> sideRooms() {
		List<Room> out = new ArrayList<>();
		for (Room r : this.floors == 1 ? List.of(Room.values()) : DOWNWARDS) {
			if (r == Room.QUARTERS) {
				for (int i = 0; i < this.quarters; i++) {
					out.add(Room.QUARTERS);
				}
			} else if (this.has(r) && r != Room.ATRIUM && r != Room.REACTOR && !(r == Room.OVERSEER && this.officeUpstairs())) {
				out.add(r);
			}
		}
		return out;
	}

	/** Floors with rooms: no more than there are rooms to put on them. */
	public int usedFloors() {
		return Math.min(this.floors, Math.max(1, this.sideRooms().size()));
	}

	/** Floors the stairwell serves, the reactor's included. */
	public int levels() {
		return this.usedFloors() + (this.reactor() ? 1 : 0);
	}

	boolean stairs() {
		return this.levels() > 1;
	}

	/** The rooms along one floor's corridor: the first on the right, the second on the left, and so on. */
	public List<Room> sideRooms(int floor) {
		List<Room> all = this.sideRooms();
		int n = this.usedFloors();
		return floor >= n ? List.of() : all.subList(all.size() * floor / n, all.size() * (floor + 1) / n);
	}

	/** The front wall with the way in. */
	int frontZ() {
		return this.depth == 0 ? 2 : this.spiral ? 9 : 3 + this.depth;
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

	/** The wall behind the corridors, which are equally long on all floors; the reactor lies below them and needs its room. */
	int corridorEndZ() {
		int pairs = this.stairs() ? this.reactor() ? 2 : 1 : 0;
		for (int i = 0; i < this.usedFloors(); i++) {
			pairs = Math.max(pairs, (this.sideRooms(i).size() + 1) / 2);
		}
		return this.corridorWallZ() + 10 * pairs;
	}

	boolean corridor() {
		return this.corridorEndZ() > this.corridorWallZ();
	}

	/** The wall at the far end. */
	public int endZ() {
		return Math.max(this.corridorEndZ() + (this.stairs() ? STAIRWELL : 0), this.corridorWallZ() + (this.officeUpstairs() ? 9 : 0));
	}

	/** How far the lowest block lies below the floor with the entrance. */
	public int below() {
		return this.reactor() ? PITCH * this.usedFloors() + 7 : PITCH * (this.usedFloors() - 1) + (this.computers ? 3 : 2) + Blueprint.HULL_LAYERS;
	}

	/** How deep this vault can go if there are so many blocks between the builder and the bottom of the world; negative: it does not fit. */
	public int maxDepth(int room) {
		return Math.min(MAX_DEPTH, room - this.below());
	}

	/** The highest cell of the hull above the vault's floor. */
	public int height() {
		return (this.has(Room.ATRIUM) ? 11 : 7) + Blueprint.HULL_LAYERS;
	}

	/** The floor plan; the entrance, the corridors and the stairwell have no room. */
	public List<Box> boxes() {
		List<Box> out = new ArrayList<>();
		if (this.spiral) {
			out.add(new Box(0, null, -3, 2, 3, 8));
			// the elevator and its lobby
			out.add(new Box(0, null, 7, 3, 9, 5));
			out.add(new Box(0, null, 7, 7, 9, 11));
		} else if (this.depth > 0) {
			out.add(new Box(0, null, -1, 2, 1, this.frontZ() - 1));
		}
		out.add(new Box(0, null, -4, this.frontZ() + 1, 4, this.doorZ() - 1));
		out.add(new Box(0, null, -8, this.doorZ() + 1, 8, this.gearWallZ() - 1));
		if (this.has(Room.ATRIUM)) {
			out.add(new Box(0, Room.ATRIUM, -8, this.gearWallZ() + 1, 8, this.corridorWallZ() - 1));
		}
		int zw = this.corridorWallZ();
		int ze = this.corridorEndZ();
		for (int floor = 0; floor < this.usedFloors(); floor++) {
			if (this.corridor()) {
				out.add(new Box(floor, null, -1, zw + 1, 1, ze - 1));
			}
			List<Room> side = this.sideRooms(floor);
			for (int i = 0; i < side.size(); i++) {
				int z = zw + 1 + 10 * (i / 2);
				out.add(i % 2 == 0 ? new Box(floor, side.get(i), 3, z, 11, z + 8) : new Box(floor, side.get(i), -11, z, -3, z + 8));
			}
		}
		if (this.officeUpstairs()) {
			out.add(new Box(0, Room.OVERSEER, -5, zw + 1, 5, zw + 8));
		}
		if (this.reactor()) {
			// control room, machine hall, and the core in its shield
			out.add(new Box(this.usedFloors(), Room.REACTOR, -4, ze - 7, 4, ze - 1));
			out.add(new Box(this.usedFloors(), Room.REACTOR, 1, ze - 18, 8, ze - 9));
			out.add(new Box(this.usedFloors(), null, -11, ze - 19, -1, ze - 9));
		}
		if (this.stairs()) {
			for (int floor = 0; floor < this.levels(); floor++) {
				out.add(new Box(floor, null, -2, ze + 1, 2, floor == this.levels() - 1 ? ze + 2 : ze + 8));
			}
		}
		return out;
	}

	public void write(FriendlyByteBuf buf) {
		buf.writeVarInt(this.number);
		buf.writeVarInt(this.depth);
		buf.writeVarInt(this.floors);
		buf.writeBoolean(this.spiral);
		buf.writeVarInt(this.quarters);
		buf.writeBoolean(this.furnished);
		buf.writeBoolean(this.computers);
		int mask = 0;
		for (Room r : this.rooms) {
			mask |= 1 << r.ordinal();
		}
		buf.writeVarInt(mask);
	}

	public static VaultPlan read(FriendlyByteBuf buf) {
		int number = buf.readVarInt();
		int depth = buf.readVarInt();
		int floors = buf.readVarInt();
		boolean spiral = buf.readBoolean();
		int quarters = buf.readVarInt();
		boolean furnished = buf.readBoolean();
		boolean computers = buf.readBoolean();
		int mask = buf.readVarInt();
		Set<Room> rooms = EnumSet.noneOf(Room.class);
		for (Room r : Room.values()) {
			if ((mask & 1 << r.ordinal()) != 0) {
				rooms.add(r);
			}
		}
		return new VaultPlan(number, depth, floors, spiral, quarters, furnished, computers, rooms);
	}
}
