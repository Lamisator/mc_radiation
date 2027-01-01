package dev.radiation.vault.build;

import dev.radiation.computer.ComputerSetup;
import dev.radiation.vault.build.Blueprint.Frame;
import dev.radiation.vault.build.VaultPlan.Room;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.function.ToIntFunction;

/**
 * ComputerCraft's network cable through the vault, with sensors, terminals and a status board on it. It lies one block
 * below the power cable, under the floors, and comes up behind walls and under furniture in full-block modems, which are
 * as solid as the panels they replace. A shaft beside the entrance and one at the back take it to the surface.
 */
final class VaultNetwork {
	/** How deep under each floor the cable lies. */
	static final int LEVEL = -3;
	/** The shaft beside the entrance. */
	private static final int FRONT_Z = 4;
	private static final int FRONT_X = -8;
	/** The shaft at the back, beyond the rooms on the right. */
	private static final int REAR_X = 15;

	private final VaultArchitect a;
	private final Blueprint b;
	private final VaultPlan plan;
	private final Frame main;
	/** The first free height above the ground at a position. */
	private final ToIntFunction<BlockPos> surface;

	VaultNetwork(VaultArchitect a, ToIntFunction<BlockPos> surface) {
		this.a = a;
		this.b = a.b;
		this.plan = a.plan;
		this.main = a.floor(0);
		this.surface = surface;
	}

	// ------------------------------------------------------------------ cables

	/** From a height at (z, x) down under the floor, and there to the trunk in the middle. */
	private void drop(Frame m, int z, int y, int x) {
		for (int i = y; i > LEVEL; i--) {
			this.b.net(m, z, i, x);
		}
		this.cross(m, z, x);
	}

	private void cross(Frame m, int z, int x) {
		for (int i = 0; i <= Math.abs(x); i++) {
			this.b.net(m, z, LEVEL, i * Integer.signum(x));
		}
	}

	/** Like {@link #drop}, from below a position in another frame. */
	private void drop(Frame m, Frame f, int u, int y, int v) {
		Vec3i d = f.at(u, y, v).subtract(m.origin());
		Vec3i in = m.in().getUnitVec3i();
		Vec3i right = m.right().getUnitVec3i();
		this.drop(m, d.getX() * in.getX() + d.getZ() * in.getZ(), d.getY(), d.getX() * right.getX() + d.getZ() * right.getZ());
	}

	void trunk() {
		int first = Math.min(this.plan.frontZ() + 2, this.plan.doorZ() - 3);      // the sensor in the airlock, and the terminal
		int zw = this.plan.corridorWallZ();
		int end = this.plan.corridor() ? this.plan.corridorEndZ() - 1 : this.plan.gearWallZ();
		for (int z = first; z < zw - 1; z++) {
			this.b.net(this.main, z, LEVEL, 0);
		}
		int floors = this.plan.usedFloors();
		// down to the other floors beside the power cable
		for (int y = LEVEL; y >= LEVEL - VaultPlan.PITCH * (floors - 1) && floors > 1; y--) {
			this.b.net(this.main, zw - 1, y, 1);
		}
		for (int floor = 0; floor < floors && end >= zw; floor++) {
			Frame m = this.a.floor(floor);
			this.b.net(m, zw - 2, LEVEL, 0);
			// round the power cable that goes down in the middle
			for (int z = zw - 2; z <= zw; z++) {
				this.b.net(m, z, LEVEL, 1);
			}
			for (int z = zw; z <= end; z++) {
				this.b.net(m, z, LEVEL, 0);
			}
		}
		// to the shaft beside the entrance
		for (int z = FRONT_Z; z <= first; z++) {
			this.b.net(this.main, z, LEVEL, FRONT_X);
		}
		this.cross(this.main, first, FRONT_X);
	}

	// ------------------------------------------------------------------ what hangs on it

	private void sensor(Frame f, int u, int y, int v, String kind, String facing, String label, boolean outside) {
		CompoundTag tag = new CompoundTag();
		tag.putString("label", label);
		tag.putBoolean("outside", outside);
		this.b.wired(f, u, y, v, "radiation:" + kind + "_sensor[facing=" + facing + "]", Blueprint.GRID, this.a.data(tag));
	}

	/** A sensor set into a wall, a modem behind it, and the cable down in the concrete; {@code out}: away from the room. */
	private void inWall(Frame m, int z, int y, int x, String kind, String label) {
		int out = Integer.signum(x);
		this.sensor(m, z, y, x, kind, out > 0 ? "{l}" : "{r}", label, false);
		this.b.modem(m, z, y, x + out, true);
		this.drop(m, z, y - 1, x + out);
	}

