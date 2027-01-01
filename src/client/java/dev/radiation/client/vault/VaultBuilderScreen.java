package dev.radiation.client.vault;

import dev.radiation.network.VaultBuilderPayload;
import dev.radiation.network.VaultBuilderStatePayload;
import dev.radiation.vault.build.VaultPlan;
import dev.radiation.vault.build.VaultPlan.Room;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** The vault builder's menu: number, depth and rooms on the left, the floor plan on the right. */
public class VaultBuilderScreen extends Screen {
	public static final int W = 316;
	public static final int H = 238;
	private static final int BG = 0xFF10161C;
	private static final int FRAME = 0xFF3A4650;
	private static final int TILE = 0xFF1A232B;
	private static final int TILE_LIT = 0xFF26333E;
	private static final int TEXT = 0xFFE4EAEE;
	private static final int DIM = 0xFF8FA0AC;
	private static final int GREEN = 0xFF4CD07D;
	private static final int YELLOW = 0xFFF2C53D;
	private static final int RED = 0xFFF0605A;
	/** Rooms that are switched on and off; quarters are counted. */
	private static final Room[] SWITCHED = {Room.ATRIUM, Room.POWER, Room.OVERSEER, Room.CAFETERIA, Room.CLINIC, Room.WATER, Room.HYDROPONICS, Room.STORAGE,
			Room.SECURITY, Room.CLASSROOM, Room.WORKSHOP, Room.RECREATION, Room.REACTOR, Room.STUDIO};

	private record Hit(int x, int y, int w, int h, Runnable action) {
	}

	private final List<Hit> hits = new ArrayList<>();
	private final VaultBuilderStatePayload state;
	private final Set<Room> rooms;
	private int number;
	private int depth;
	private int floors;
	private boolean spiral;
	/** The floor the plan shows. */
	private int shown;
	private int quarters;
	private boolean furnished;
	private boolean computers;
	private boolean confirmUndo;
	private int inTheWay;

	public VaultBuilderScreen(VaultBuilderStatePayload state) {
		super(Component.translatable("vault.radiation.builder.title"));
		this.state = state;
		this.rooms = EnumSet.noneOf(Room.class);
		this.rooms.addAll(state.plan().rooms());
		this.number = state.plan().number();
		this.depth = state.plan().depth();
		this.floors = state.plan().floors();
		this.spiral = state.plan().spiral();
		this.quarters = state.plan().quarters();
		this.furnished = state.plan().furnished();
		this.computers = state.plan().computers();
		this.inTheWay = state.inTheWay();
	}

	public VaultPlan plan() {
		return new VaultPlan(this.number, this.depth, this.floors, this.spiral, this.quarters, this.furnished, this.computers, this.rooms);
	}

	private static String tr(String key, Object... args) {
		return Component.translatable("vault.radiation.builder." + key, args).getString();
	}

	private static boolean over(int mx, int my, int x, int y, int w, int h) {
		return mx >= x && mx < x + w && my >= y && my < y + h;
	}

	private String fit(String s, int w) {
		return this.font.width(s) <= w ? s : this.font.plainSubstrByWidth(s, Math.max(0, w - this.font.width("…"))) + "…";
	}

	private void text(GuiGraphicsExtractor g, String s, int x, int y, int w, int color) {
		g.text(this.font, this.fit(s, w), x, y, color, false);
	}

	private void button(GuiGraphicsExtractor g, int mx, int my, int x, int y, int w, int h, String label, int color, boolean enabled, Runnable action) {
		g.fill(x, y, x + w, y + h, enabled && over(mx, my, x, y, w, h) ? 0xFF3B4C5A : TILE_LIT);
		g.outline(x, y, w, h, enabled ? color : FRAME);
		this.text(g, label, x + Math.max(3, (w - this.font.width(label)) / 2), y + (h - 7) / 2, w - 5, enabled ? color : DIM);
		if (enabled) {
			this.hits.add(new Hit(x, y, w, h, action));
		}
	}

	/** Anything that changes the plan makes earlier warnings void. */
	private void changed() {
		// more floors leave less depth, down to where the spiral staircase needs it
		this.depth = Math.max(this.spiral ? VaultPlan.MIN_SPIRAL : 0, Math.min(this.depth, this.maxDepth()));
		this.inTheWay = 0;
		this.confirmUndo = false;
	}

	private int maxDepth() {
		return this.plan().maxDepth(this.state.room());
	}

	private boolean fits() {
		return this.maxDepth() >= this.depth;
	}

