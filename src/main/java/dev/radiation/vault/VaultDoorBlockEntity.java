package dev.radiation.vault;

import dev.radiation.api.RadiationApi;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * State and animation of a vault door. Opening: the screw arm behind the door extends and screws into the cog,
 * pulls it back into the vault, lets go, and the cog rolls aside. Closing plays it backwards. Both sides tick the
 * animation; the server only sends a block update when the door is toggled or reconfigured.
 */
public class VaultDoorBlockEntity extends BlockEntity {
	// animation timeline in ticks: the arm extends, screws its head into the door, pulls the door back,
	// unscrews and backs off, then the door rolls aside
	public static final int T_EXTEND = 25;
	public static final int T_SCREW = 45;
	public static final int T_PULL = 81;
	public static final int T_RELEASE = 95;
	public static final int TOTAL_TICKS = 175;
	/** How far the door is pulled back into the vault, in blocks. */
	public static final float PULL_DEPTH = 1.1F;
	/** How far it rolls aside, in blocks. */
	public static final float ROLL_DISTANCE = 5.3F;
	/** How far before and behind the door somebody is coming, in blocks. */
	private static final double OUTSIDE = 5, INSIDE = 3.5;
	/** With so much radiation outside (rad/s) it opens by itself only for those who want to come in. */
	private static final float DANGER = 0.5F;
	/** Radius used for the rolling rotation. */
	public static final float RADIUS = 2.45F;

	private int number = 1;
	private boolean rollLeft;
	private boolean open;
	/** Locked by the computers: consoles do not move it. */
	private boolean locked;
	/** What a computer has to know to unlock it; empty: nothing. */
	private String code = "";
	/** Opens when a player comes near, and closes again once nobody is. */
	private boolean auto = true;
	/** It was the player's coming that opened it; whoever opens it on purpose wants it open. */
	private boolean autoOpened;
	/** Closed on purpose: stays so until nobody is near. */
	private boolean held;
	private int alone;
	private int progress;
	private int prevProgress;
	private boolean ticked;
	/** Client only: whether the looping alarm for this door is currently playing. */
	public boolean alarmPlaying;

	public VaultDoorBlockEntity(BlockPos pos, BlockState state) {
		super(VaultBlocks.VAULT_DOOR_ENTITY, pos, state);
	}

	public int number() {
		return this.number;
	}

	public boolean rollLeft() {
		return this.rollLeft;
	}

	public boolean isOpen() {
		return this.open;
	}

	/** True while the door is opening or closing. */
	public boolean isMoving() {
		return this.open ? this.progress < TOTAL_TICKS : this.progress > 0;
	}

	public Direction facing() {
		return this.getBlockState().getValue(VaultDoorBlock.FACING);
	}

	/** Animation position in ticks, interpolated for rendering. */
	public float progress(float partialTicks) {
		return Mth.lerp(partialTicks, this.prevProgress, this.progress);
	}

	public void configure(int number, boolean rollLeft) {
		this.number = Mth.clamp(number, 0, 999);
		this.rollLeft = rollLeft;
		this.sync();
	}

	public boolean isAuto() {
		return this.auto;
	}

	public void setAuto(boolean auto) {
		this.auto = auto;
		this.sync();
	}

	public boolean isLocked() {
		return this.locked;
	}

	public boolean hasCode() {
		return !this.code.isEmpty();
	}

	public boolean isCode(String code) {
		return this.code.equals(code);
	}

	public void setCode(String code) {
		this.code = code;
		this.setChanged();
	}

	/** Locking also closes it. */
	public void setLocked(boolean locked) {
		if (locked) {
			this.setOpen(false);
		}
		this.locked = locked;
		this.sync();
	}

	/** What a button does now: a door that is just opening by itself is meant to open, and then stays so. */
	public boolean wouldOpen() {
		return !this.open || this.autoOpened && this.isMoving();
	}

	public void toggle() {
		this.setOpen(this.wouldOpen());
	}

	public void setOpen(boolean open) {
		if (this.level != null && !this.level.isClientSide()) {
			this.autoOpened = false;
			this.held = !open;
		}
		this.move(open);
	}

