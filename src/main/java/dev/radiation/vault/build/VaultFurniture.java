package dev.radiation.vault.build;

import dev.radiation.vault.build.Blueprint.Frame;
import dev.radiation.vault.build.VaultPlan.Room;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.function.Consumer;

/**
 * What stands in the rooms. A side room is 9×9 and four high: u from 0 (corridor wall) to 8, v from -4 to 4; its door is
 * at v = 0, and v = 2 on the corridor wall is taken by the breaker. The middle aisle stays clear.
 */
final class VaultFurniture {
	private static final String BARREL = "minecraft:barrel[facing=up]";
	private static final String SHELF = "minecraft:barrel[facing={out}]";

	private VaultFurniture() {
	}

	/** Puts items (id, count, id, count...) into a container, as far as they exist. */
	static Consumer<BlockEntity> items(Object... list) {
		return be -> {
			if (be instanceof Container c) {
				int slot = 0;
				for (int i = 0; i + 1 < list.length && slot < c.getContainerSize(); i += 2) {
					var item = BuiltInRegistries.ITEM.getOptional(Identifier.parse((String) list[i]));
					if (item.isPresent()) {
						ItemStack stack = new ItemStack(item.get());
						stack.setCount(Math.min((Integer) list[i + 1], stack.getMaxStackSize()));
						c.setItem(slot++, stack);
					}
				}
			}
		};
	}

	static void furnish(Blueprint b, Frame f, Room r) {
		switch (r) {
			case OVERSEER -> overseer(b, f, 4);
			case CAFETERIA -> cafeteria(b, f);
			case CLINIC -> clinic(b, f);
			case STORAGE -> storage(b, f);
			case SECURITY -> security(b, f);
			case CLASSROOM -> classroom(b, f);
			case WORKSHOP -> workshop(b, f);
			case RECREATION -> recreation(b, f);
			case QUARTERS -> quarters(b, f);
			default -> {
			}
		}
	}

	/** u 0..14, v -8..8. */
	static void atrium(Blueprint b, Frame f) {
		// planter in the middle
		for (int u = 5; u <= 7; u++) {
			for (int v = -1; v <= 1; v++) {
				boolean middle = u == 6 && v == 0;
				b.put(f, u, 0, v, middle ? "minecraft:rooted_dirt" : "minecraft:smooth_stone_slab");
			}
		}
		b.put(f, 6, 1, 0, "minecraft:flowering_azalea");
		// seats around tables
		for (int[] t : new int[][]{{3, 4}, {8, 4}, {3, -4}}) {
			b.put(f, t[0], 0, t[1], "minecraft:iron_bars");
			b.put(f, t[0], 1, t[1], "minecraft:heavy_weighted_pressure_plate");
			b.put(f, t[0] - 1, 0, t[1], "minecraft:spruce_stairs[facing={out}]");
			b.put(f, t[0] + 1, 0, t[1], "minecraft:spruce_stairs[facing={in}]");
		}
		for (int v : new int[]{-5, -4, 4, 5}) {
			b.put(f, 0, 2, v, "minecraft:yellow_wall_banner[facing={in}]");
		}
		b.put(f, 14, 0, 7, BARREL);
		b.put(f, 14, 0, 6, "minecraft:water_cauldron[level=3]");
	}

