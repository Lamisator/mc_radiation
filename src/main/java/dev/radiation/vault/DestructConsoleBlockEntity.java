package dev.radiation.vault;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/** Remembers which reactor the console belongs to. One placed by hand belongs to none and takes the nearest. */
public class DestructConsoleBlockEntity extends BlockEntity {
	private @Nullable BlockPos reactor;

	public DestructConsoleBlockEntity(BlockPos pos, BlockState state) {
		super(VaultBlocks.DESTRUCT_CONSOLE_ENTITY, pos, state);
	}

	public @Nullable BlockPos reactor() {
		return this.reactor;
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		long at = input.getLongOr("reactor", Long.MIN_VALUE);
		this.reactor = at == Long.MIN_VALUE ? null : BlockPos.of(at);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (this.reactor != null) {
			output.putLong("reactor", this.reactor.asLong());
		}
	}
}