	/** Every half second on the server. */
	private void watch(ServerLevel level) {
		Direction out = this.facing();
		Vec3 centre = Vec3.atCenterOf(this.worldPosition);
		boolean near = false;
		boolean open = false;
		for (Player p : level.players()) {
			if (p.isSpectator() || !p.isAlive()) {
				continue;
			}
			Vec3 d = p.getBoundingBox().getCenter().subtract(centre);
			double before = d.x * out.getStepX() + d.z * out.getStepZ();
			double beside = Math.abs(d.x * out.getStepZ()) + Math.abs(d.z * out.getStepX());
			if (Math.abs(d.y) < 4 && beside < 3.8 && Math.abs(before) < OUTSIDE + 0.5) {
				near = true;
				open |= before > 0 || before > -INSIDE;
			}
		}
		// who comes from outside is let in; but it does not open for somebody inside while it is deadly out there
		if (open && !this.open && level.players().stream().noneMatch(p -> !p.isSpectator() && p.isAlive() && p.position().distanceToSqr(centre) < 64
				&& p.position().subtract(centre).dot(out.getUnitVec3()) > 0)) {
			open = RadiationApi.exposureAt(level, centre.add(out.getUnitVec3().scale(3))) < DANGER;
		}
		if (near) {
			this.alone = 0;
			if (open && !this.open && !this.held && !this.locked) {
				this.move(true);
				this.autoOpened = true;
			}
		} else {
			this.held = false;
			if (this.open && this.autoOpened && ++this.alone >= 8) {
				this.alone = 0;
				this.move(false);
				this.autoOpened = false;
			}
		}
	}

	private void move(boolean open) {
		if (this.level == null || this.level.isClientSide() || open == this.open || open && this.locked) {
			return;
		}
		this.open = open;
		BlockState state = this.getBlockState();
		if (open) {
			VaultDoorBlock.removeParts(this.level, this.worldPosition, state.getValue(VaultDoorBlock.FACING));
			this.level.setBlock(this.worldPosition, state.setValue(VaultDoorBlock.OPEN, true), Block.UPDATE_ALL);
		}
		this.level.playSound(null, this.worldPosition, open ? VaultBlocks.VAULT_DOOR_OPEN : VaultBlocks.VAULT_DOOR_CLOSE, SoundSource.BLOCKS, 3.0F, 1.0F);
		VaultAlarmLightBlock.setNearby(this.level, this.worldPosition, true);
		this.sync();
	}

	public static void tick(Level level, BlockPos pos, BlockState state, VaultDoorBlockEntity door) {
		door.ticked = true;
		door.prevProgress = door.progress;
		if (level.isClientSide() && door.isMoving() && !door.alarmPlaying) {
			door.alarmPlaying = true;
			dev.radiation.util.ClientHooks.vaultAlarm.accept(door);
		}
		if (level instanceof ServerLevel server && door.auto && (level.getGameTime() + pos.asLong()) % 10 == 0) {
			door.watch(server);
		}
		if (door.open && door.progress < TOTAL_TICKS) {
			door.progress++;
		} else if (!door.open && door.progress > 0) {
			door.progress--;
			if (door.progress == 0 && !level.isClientSide()) {
				VaultDoorBlock.placeParts(level, pos, state.getValue(VaultDoorBlock.FACING));
				level.setBlock(pos, state.setValue(VaultDoorBlock.OPEN, false), Block.UPDATE_ALL);
				door.setChanged();
			}
		}
		if (!level.isClientSide() && door.progress != door.prevProgress && (door.progress == TOTAL_TICKS || door.progress == 0)) {
			door.setChanged();
			VaultAlarmLightBlock.setNearby(level, pos, false);
		}
	}

	private void sync() {
		this.setChanged();
		if (this.level != null) {
			BlockState state = this.getBlockState();
			this.level.sendBlockUpdated(this.worldPosition, state, state, Block.UPDATE_ALL);
		}
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		this.number = Mth.clamp(input.getIntOr("number", 1), 0, 999);
		this.rollLeft = input.getBooleanOr("roll_left", false);
		this.open = input.getBooleanOr("open", false);
		this.locked = input.getBooleanOr("locked", false);
		this.code = input.getStringOr("code", "");
		this.auto = input.getBooleanOr("auto", true);
		this.autoOpened = input.getBooleanOr("auto_opened", false);
		this.held = input.getBooleanOr("held", false);
		int synced = Mth.clamp(input.getIntOr("progress", this.open ? TOTAL_TICKS : 0), 0, TOTAL_TICKS);
		// a running client animation is only corrected when it has drifted noticeably
		if (!this.ticked || Math.abs(synced - this.progress) > 10) {
			this.progress = synced;
			this.prevProgress = synced;
		}
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putInt("number", this.number);
		output.putBoolean("roll_left", this.rollLeft);
		output.putBoolean("open", this.open);
		output.putBoolean("locked", this.locked);
		output.putString("code", this.code);
		output.putBoolean("auto", this.auto);
		output.putBoolean("auto_opened", this.autoOpened);
		output.putBoolean("held", this.held);
		output.putInt("progress", this.progress);
	}

	@Override
	public @Nullable Packet<ClientGamePacketListener> getUpdatePacket() {
		return ClientboundBlockEntityDataPacket.create(this);
	}

	@Override
	public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
		CompoundTag tag = this.saveCustomOnly(registries);
		tag.remove("code");      // not for the players' eyes
		return tag;
	}
}