	/** The desk faces the door (and, upstairs, the window); {@code side} is where the side walls stand. */
	static void overseer(Blueprint b, Frame f, int side) {
		for (int v = -2; v <= 2; v++) {
			b.put(f, 3, 0, v, "minecraft:smooth_quartz_stairs[facing={in},half=top]");
		}
		for (int v : new int[]{-2, 2}) {
			b.put(f, 4, 0, v, "minecraft:smooth_quartz_slab[type=top]");
		}
		b.put(f, 5, 0, 0, "minecraft:dark_oak_stairs[facing={in}]");
		b.put(f, 3, 1, 1, "minecraft:lectern[facing={in}]");
		b.put(f, 3, 1, -1, "minecraft:potted_cactus");
		for (int v = -side + 1; v <= side - 1; v++) {
			if (Math.abs(v) >= 2) {
				b.put(f, 7, 0, v, "minecraft:chiseled_bookshelf[facing={out}]");
				b.put(f, 7, 1, v, "minecraft:bookshelf");
			}
		}
		b.put(f, 7, 2, 0, "minecraft:yellow_wall_banner[facing={out}]");
		b.put(f, 6, 0, -side, "minecraft:chest[facing={r}]", items("radiation:geiger_counter", 1, "radiation:radaway", 4, "radiation:rad_x", 4));
		for (int u = 2; u <= 5; u++) {
			for (int v = -1; v <= 1; v++) {
				if (u != 3 && !(u == 5 && v == 0)) {
					b.put(f, u, 0, v, "minecraft:blue_carpet");
				}
			}
		}
	}

	private static void cafeteria(Blueprint b, Frame f) {
		// kitchen along the far wall, counter in front of it
		String[] kitchen = {"minecraft:smoker[facing={out}]", "minecraft:furnace[facing={out}]", "minecraft:water_cauldron[level=3]", "minecraft:crafting_table",
				SHELF, "minecraft:smoker[facing={out}]", "minecraft:composter", SHELF, SHELF};
		for (int i = 0; i < 9; i++) {
			b.put(f, 8, 0, i - 4, kitchen[i], i >= 7 ? items("minecraft:bread", 32, "minecraft:cooked_beef", 16, "minecraft:dried_kelp", 32, "minecraft:apple", 16) : null);
		}
		for (int v = -4; v <= 2; v++) {
			b.put(f, 6, 0, v, "minecraft:smooth_stone_slab[type=top]");
		}
		for (int v : new int[]{-3, 3}) {
			for (int u : new int[]{2, 3}) {
				b.put(f, u, 0, v, "minecraft:iron_bars");
				b.put(f, u, 1, v, "minecraft:heavy_weighted_pressure_plate");
				b.put(f, u, 0, v - 1, "minecraft:spruce_stairs[facing={l}]");
				b.put(f, u, 0, v + 1, "minecraft:spruce_stairs[facing={r}]");
			}
		}
	}

	private static void clinic(Blueprint b, Frame f) {
		for (int v : new int[]{-4, 4}) {
			String wall = v < 0 ? "{l}" : "{r}";
			for (int u : new int[]{3, 6}) {
				bed(b, f, u, v, wall, "white");
				b.put(f, u + 1, 0, v, "minecraft:white_stained_glass_pane");
				b.put(f, u + 1, 1, v, "minecraft:white_stained_glass_pane");
			}
		}
		b.put(f, 8, 0, -1, "minecraft:smooth_quartz");
		b.put(f, 8, 1, -1, "minecraft:brewing_stand");
		b.put(f, 8, 0, 0, "minecraft:water_cauldron[level=3]");
		b.put(f, 8, 0, 1, "minecraft:chest[facing={out}]", items("radiation:radaway", 8, "radiation:rad_x", 8, "radiation:purified_water", 8, "minecraft:paper", 16));
		b.put(f, 8, 0, 2, SHELF);
		b.put(f, 8, 1, 2, SHELF);
	}

	private static void bed(Blueprint b, Frame f, int u, int v, String wall, String color) {
		b.put(f, u, 0, v - Integer.signum(v), "minecraft:" + color + "_bed[facing=" + wall + ",part=foot]");
		b.put(f, u, 0, v, "minecraft:" + color + "_bed[facing=" + wall + ",part=head]");
	}

