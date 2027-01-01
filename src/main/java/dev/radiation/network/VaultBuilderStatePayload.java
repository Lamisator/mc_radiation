package dev.radiation.network;

import dev.radiation.RadiationMod;
import dev.radiation.vault.build.VaultPlan;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Server → client: opens the vault builder's menu.
 *
 * @param grid     whether Gridworks is there for the wiring
 * @param built    whether this block has built a vault that can be undone
 * @param inTheWay how many chests, machines and the like stand where the vault is to go; if any, it has to be confirmed
 */
public record VaultBuilderStatePayload(BlockPos pos, VaultPlan plan, int maxDepth, boolean grid, boolean built, int inTheWay) implements CustomPacketPayload {
	public static final Type<VaultBuilderStatePayload> TYPE = new Type<>(RadiationMod.id("vault_builder_state"));
	public static final StreamCodec<FriendlyByteBuf, VaultBuilderStatePayload> CODEC = CustomPacketPayload.codec(
			(payload, buf) -> {
				buf.writeBlockPos(payload.pos);
				payload.plan.write(buf);
				buf.writeVarInt(payload.maxDepth);
				buf.writeBoolean(payload.grid);
				buf.writeBoolean(payload.built);
				buf.writeVarInt(payload.inTheWay);
			},
			buf -> new VaultBuilderStatePayload(buf.readBlockPos(), VaultPlan.read(buf), buf.readVarInt(), buf.readBoolean(), buf.readBoolean(), buf.readVarInt()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
