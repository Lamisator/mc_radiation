package dev.radiation.vault;

import dev.radiation.vault.build.VaultConstruction;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;
import org.jspecify.annotations.Nullable;

/**
 * For operators only: a right-click opens a menu, and from there a whole vault is built behind the block, seen from
 * whoever placed it. Survives everything but an operator in creative mode.
 */
public class VaultBuilderBlock extends HorizontalDirectionalBlock implements GameMasterBlock {
	public VaultBuilderBlock(Properties properties) {
		super(properties);
		this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		builder.add(FACING);
	}

	/** Where the vault goes: away from the front. */
	public static Direction forward(BlockState state) {
		return state.getValue(FACING).getOpposite();
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
	}

	@Override
	protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
		if (level instanceof ServerLevel server && player instanceof ServerPlayer p) {
			if (VaultConstruction.allowed(p)) {
				VaultConstruction.openMenu(p, server, pos);
			} else {
				p.sendOverlayMessage(Component.translatable("vault.radiation.builder.operators").withStyle(ChatFormatting.RED));
			}
		}
		return InteractionResult.SUCCESS;
	}

	/** Can only be placed by operators. */
	public static class Item extends BlockItem {
		public Item(Block block, Properties properties) {
			super(block, properties);
		}

		@Override
		protected @Nullable BlockState getPlacementState(BlockPlaceContext context) {
			Player player = context.getPlayer();
			if (player != null && !player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
				if (!context.getLevel().isClientSide()) {
					player.sendOverlayMessage(Component.translatable("vault.radiation.builder.operators").withStyle(ChatFormatting.RED));
				}
				return null;
			}
			return super.getPlacementState(context);
		}
	}
}
