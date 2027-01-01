package dev.radiation.network;

import dev.radiation.RadiationMod;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Client → server: a button of the overseer's console, or ({@link #REFRESH}) only the wish for a new reading. */
public record DestructPayload(BlockPos pos, int action, int mode, boolean breach, int seconds) implements CustomPacketPayload {
	public static final int REFRESH = 0, START = 1, ABORT = 2;
	public static final Type<DestructPayload> TYPE = new Type<>(RadiationMod.id("destruct"));
	public static final StreamCodec<FriendlyByteBuf, DestructPayload> CODEC = CustomPacketPayload.codec(
			(p, buf) -> {
				buf.writeBlockPos(p.pos);
				buf.writeVarInt(p.action);
				buf.writeVarInt(p.mode);
				buf.writeBoolean(p.breach);
				buf.writeVarInt(p.seconds);
			},
			buf -> new DestructPayload(buf.readBlockPos(), buf.readVarInt(), buf.readVarInt(), buf.readBoolean(), buf.readVarInt()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
