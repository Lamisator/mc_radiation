package dev.radiation.vault;

import dev.radiation.purifier.PurifierPower;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * An elevator. It stops wherever {@link ElevatorDoorBlock}s border on the shaft above it. Whoever steps into the cabin is
 * taken to the next stop; whoever walks up to a closed door, or uses it, calls the cabin. The cabin is no entity: server and
 * client move it alike between the same stops, and each keeps on its floor what it moves itself - the client its player,
 * the server everything else. With Gridworks it needs 230 V; without power the cabin sinks to the next stop below.
 */
public class ElevatorBlockEntity extends BlockEntity {
	public static final double MOVING_WATTS = 3000, IDLE_WATTS = 15;
	private static final int MAX_HEIGHT = 160;
	/** Blocks per tick, and per tick and tick. */
	private static final double SPEED = 0.4, ACCELERATION = 0.015, SINKING = 0.1;
	/** Ticks from stepping in to the departure. */
	private static final int BOARDING = 40;
	private static final Set<ElevatorBlockEntity> LOADED = Collections.newSetFromMap(new WeakHashMap<>());

	/** Heights of the stops over the shaft's floor, from the bottom up. */
	private final List<Integer> stops = new ArrayList<>();
	/** Height of the cabin's floor over the shaft's. */
	private double y;
	private double prevY;
	private double speed;
	private int target;
	private boolean synced;

	// server only
	private int called = -1;
	private boolean up = true;
	private int boarding;
	/** Everybody has left since the last arrival: who is in now wants to go. */
	private boolean fresh = true;
	/** Ticks until it leaves, once the doors are closing. */
	private int leaving;
	private int next;
	private double fraction;
	private long suppliedAt = Long.MIN_VALUE / 2;

	public ElevatorBlockEntity(BlockPos pos, BlockState state) {
		super(VaultBlocks.ELEVATOR_ENTITY, pos, state);
	}

	// ------------------------------------------------------------------ power

	public double demand() {
		return this.leaving > 0 || this.moving() || this.called >= 0 || this.boarding > 0 ? MOVING_WATTS : IDLE_WATTS;
	}

	public void supplied(double fraction, long gameTime) {
		this.fraction = fraction;
		this.suppliedAt = gameTime;
	}

	public boolean powered() {
		return !PurifierPower.gridworks() || this.level != null && this.level.getGameTime() - this.suppliedAt < 30 && this.fraction > 0.5;
	}

	// ------------------------------------------------------------------ the cabin

	public boolean moving() {
		return this.y != this.target;
	}

	/** Height of the cabin's floor over this block's top. */
	public double height(float partialTicks) {
		return Mth.lerp(partialTicks, this.prevY, this.y);
	}

	public int top() {
		return this.stops.isEmpty() ? 0 : this.stops.getLast();
	}

	public List<Integer> stops() {
		return List.copyOf(this.stops);
	}

	private double floor(double height) {
		return this.worldPosition.getY() + 1 + height;
	}

	private AABB cabin() {
		double x = this.worldPosition.getX() + 0.5, z = this.worldPosition.getZ() + 0.5;
		return new AABB(x - 1.5, this.floor(Math.min(this.y, this.prevY)) - 0.9, z - 1.5, x + 1.5, this.floor(this.y) + 2.5, z + 1.5);
	}

	private boolean inCabin(Entity e) {
		return Math.abs(e.getX() - this.worldPosition.getX() - 0.5) < 1.5 && Math.abs(e.getZ() - this.worldPosition.getZ() - 0.5) < 1.5
				&& e.getBoundingBox().intersects(this.cabin());
	}

	public static void tick(Level level, BlockPos pos, BlockState state, ElevatorBlockEntity be) {
		if (!level.isClientSide()) {
			LOADED.add(be);
			be.control(level);
		}
		be.prevY = be.y;
		be.move(level.isClientSide() || be.powered());
		for (Entity e : level.getEntities((Entity) null, be.cabin(), e -> !e.isSpectator() && !e.isPassenger() && be.inCabin(e))) {
			if (e instanceof Player p) {
				if (p.getAbilities().flying) {
					continue;
				}
				if (e instanceof ServerPlayer s) {
					// the client moves itself; here it neither falls nor flies
					s.resetFallDistance();
					s.connection.resetFlyingTicks();
					continue;
				}
				if (!p.isLocalPlayer()) {
					continue;
				}
			} else if (level.isClientSide()) {
				continue;
			}
			be.carry(e);
		}
	}

	private void carry(Entity e) {
		double floor = this.floor(this.y);
		Vec3 v = e.getDeltaMovement();
		if (e.getY() < floor || e.getY() <= this.floor(this.prevY) + 0.05 && v.y <= 0) {
			e.setPos(e.getX(), floor, e.getZ());
			e.setDeltaMovement(v.x, Math.max(0, v.y), v.z);
			e.setOnGround(true);
			e.resetFallDistance();
		}
	}