	private static void quarters(Blueprint b, Frame f) {
		for (int v : new int[]{-4, 4}) {
			String wall = v < 0 ? "{l}" : "{r}";
			String aisle = v < 0 ? "{r}" : "{l}";
			for (int u : new int[]{3, 6}) {
				bed(b, f, u, v, wall, "blue");
				b.put(f, u - 1, 0, v, "minecraft:barrel[facing=" + aisle + "]");
				b.put(f, u - 1, 1, v, "minecraft:potted_fern");
			}
			b.put(f, 8, 0, v, SHELF);
			b.put(f, 8, 1, v, SHELF);
		}
		b.put(f, 8, 0, 0, "minecraft:smooth_stone_slab[type=top]");
		b.put(f, 8, 0, 1, "minecraft:smooth_stone_slab[type=top]");
		b.put(f, 7, 0, 0, "minecraft:spruce_stairs[facing={out}]");
		for (int u = 2; u <= 6; u++) {
			b.put(f, u, 0, 0, "minecraft:blue_carpet");
		}
	}

	private static void storage(Blueprint b, Frame f) {
		for (int v : new int[]{-4, -2, 4}) {
			String aisle = v == 4 ? "{l}" : v == -4 ? "{r}" : "{l}";
			for (int u = 2; u <= 6; u++) {
				for (int y = 0; y <= 1; y++) {
					Consumer<BlockEntity> supplies = y == 0 || u > 4 ? null : v == -4 ? items("radiation:purified_water", 16, "minecraft:bread", 32)
							: v == 4 ? items("minecraft:iron_ingot", 32, "minecraft:copper_ingot", 32, "minecraft:redstone", 32) : items("minecraft:torch", 32, "minecraft:coal", 32);
					b.put(f, u, y, v, "minecraft:barrel[facing=" + aisle + "]", supplies);
				}
			}
		}
		b.put(f, 8, 0, 4, "minecraft:hay_block");
		b.put(f, 8, 0, 3, "minecraft:hay_block");
		b.put(f, 8, 1, 4, "minecraft:hay_block");
		b.put(f, 8, 0, 0, SHELF);
		b.put(f, 8, 0, 1, SHELF);
		b.put(f, 8, 1, 0, SHELF);
	}

	private static void security(Blueprint b, Frame f) {
		// a cell in the far left corner
		for (int y = 0; y <= 2; y++) {
			for (int v = -4; v <= -1; v++) {
				if (v != -2 || y == 2) {
					b.put(f, 5, y, v, "minecraft:iron_bars");
				}
			}
			for (int u = 5; u <= 8; u++) {
				b.put(f, u, y, -1, "minecraft:iron_bars");
			}
		}
		b.put(f, 5, 0, -2, "radiation:vault_sliding_door[facing={in},half=lower,auto=false]");
		b.put(f, 5, 1, -2, "radiation:vault_sliding_door[facing={in},half=upper,auto=false]");
		bed(b, f, 7, -4, "{l}", "gray");
		b.put(f, 8, 0, -2, "minecraft:cauldron");
		// armoury
		for (int v = 1; v <= 4; v++) {
			b.put(f, 8, 0, v, SHELF, v == 2 ? items("radiation:hazmat_helmet", 1, "radiation:hazmat_chestplate", 1, "radiation:hazmat_leggings", 1, "radiation:hazmat_boots", 1)
					: v == 3 ? items("minecraft:iron_sword", 1, "minecraft:bow", 1, "minecraft:arrow", 64, "minecraft:shield", 1) : null);
			b.put(f, 8, 1, v, v % 2 == 0 ? SHELF : "minecraft:iron_bars");
		}
		b.put(f, 6, 0, 4, "minecraft:smithing_table");
		b.put(f, 5, 0, 4, "minecraft:grindstone[face=floor,facing={l}]");
		b.put(f, 2, 0, -3, "minecraft:smooth_stone_slab[type=top]");
		b.put(f, 2, 0, -2, "minecraft:smooth_stone_slab[type=top]");
		b.put(f, 1, 0, -2, "minecraft:dark_oak_stairs[facing={out}]");
	}

