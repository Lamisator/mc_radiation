package dev.radiation.client;

import dev.radiation.RadiationMod;
import dev.radiation.network.RadiationSettingsPayload;
import dev.radiation.network.RadiationStatusPayload;
import dev.radiation.client.vault.AlarmLightRenderer;
import dev.radiation.client.vault.SlidingDoorRenderer;
import dev.radiation.client.vault.VaultAlarmSound;
import dev.radiation.client.vault.VaultDoorRenderer;
import dev.radiation.client.vault.VaultDoorScreen;
import dev.radiation.util.ClientHooks;
import dev.radiation.vault.VaultBlocks;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.BlockEntityRendererRegistry;
import net.minecraft.client.Minecraft;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;

public class RadiationClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		AutoLanguage.apply();
		ClientConfig.load();

		ClientPlayNetworking.registerGlobalReceiver(RadiationStatusPayload.TYPE, (payload, context) -> ClientRadiationState.onStatus(payload));
		ClientPlayNetworking.registerGlobalReceiver(RadiationSettingsPayload.TYPE, (payload, context) -> ClientRadiationState.onSettings(payload));
		ClientPlayNetworking.registerGlobalReceiver(dev.radiation.network.VaultBuilderStatePayload.TYPE,
				(payload, context) -> context.client().gui.setScreen(new dev.radiation.client.vault.VaultBuilderScreen(payload)));
		ClientPlayNetworking.registerGlobalReceiver(dev.radiation.network.DestructStatePayload.TYPE,
				(payload, context) -> dev.radiation.client.vault.DestructScreen.receive(payload));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ClientRadiationState.reset());
		ClientPlayNetworking.registerGlobalReceiver(dev.radiation.network.CloudPayload.TYPE,
				(payload, context) -> context.client().execute(() -> CloudRenderer.receive(payload)));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(CloudRenderer::clear));
		net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents.COLLECT_SUBMITS.register(CloudRenderer::render);

		ClientTickEvents.END_CLIENT_TICK.register(GeigerCounterSound::tick);
		GeigerCommand.register();
		// contaminated food shows the rads it gives, in red right under its name (clean food shows nothing)
		net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback.EVENT.register((stack, context, flag, lines) -> {
			float rads = dev.radiation.food.FoodContamination.of(stack);
			if (rads <= 0 || lines.isEmpty()) return;
			lines.add(1, net.minecraft.network.chat.Component.translatable("tooltip.radiation.contamination", dev.radiation.food.FoodContamination.format(rads))
					.withStyle(net.minecraft.ChatFormatting.RED));
		});
		net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback.EVENT.register((stack, context, flag, lines) -> {
			if (stack.getItem() instanceof dev.radiation.thirst.CanteenItem && !lines.isEmpty()) {
				lines.add(1, net.minecraft.network.chat.Component.translatable("tooltip.radiation.canteen",
						dev.radiation.thirst.CanteenItem.servings(stack), dev.radiation.thirst.CanteenItem.capacity()).withStyle(net.minecraft.ChatFormatting.AQUA));
			}
		});
		HudElementRegistry.addLast(RadiationMod.id("rad_meter"), new RadMeterHud());
		ThirstHud.register();
		ClientTickEvents.END_CLIENT_TICK.register(WaterSipClient::tick);
		net.minecraft.client.gui.screens.MenuScreens.register(dev.radiation.purifier.PurifierBlocks.PURIFIER_MENU,
				dev.radiation.client.purifier.WaterPurifierScreen::new);

		BlockEntityRendererRegistry.register(VaultBlocks.VAULT_DOOR_ENTITY, VaultDoorRenderer::new);
		BlockEntityRendererRegistry.register(VaultBlocks.ELEVATOR_ENTITY, dev.radiation.client.vault.ElevatorRenderer::new);
		BlockEntityRendererRegistry.register(VaultBlocks.SLIDING_DOOR_ENTITY, SlidingDoorRenderer::new);
		ClientHooks.openVaultDoorSettings = door -> Minecraft.getInstance().gui.setScreen(new VaultDoorScreen(door));
		ClientHooks.vaultAlarm = door -> Minecraft.getInstance().getSoundManager().play(new VaultAlarmSound(door));
		BlockEntityRendererRegistry.register(VaultBlocks.ALARM_LIGHT_ENTITY, AlarmLightRenderer::new);
	}
}