	private void move(boolean power) {
		double left = this.target - this.y;
		if (left == 0) {
			this.speed = 0;
			return;
		}
		double max = power ? SPEED : SINKING;
		// slow down in time
		double v = Math.min(Math.min(this.speed + ACCELERATION, max), Math.sqrt(2 * ACCELERATION * Math.abs(left)) + 0.01);
		this.speed = v;
		this.y = Math.abs(left) <= v ? this.target : this.y + Math.signum(left) * v;
	}

	// ------------------------------------------------------------------ control

	/** The door blocks (lower halves) at a stop. */
	private List<BlockPos> doors(Level level, int stop) {
		List<BlockPos> out = new ArrayList<>();
		for (Direction d : Direction.Plane.HORIZONTAL) {
			for (int i = -1; i <= 1; i++) {
				BlockPos p = this.worldPosition.relative(d, 2).relative(d.getClockWise(), i).above(1 + stop);
				BlockState s = level.getBlockState(p);
				if (s.getBlock() instanceof ElevatorDoorBlock && s.getValue(SlidingDoorBlock.HALF) == DoubleBlockHalf.LOWER && s.getValue(SlidingDoorBlock.FACING).getAxis() == d.getAxis()) {
					out.add(p);
				}
			}
		}
		return out;
	}

	private void scan(Level level) {
		List<Integer> found = new ArrayList<>();
		for (int i = 0; i <= MAX_HEIGHT && this.worldPosition.getY() + 2 + i <= level.getMaxY(); i++) {
			if (!this.doors(level, i).isEmpty()) {
				found.add(i);
			}
		}
		if (!found.equals(this.stops)) {
			this.stops.clear();
			this.stops.addAll(found);
			if (!found.contains(this.target)) {
				int y = this.target;
				this.target = found.stream().min(java.util.Comparator.comparingInt(s -> Math.abs(s - y))).orElse(0);
			}
			this.sync();
		}
	}

	private void setDoors(Level level, int stop, boolean open) {
		for (BlockPos p : this.doors(level, stop)) {
			BlockState s = level.getBlockState(p);
			if (s.getValue(SlidingDoorBlock.OPEN) != open && s.getBlock() instanceof ElevatorDoorBlock door) {
				door.setGroupOpen(level, p, open);
			}
		}
	}

	private boolean doorwayFree(Level level, int stop) {
		for (BlockPos p : this.doors(level, stop)) {
			if (!level.getEntitiesOfClass(Player.class, new AABB(p).expandTowards(0, 1, 0), q -> !q.isSpectator()).isEmpty()) {
				return false;
			}
		}
		return true;
	}

	private void control(Level level) {
		long time = level.getGameTime() + this.worldPosition.asLong();
		if (this.stops.isEmpty() ? time % 20 == 0 : time % 100 == 0) {
			this.scan(level);
		}
		if (this.stops.isEmpty()) {
			return;
		}
		if (this.moving()) {
			if (!this.powered() && this.target > this.y) {
				// the brake lets it down
				this.target = this.stops.stream().filter(s -> s <= this.y).max(Integer::compare).orElse(this.stops.getFirst());
				this.speed = 0;
				this.sync();
			}
			if (time % 30 == 0) {
				level.playSound(null, this.worldPosition.above(1 + (int) this.y), SoundEvents.MINECART_RIDING, SoundSource.BLOCKS, 0.25F, 0.6F);
			}
			this.boarding = 0;
			this.fresh = false;
			return;
		}
		if (this.called == this.target) {
			this.called = -1;
		}
		if (this.leaving > 0) {
			if (--this.leaving == 0) {
				if (!this.powered()) {
					this.next = this.target;
					this.called = -1;
				}
				if (this.next != this.target && this.doorwayFree(level, this.target)) {
					this.target = this.next;
					this.sync();
				}
			}
			return;
		}
		boolean inside = false;
		boolean near = false;
		for (Player p : level.players()) {
			if (p.isSpectator() || !p.isAlive()) {
				continue;
			}
			inside |= this.inCabin(p);
			double dx = p.getX() - this.worldPosition.getX() - 0.5, dz = p.getZ() - this.worldPosition.getZ() - 0.5;
			if (dx * dx + dz * dz > 6 * 6) {
				continue;
			}
			for (int stop : this.stops) {
				if (Math.abs(p.getY() - this.floor(stop)) > 1.5) {
					continue;
				}
				for (BlockPos d : this.doors(level, stop)) {
					AABB box = new AABB(d).expandTowards(0, 1, 0);
					if (stop == this.target) {
						near |= p.getBoundingBox().intersects(box.inflate(1.8, 0, 1.8));
					} else if (this.called < 0 && time % 5 == 0 && p.getBoundingBox().intersects(box.inflate(0.7, 0, 0.7))
							&& Vec3.directionFromRotation(0, p.getYRot()).dot(Vec3.atBottomCenterOf(d).subtract(p.position()).multiply(1, 0, 1).normalize()) > 0.7 && this.powered()) {
						this.call(stop);
					}
				}
			}
		}
		this.setDoors(level, this.target, inside || near || !this.doorwayFree(level, this.target));
		if (!inside) {
			this.fresh = true;
			this.boarding = 0;
		}
		if (this.called >= 0 && !inside) {
			this.leave(level, this.called);
		} else if (inside && this.stops.size() > 1 && (this.fresh || this.called >= 0)) {
			if (++this.boarding >= BOARDING && this.doorwayFree(level, this.target)) {
				if (this.powered()) {
					this.leave(level, this.called >= 0 ? this.called : this.following());
				} else if (this.boarding % 60 == 0) {
					for (Player p : level.players()) {
						if (this.inCabin(p)) {
							p.sendOverlayMessage(Component.translatable("block.radiation.vault_elevator.no_power").withStyle(ChatFormatting.RED));
						}
					}
				}
			}
		}
	}