	private static void classroom(Blueprint b, Frame f) {
		b.put(f, 7, 0, 0, "minecraft:lectern[facing={out}]");
		for (int v = -2; v <= 2; v++) {
			b.put(f, 8, 1, v, "minecraft:black_concrete");
			b.put(f, 8, 2, v, "minecraft:black_concrete");
		}
		for (int u : new int[]{3, 5}) {
			for (int v : new int[]{-3, -2, 2, 3}) {
				b.put(f, u, 0, v, "minecraft:spruce_slab[type=top]");
				b.put(f, u - 1, 0, v, "minecraft:spruce_stairs[facing={out}]");
			}
		}
		for (int y = 0; y <= 2; y++) {
			for (int u = 1; u <= 7; u++) {
				b.put(f, u, y, -4, "minecraft:bookshelf");
			}
		}
		b.put(f, 7, 0, 4, "minecraft:cartography_table");
		b.put(f, 8, 0, 4, "minecraft:bookshelf");
		b.put(f, 8, 1, 4, "minecraft:bookshelf");
	}

	private static void workshop(Blueprint b, Frame f) {
		String[] bench = {SHELF, "minecraft:crafting_table", "minecraft:stonecutter[facing={out}]", "minecraft:smithing_table", "minecraft:anvil[facing={r}]",
				"minecraft:fletching_table", "minecraft:blast_furnace[facing={out}]", "minecraft:blast_furnace[facing={out}]", SHELF};
		for (int i = 0; i < 9; i++) {
			b.put(f, 8, 0, i - 4, bench[i]);
		}
		for (int u = 2; u <= 5; u++) {
			b.put(f, u, 0, -4, "minecraft:barrel[facing={r}]", u == 2 ? items("minecraft:iron_ingot", 16, "minecraft:copper_ingot", 32, "minecraft:redstone", 32) : null);
			b.put(f, u, 1, -4, "minecraft:barrel[facing={r}]");
		}
		for (int u = 3; u <= 5; u++) {
			b.put(f, u, 0, 3, "minecraft:smooth_stone_slab[type=top]");
		}
		b.put(f, 6, 0, 3, "minecraft:grindstone[face=floor,facing={in}]");
	}

	private static void recreation(Blueprint b, Frame f) {
		// pool table
		for (int u = 3; u <= 5; u++) {
			for (int v = -3; v <= -2; v++) {
				b.put(f, u, 0, v, "minecraft:dark_oak_slab[type=top]");
				b.put(f, u, 1, v, "minecraft:green_carpet");
			}
		}
		// sofa corner with a jukebox
		for (int u = 3; u <= 6; u++) {
			b.put(f, u, 0, 4, "minecraft:spruce_stairs[facing={r}]");
		}
		b.put(f, 4, 0, 2, "minecraft:spruce_trapdoor[half=top]");
		b.put(f, 5, 0, 2, "minecraft:spruce_trapdoor[half=top]");
		b.put(f, 8, 0, 3, "minecraft:jukebox");
		b.put(f, 8, 0, 4, "minecraft:note_block");
		b.put(f, 8, 0, 2, "minecraft:note_block");
		for (int v = -4; v <= -2; v++) {
			b.put(f, 8, 0, v, "minecraft:bookshelf");
			b.put(f, 8, 1, v, "minecraft:bookshelf");
		}
		b.put(f, 8, 0, 0, SHELF);
		b.put(f, 8, 1, 0, "minecraft:potted_azalea_bush");
	}

	/** Two beds of soil with a water channel each; the lamps make up for the sun. */
	static void hydroponics(Blueprint b, Frame f) {
		String[] crops = {"minecraft:wheat[age=7]", "minecraft:carrots[age=7]", "minecraft:potatoes[age=7]", "minecraft:beetroots[age=3]"};
		int i = 0;
		for (int v : new int[]{-4, -2, 2, 4}) {
			String crop = crops[i++];
			for (int u = 2; u <= 7; u++) {
				b.put(f, u, -1, v, "minecraft:farmland[moisture=7]");
				b.put(f, u, 0, v, crop);
				b.put(f, u, -1, v < 0 ? -3 : 3, "minecraft:water");
			}
		}
		b.put(f, 8, 0, 0, "minecraft:composter");
		b.put(f, 8, 0, 1, BARREL, items("minecraft:bone_meal", 32, "minecraft:wheat_seeds", 32));
	}
}
