package dev.radiation.network;

import dev.radiation.RadiationMod;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Server → client: what the overseer's console shows.
 *
 * @param open   open the screen, rather than only updating an open one
 * @param phase  see {@link dev.radiation.vault.SelfDestruct}
 * @param power  thermal, in watts
 * @param temp   hottest fuel, °C
 * @param ticks  left of the countdown
 */
public record DestructStatePayload(BlockPos pos, boolean open, int phase, BlockPos reactor, float power, float nominal, float temp, int mode, boolean breach, int ticks)
		implements CustomPacketPayload {
	public static final Type<DestructStatePayload> TYPE = new Type<>(RadiationMod.id("destruct_state"));
	public static final StreamCodec<FriendlyByteBuf, DestructStatePayload> CODEC = CustomPacketPayload.codec(
			(p, buf) -> {
				buf.writeBlockPos(p.pos);
				buf.writeBoolean(p.open);
				buf.writeVarInt(p.phase);
				buf.writeBlockPos(p.reactor);
				buf.writeFloat(p.power);
				buf.writeFloat(p.nominal);
				buf.writeFloat(p.temp);
				buf.writeVarInt(p.mode);
				buf.writeBoolean(p.breach);
				buf.writeVarInt(p.ticks);
			},
			buf -> new DestructStatePayload(buf.readBlockPos(), buf.readBoolean(), buf.readVarInt(), buf.readBlockPos(), buf.readFloat(), buf.readFloat(), buf.readFloat(),
					buf.readVarInt(), buf.readBoolean(), buf.readVarInt()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