	/** A computer on a modem that stands on the floor; the program starts with the page for its place. */
	private void terminal(Frame m, Frame f, int u, int v, String facing, String role) {
		this.b.modem(f, u, 0, v, true);
		this.computer(f, u, 1, v, facing, role);
		this.drop(m, f, u, -1, v);
	}

	private void computer(Frame f, int u, int y, int v, String facing, String role) {
		int number = this.plan.number();
		this.b.wired(f, u, y, v, "computercraft:computer_advanced[facing=" + facing + "]", Blueprint.START, be -> {
			if (be.getLevel() instanceof ServerLevel level) {
				int id = ComputerSetup.create(level.getServer(), "-- Vault " + number + ", " + role + "\n-- \"vault help\" tells what it can do\nshell.run(\"vault\", \"start\", \"" + role + "\")\n");
				CompoundTag tag = new CompoundTag();
				tag.putInt("ComputerId", id);
				tag.putString("Label", "Vault " + number + " " + role);
				tag.putBoolean("On", true);
				this.a.data(tag).accept(be);
			}
		});
	}

	/** The network, the sensors and the terminals outside the side rooms. */
	void draw() {
		this.trunk();
		Frame m = this.main;
		int zf = this.plan.frontZ();
		int zd = this.plan.doorZ();
		// between the entrance and the door: a terminal for those who come home
		this.terminal(m, m, zd - 3, -4, "{r}", "gate");
		// on the left if the elevator's lobby opens on the right
		this.inWall(m, zf + 2, 2, this.plan.spiral() ? -5 : 5, "radiation", "AIRLOCK");
		// behind the door; its console stands on the right of the terminal
		Frame gear = m.to(this.plan.gearWallZ() - 1, 0, 0, m.in().getOpposite());
		this.terminal(m, gear, 1, 2, "{out}", "door");
		this.inWall(m, zd + 4, 2, -9, "radiation", "GEAR ROOM");
		this.inWall(m, zd + 5, 2, -9, "motion", "GEAR ROOM");
		if (this.plan.has(Room.ATRIUM)) {
			this.inWall(m, this.plan.gearWallZ() + 6, 2, 9, "radiation", "ATRIUM");
			this.board(m.to(this.plan.gearWallZ() + 1, 0, 0, m.in()));
		}
		if (this.plan.officeUpstairs()) {
			this.office(m.to(this.plan.corridorWallZ() + 1, 6, 0, m.in()));
		}
		for (int floor = 1; floor < this.plan.usedFloors(); floor++) {
			int z = this.plan.corridorWallZ() + 3;
			this.sensor(this.a.floor(floor), z, 4, 1, "radiation", "down", "LEVEL " + (floor + 1), false);
			this.b.modem(this.a.floor(floor - 1), z, LEVEL, 1, true);
		}
		this.front();
		if (this.plan.corridor()) {
			this.rear();
		}
	}

	/** Seven by three monitors above the door from the gear room; the modem behind them is in that wall. */
	private void board(Frame f) {
		for (int v = -3; v <= 3; v++) {
			for (int y = 4; y <= 6; y++) {
				// the last one of each row comes when the others are there: it joins its row, and the rows each other
				this.b.wired(f, 0, y, v, "computercraft:monitor_advanced[facing={in}]", v == 3 ? Blueprint.START : Blueprint.GRID, v == 3 ? VaultNetwork::join : null);
			}
		}
		for (int y = -2; y <= 4; y++) {
			this.b.modem(f, -1, y, 2, y == 4);
		}
		this.cross(this.main, this.plan.gearWallZ(), 2);
	}

	/** Lets single monitors grow into one. */
	private static void join(BlockEntity be) {
		var level = be.getLevel();
		if (level != null) {
			be.getBlockState().getBlock().setPlacedBy(level, be.getBlockPos(), be.getBlockState(), null, ItemStack.EMPTY);
		}
	}

	/** Up through the corner of the first room on the left, and under the floor to the desk. */
	private void office(Frame f) {
		for (int y = -8; y <= -2; y++) {
			this.b.modem(f, 0, y, -5, false);
		}
		for (int u = 1; u <= 3; u++) {
			this.b.modem(f, u, -2, -5, false);
		}
		for (int v = -4; v <= 0; v++) {
			this.b.modem(f, 3, -2, v, false);
		}
		this.cross(this.main, this.plan.corridorWallZ() + 1, -5);
		this.b.modem(f, 3, -1, 0, false);
		this.b.modem(f, 3, 0, 0, false);
		this.computer(f, 3, 1, 0, "{in}", "overseer");
	}