	private void stepper(GuiGraphicsExtractor g, int mx, int my, int x, int y, String label, String value, boolean down, boolean up, java.util.function.IntConsumer step) {
		this.text(g, label, x + 2, y + 3, 72, TEXT);
		this.button(g, mx, my, x + 76, y, 13, 12, "-", YELLOW, down, () -> step.accept(-1));
		g.text(this.font, value, x + 105 - this.font.width(value) / 2, y + 3, TEXT, false);
		this.button(g, mx, my, x + 121, y, 13, 12, "+", YELLOW, up, () -> step.accept(1));
	}

	private static int amount(int d) {
		return Minecraft.getInstance().hasShiftDown() ? 10 * d : d;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float a) {
		super.extractRenderState(g, mx, my, a);
		this.hits.clear();
		int x = (this.width - W) / 2;
		int y = (this.height - H) / 2;
		g.fill(x, y, x + W, y + H, BG);
		g.outline(x, y, W, H, FRAME);
		g.fill(x + 1, y + 1, x + W - 1, y + 16, TILE);
		this.text(g, this.title.getString(), x + 7, y + 5, W - 14, YELLOW);

		int lx = x + 7;
		int ly = y + 20;
		this.stepper(g, mx, my, lx, ly, tr("number"), String.valueOf(this.number), this.number > 0, this.number < 999, d -> {
			this.number = Mth.clamp(this.number + amount(d), 0, 999);
			this.changed();
		});
		int max = this.maxDepth();
		int min = this.spiral ? VaultPlan.MIN_SPIRAL : 0;
		this.stepper(g, mx, my, lx, ly + 14, tr("depth"), this.depth == 0 ? "0" : "-" + this.depth, this.depth > min, this.depth < max, d -> {
			this.depth = Mth.clamp(this.depth + amount(d), min, Math.max(min, max));
			this.changed();
		});
		this.stepper(g, mx, my, lx, ly + 28, tr("floors"), String.valueOf(this.floors), this.floors > 1, this.floors < VaultPlan.MAX_FLOORS, d -> {
			this.floors = Mth.clamp(this.floors + d, 1, VaultPlan.MAX_FLOORS);
			this.changed();
		});
		this.stepper(g, mx, my, lx, ly + 42, tr("quarters"), String.valueOf(this.quarters), this.quarters > 0, this.quarters < VaultPlan.MAX_QUARTERS, d -> {
			this.quarters = Mth.clamp(this.quarters + d, 0, VaultPlan.MAX_QUARTERS);
			this.changed();
		});
		int ry = ly + 57;
		for (Room r : SWITCHED) {
			if (r == Room.REACTOR && !this.state.fission() || r == Room.STUDIO && !this.state.hamradio()) {
				continue;
			}
			this.toggle(g, mx, my, lx, ry, Component.translatable(r.key()).getString(), r.color, this.rooms.contains(r), () -> {
				if (!this.rooms.remove(r)) {
					this.rooms.add(r);
				}
				this.changed();
			});
			ry += 11;
		}

		int px = x + 150;
		int pw = W - 157;
		this.floorPlan(g, mx, my, px, y + 20, pw, 92);
		this.toggle(g, mx, my, px, y + 116, tr("furnished"), YELLOW, this.furnished, () -> this.furnished = !this.furnished);
		this.toggle(g, mx, my, px, y + 127, tr("spiral"), YELLOW, this.spiral, () -> {
			this.spiral = !this.spiral;
			this.changed();
		});
		if (this.state.computers()) {
			this.toggle(g, mx, my, px, y + 138, tr("computers"), YELLOW, this.computers, () -> {
				this.computers = !this.computers;
				this.changed();
			});
		}
		VaultPlan plan = this.plan();
		this.text(g, tr("size", plan.endZ(), plan.sideRooms().size()), px + 2, y + 153, pw, DIM);
		String note;
		int color = DIM;
		if (!this.state.built() && !this.fits()) {
			note = tr("no_room");
			color = RED;
		} else if (this.state.built()) {
			note = tr(this.confirmUndo ? "undo_confirm" : "built");
			color = this.confirmUndo ? RED : GREEN;
		} else if (this.inTheWay > 0) {
			note = tr("in_the_way", this.inTheWay);
			color = RED;
		} else if (this.rooms.contains(Room.REACTOR)) {
			note = tr("reactor");
		} else if (!this.state.grid()) {
			note = tr("no_grid");
		} else {
			note = tr(this.rooms.contains(Room.POWER) ? "powered" : "unpowered");
			color = this.rooms.contains(Room.POWER) ? DIM : YELLOW;
		}
		g.textWithWordWrap(this.font, Component.literal(note), px + 2, y + 165, pw - 4, color, false);

		int by = y + H - 21;
		if (this.state.built()) {
			this.button(g, mx, my, px, by, pw, 15, tr(this.confirmUndo ? "undo_yes" : "undo"), RED, true, () -> {
				if (this.confirmUndo) {
					this.request(true);
				} else {
					this.confirmUndo = true;
				}
			});
		} else {
			this.button(g, mx, my, px, by, pw, 15, tr(this.inTheWay > 0 ? "build_anyway" : "build"), this.inTheWay > 0 ? RED : GREEN, this.fits(),
					() -> this.request(false));
		}
	}

