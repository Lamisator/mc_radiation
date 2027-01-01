package dev.radiation.sensor;

import dev.radiation.RadiationMod;
import dev.radiation.sensor.SensorBlock.Kind;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** The sensor blocks. */
public final class Sensors {
	public static final Map<Kind, Block> BLOCKS = new EnumMap<>(Kind.class);

	static {
		for (Kind kind : Kind.values()) {
			ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, RadiationMod.id(kind.id));
			// as blast-proof as the panels it is set into
			Block block = Registry.register(BuiltInRegistries.BLOCK, key, new SensorBlock(kind, BlockBehaviour.Properties.of().mapColor(MapColor.METAL)
					.strength(5.0F, 1200.0F).sound(SoundType.METAL).requiresCorrectToolForDrops().setId(key)));
			ResourceKey<Item> item = ResourceKey.create(Registries.ITEM, RadiationMod.id(kind.id));
			BlockItem blockItem = new BlockItem(block, new Item.Properties().setId(item).useBlockDescriptionPrefix().component(DataComponents.LORE,
					new ItemLore(List.of(Component.translatable("block.radiation." + kind.id + ".desc").withStyle(ChatFormatting.GRAY)))));
			blockItem.registerBlocks(Item.BY_BLOCK, blockItem);
			Registry.register(BuiltInRegistries.ITEM, item, blockItem);
			BLOCKS.put(kind, block);
		}
	}

	public static final BlockEntityType<SensorBlockEntity> ENTITY = Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, RadiationMod.id("sensor"),
			FabricBlockEntityTypeBuilder.create(SensorBlockEntity::new, BLOCKS.values().toArray(new Block[0])).build());

	private Sensors() {
	}

	public static void init() {
	}

	public static void addToTab(CreativeModeTab.Output output) {
		BLOCKS.values().forEach(output::accept);
	}
}