	/** What a side room gets; f is the room's own frame. */
	void sideRoom(Frame m, Frame f, Room r) {
		switch (r) {
			case OVERSEER -> this.terminal(m, f, 3, 0, "{in}", "overseer");
			case SECURITY -> this.terminal(m, f, 2, -2, "{out}", "security");
			case POWER -> {
				if (this.b.grid) {
					for (int u : new int[]{3, 4}) {
						this.b.modem(f, u, 0, -2, true);
					}
					this.drop(m, f, 3, -1, -2);
				}
				this.terminal(m, f, 2, -4, "{r}", "power");
			}
			case WATER -> {
				// beside the purifier, over the edge of its basin
				this.b.modem(f, 0, 0, 4, true);
				this.b.modem(f, 0, -1, 4, false);
				this.drop(m, f, 0, -2, 4);
			}
			default -> {
			}
		}
	}

	/** Under the three radios of the studio, and the announcer's terminal. */
	void studio(Frame m, Frame f) {
		for (int v : new int[]{-3, 0, 3}) {
			this.b.modem(f, 8, 0, v, true);
			this.drop(m, f, 8, -1, v);
		}
		this.terminal(m, f, 4, 3, "{l}", "radio");
	}

	/**
	 * The reactor's level hangs on the cable of the floor above it. Its wires run in the wall between the control room and
	 * the hall: behind the core map, which stands for the reactor, to the terminal, and under the floor to the diode.
	 */
	void reactor(Frame r) {
		Frame above = this.a.floor(this.plan.usedFloors() - 1);
		for (int y = 1; y <= 4; y++) {
			this.b.modem(r, 7, y, 1, y == 1);
		}
		this.drop(above, r, 7, 5, 1);
		this.b.modem(r, 7, 1, 0, false);
		this.b.modem(r, 7, 1, -1, false);
		this.b.put(r, 6, 0, -1, "radiation:vault_wall_pipes");
		this.computer(r, 6, 1, -1, "{out}", "reactor");
		for (int v = -4; v <= 0; v++) {
			this.b.modem(r, 7, 2, v, false);
		}
		if (this.b.grid) {
			for (int y = -1; y <= 1; y++) {
				this.b.modem(r, 7, y, -4, false);
			}
			this.b.modem(r, 8, -1, -4, false);
			this.b.modem(r, 9, -1, -4, true);
		}
		this.sensor(r, 13, 4, -3, "radiation", "down", "REACTOR HALL", false);
		this.b.modem(r, 13, 5, -3, true);
		this.drop(above, r, 13, 5, -2);
	}

	// ------------------------------------------------------------------ outside

	/** Cable up to the ground, and on it a post with sensors on its sides. */
	private void post(Frame m, int z, int x, boolean weather, String label) {
		int ground = Math.min(this.b.maxY - 4, Math.max(this.surface.applyAsInt(m.at(z, 0, x)), m.origin().getY())) - m.origin().getY();
		for (int y = LEVEL; y < ground; y++) {
			this.b.net(m, z, y, x);
			if (y >= ground - 3) {
				this.b.expose(m.at(z, y, x));
			}
		}
		for (int y = ground; y <= ground + 1; y++) {
			this.b.modem(m, z, y, x, y > ground);
			this.b.expose(m.at(z, y, x));
		}
		int y = ground + 1;
		this.sensor(m, z, y, x - Integer.signum(x), "radiation", x > 0 ? "{l}" : "{r}", label, true);
		this.b.expose(m.at(z, y, x - Integer.signum(x)));
		if (weather) {
			this.sensor(m, z - 1, y, x, "motion", "{out}", label, true);
			this.sensor(m, z + 1, y, x, "seismic", "{in}", label, true);
			this.sensor(m, z, y + 1, x, "weather", "up", label, true);
			this.b.expose(m.at(z - 1, y, x));
			this.b.expose(m.at(z + 1, y, x));
			this.b.expose(m.at(z, y + 1, x));
		}
	}

	private void front() {
		this.post(this.main, FRONT_Z, FRONT_X, true, "SURFACE FRONT");
		// one more in the wall of the way in, on the left
		Frame top = new Frame(this.b.builder, this.main.in());
		this.sensor(top, 1, 1, -3, "radiation", "{r}", "ENTRANCE", true);
		this.b.modem(top, 1, 1, -4, true);
		for (int y = 0; y >= LEVEL; y--) {
			this.b.net(top, 1, y, -4);
		}
		for (int x = -4; x >= FRONT_X; x--) {
			this.b.net(top, 1, LEVEL, x);
		}
		for (int z = 1; z <= FRONT_Z; z++) {
			this.b.net(top, z, LEVEL, FRONT_X);
		}
	}

	private void rear() {
		int z = this.plan.corridorEndZ() - 3;
		this.cross(this.main, z, REAR_X);
		this.post(this.main, z, REAR_X, false, "SURFACE REAR");
	}
}
