package dev.radiation.network;

import dev.radiation.RadiationMod;
import dev.radiation.vault.build.VaultPlan;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Client → server: build this vault, or take the one built here away again. {@code force}: even over chests and machines. */
public record VaultBuilderPayload(BlockPos pos, VaultPlan plan, boolean undo, boolean force) implements CustomPacketPayload {
	public static final Type<VaultBuilderPayload> TYPE = new Type<>(RadiationMod.id("vault_builder"));
	public static final StreamCodec<FriendlyByteBuf, VaultBuilderPayload> CODEC = CustomPacketPayload.codec(
			(payload, buf) -> {
				buf.writeBlockPos(payload.pos);
				payload.plan.write(buf);
				buf.writeBoolean(payload.undo);
				buf.writeBoolean(payload.force);
			},
			buf -> new VaultBuilderPayload(buf.readBlockPos(), VaultPlan.read(buf), buf.readBoolean(), buf.readBoolean()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