	/** The next stop the way it was going, back from the last one. */
	private int following() {
		int i = this.stops.indexOf(this.target);
		if (this.up ? i == this.stops.size() - 1 : i == 0) {
			this.up = !this.up;
		}
		return this.stops.get(Math.clamp(i + (this.up ? 1 : -1), 0, this.stops.size() - 1));
	}

	private void leave(Level level, int stop) {
		this.boarding = 0;
		this.next = stop;
		this.up = stop > this.target;
		this.leaving = SlidingDoorBlockEntity.SLIDE_TICKS + 2;
		this.setDoors(level, this.target, false);
		level.playSound(null, this.worldPosition.above(2 + this.target), VaultBlocks.VAULT_CONSOLE_BEEP, SoundSource.BLOCKS, 0.7F, 1.2F);
	}

	private void call(int stop) {
		this.called = stop;
		if (this.level != null) {
			this.level.playSound(null, this.worldPosition.above(2 + stop), VaultBlocks.VAULT_CONSOLE_BEEP, SoundSource.BLOCKS, 0.7F, 1.0F);
		}
	}

	/** Somebody uses a landing door, from outside to call the cabin or from inside to leave at once. */
	static void call(Level level, BlockPos door, Player player) {
		for (ElevatorBlockEntity be : LOADED) {
			BlockPos p = be.worldPosition;
			if (be.isRemoved() || be.level != level || Math.abs(p.getX() - door.getX()) > 2 || Math.abs(p.getZ() - door.getZ()) > 2) {
				continue;
			}
			int stop = door.getY() - p.getY() - 1;
			if (!be.stops.contains(stop)) {
				continue;
			}
			if (!be.powered()) {
				player.sendOverlayMessage(Component.translatable("block.radiation.vault_elevator.no_power").withStyle(ChatFormatting.RED));
			} else if (!be.moving() && be.target == stop) {
				if (be.inCabin(player)) {
					be.fresh = true;
					be.boarding = BOARDING;
				}
			} else {
				be.call(stop);
				player.sendOverlayMessage(Component.translatable("block.radiation.vault_elevator.called").withStyle(ChatFormatting.YELLOW));
			}
			return;
		}
		player.sendOverlayMessage(Component.translatable("block.radiation.vault_elevator.none").withStyle(ChatFormatting.RED));
	}

	@Override
	public void setRemoved() {
		super.setRemoved();
		LOADED.remove(this);
	}

	// ------------------------------------------------------------------ data

	private void sync() {
		this.setChanged();
		if (this.level != null) {
			this.level.sendBlockUpdated(this.worldPosition, this.getBlockState(), this.getBlockState(), Block.UPDATE_CLIENTS);
		}
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		this.stops.clear();
		for (int s : input.getIntArray("stops").orElse(new int[0])) {
			this.stops.add(s);
		}
		this.target = input.getIntOr("target", 0);
		double y = input.getDoubleOr("y", this.target);
		// a cabin that is under way here is only corrected when it is far off
		if (!this.synced || Math.abs(y - this.y) > 1.5) {
			this.y = y;
			this.prevY = y;
			this.speed = input.getDoubleOr("speed", 0);
		}
		this.synced = true;
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putIntArray("stops", this.stops.stream().mapToInt(Integer::intValue).toArray());
		output.putInt("target", this.target);
		output.putDouble("y", this.y);
		output.putDouble("speed", this.speed);
	}

	@Override
	public @Nullable Packet<ClientGamePacketListener> getUpdatePacket() {
		return ClientboundBlockEntityDataPacket.create(this);
	}

	@Override
	public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
		return this.saveCustomOnly(registries);
	}
}
