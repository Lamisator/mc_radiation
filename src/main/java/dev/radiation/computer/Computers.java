package dev.radiation.computer;

import net.fabricmc.loader.api.FabricLoader;

/** Whether ComputerCraft (CC: Tweaked) is there. Only {@link Peripherals} and what it uses touch its classes. */
public final class Computers {
	private static final boolean COMPUTERCRAFT = FabricLoader.getInstance().isModLoaded("computercraft");

	private Computers() {
	}

	public static boolean available() {
		return COMPUTERCRAFT;
	}

	public static void init() {
		if (COMPUTERCRAFT) {
			Peripherals.register();
		}
	}
}