	private void request(boolean undo) {
		ClientPlayNetworking.send(new VaultBuilderPayload(this.state.pos(), this.plan(), undo, this.inTheWay > 0));
		this.onClose();
	}

	private void toggle(GuiGraphicsExtractor g, int mx, int my, int x, int y, String label, int color, boolean on, Runnable action) {
		if (over(mx, my, x, y, 136, 11)) {
			g.fill(x, y, x + 136, y + 11, TILE_LIT);
		}
		g.outline(x + 2, y + 2, 7, 7, on ? color : FRAME);
		if (on) {
			g.fill(x + 4, y + 4, x + 7, y + 7, color);
		}
		this.text(g, label, x + 13, y + 2, 122, on ? TEXT : DIM);
		this.hits.add(new Hit(x, y, 136, 11, action));
	}

	/** Seen from above; the entrance is on the left. Hovering a part names it. */
	private void floorPlan(GuiGraphicsExtractor g, int mx, int my, int x, int y, int w, int h) {
		g.fill(x, y, x + w, y + h, TILE);
		g.outline(x, y, w, h, FRAME);
		VaultPlan plan = this.plan();
		this.shown = Math.min(this.shown, plan.levels() - 1);
		float scale = Math.min((w - 8F) / (plan.endZ() + 1), (h - 22F) / 25);
		int left = x + 4;
		float middle = y + 4 + (h - 22) / 2F;
		String hovered = null;
		for (VaultPlan.Box b : plan.boxes()) {
			if (b.floor() != this.shown) {
				continue;
			}
			int x0 = left + Math.round(b.z0() * scale);
			int x1 = Math.max(x0 + 1, left + Math.round((b.z1() + 1) * scale));
			int y0 = Math.round(middle + (b.x0() - 0.5F) * scale);
			int y1 = Math.max(y0 + 1, Math.round(middle + (b.x1() + 0.5F) * scale));
			int color = b.room() == null ? 0xFF55636F : b.room().color;
			g.fill(x0, y0, x1, y1, color & 0xFFFFFF | (b.room() == Room.ATRIUM ? 0x80000000 : 0xD0000000));
			if (over(mx, my, x0, y0, x1 - x0, y1 - y0)) {
				g.outline(x0, y0, x1 - x0, y1 - y0, TEXT);
				hovered = b.room() == null ? null : Component.translatable(b.room().key()).getString();
			}
		}
		if (this.shown == 0) {
			g.fill(left, Math.round(middle - 2), left + 3, Math.round(middle + 2), YELLOW);
		}
		// one tab per floor; the reactor's has its colour
		int tabs = plan.levels() > 1 ? plan.levels() : 0;
		for (int i = 0; i < tabs; i++) {
			int floor = i;
			boolean reactor = i == plan.usedFloors();
			this.button(g, mx, my, x + w - 2 - 13 * (tabs - i), y + h - 14, 12, 12, reactor ? "R" : String.valueOf(i + 1),
					i == this.shown ? YELLOW : reactor ? Room.REACTOR.color : TEXT, true, () -> this.shown = floor);
		}
		String title = this.shown == 0 ? tr("plan") : this.shown == plan.usedFloors() ? Component.translatable(Room.REACTOR.key()).getString()
				: Component.translatable("vault.radiation.sign.floor", this.shown + 1).getString();
		this.text(g, hovered == null ? title : hovered, x + 4, y + h - 11, w - 8 - 13 * tabs, hovered == null ? DIM : TEXT);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		for (Hit h : List.copyOf(this.hits)) {
			if (over((int) event.x(), (int) event.y(), h.x, h.y, h.w, h.h)) {
				Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), 1.2F, 0.3F));
				h.action.run();
				return true;
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
