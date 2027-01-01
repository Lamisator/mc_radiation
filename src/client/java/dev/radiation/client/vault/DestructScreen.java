package dev.radiation.client.vault;

import dev.radiation.network.DestructPayload;
import dev.radiation.network.DestructStatePayload;
import dev.radiation.vault.SelfDestruct;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/** The overseer's console: what is to happen to the reactor, how long until then, and a red button under a cover. */
public class DestructScreen extends Screen {
	public static final int W = 300, H = 196;
	private static final int[] SECONDS = {0, 10, 30, 60, 120, 300};
	/** Ticks until the cover falls shut again. */
	private static final int COVER_OPEN = 200;
	private DestructStatePayload state;
	private int mode = SelfDestruct.MELTDOWN;
	private boolean breach;
	private int seconds = 2;
	private int cover;
	private int age;
	private final Button[] modes = new Button[3];
	private Button containment, time, lift, fire, abort;

	public DestructScreen(DestructStatePayload state) {
		super(Component.translatable("screen.radiation.destruct"));
		this.state = state;
	}

	public int phase() {
		return this.state.phase();
	}

	/** A reading has come in. */
	public static void receive(DestructStatePayload p) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui.screen() instanceof DestructScreen s && s.state.pos().equals(p.pos())) {
			s.state = p;
			s.update();
		} else if (p.open()) {
			mc.gui.setScreen(new DestructScreen(p));
		}
	}

	@Override
	protected void init() {
		int x = (this.width - W) / 2, y = (this.height - H) / 2;
		for (int i = 0; i < 3; i++) {
			int m = i;
			this.modes[i] = this.addRenderableWidget(Button.builder(Component.empty(), b -> {
				this.mode = m;
				this.cover = 0;
				this.update();
			}).bounds(x + 10 + i * 94, y + 58, 92, 20).build());
		}
		this.containment = this.addRenderableWidget(Button.builder(Component.empty(), b -> {
			this.breach = !this.breach;
			this.cover = 0;
			this.update();
		}).bounds(x + 10, y + 82, 186, 20).build());
		this.time = this.addRenderableWidget(Button.builder(Component.empty(), b -> {
			this.seconds = (this.seconds + 1) % SECONDS.length;
			this.update();
		}).bounds(x + 198, y + 82, 92, 20).build());
		this.lift = this.addRenderableWidget(Button.builder(Component.empty(), b -> {
			this.cover = this.cover > 0 ? 0 : COVER_OPEN;
			this.update();
		}).bounds(x + 10, y + H - 30, 92, 20).build());
		this.fire = this.addRenderableWidget(Button.builder(Component.translatable("screen.radiation.destruct.fire").withStyle(ChatFormatting.RED, ChatFormatting.BOLD),
				b -> {
					this.cover = 0;
					this.send(DestructPayload.START);
				}).bounds(x + 104, y + H - 30, 92, 20).build());
		this.abort = this.addRenderableWidget(Button.builder(Component.translatable("screen.radiation.destruct.abort"), b -> this.send(DestructPayload.ABORT))
				.bounds(x + 198, y + H - 30, 92, 20).build());
		this.update();
	}

	private void send(int action) {
		ClientPlayNetworking.send(new DestructPayload(this.state.pos(), action, this.mode, this.breach, SECONDS[this.seconds]));
	}

	private void update() {
		if (this.abort == null) {
			return;
		}
		int phase = this.state.phase();
		boolean ready = phase == SelfDestruct.READY;
		if (!ready) {
			this.cover = 0;
		}
		for (int i = 0; i < 3; i++) {
			this.modes[i].active = ready && i != this.mode;
			this.modes[i].setMessage(i == this.mode ? Component.translatable("screen.radiation.destruct.mode." + i).withStyle(ChatFormatting.YELLOW)
					: Component.translatable("screen.radiation.destruct.mode." + i));
		}
		this.containment.active = ready && this.mode != SelfDestruct.MELTDOWN;
		this.containment.setMessage(Component.translatable(this.breach && this.mode != SelfDestruct.MELTDOWN ? "screen.radiation.destruct.breach" : "screen.radiation.destruct.contain"));
		this.time.active = ready;
		this.time.setMessage(SECONDS[this.seconds] == 0 ? Component.translatable("screen.radiation.destruct.now")
				: Component.translatable("screen.radiation.destruct.seconds", SECONDS[this.seconds]));
		this.lift.active = ready;
		this.lift.setMessage(Component.translatable(this.cover > 0 ? "screen.radiation.destruct.close" : "screen.radiation.destruct.lift"));
		this.fire.active = ready && this.cover > 0;
		this.abort.active = phase == SelfDestruct.COUNTDOWN || phase == SelfDestruct.HEATING;
	}

	@Override
	public void tick() {
		if (++this.age % 5 == 0) {
			this.send(DestructPayload.REFRESH);
		}
		if (this.cover > 0 && --this.cover == 0) {
			this.update();
		}
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		super.extractBackground(g, mouseX, mouseY, a);
		int x = (this.width - W) / 2, y = (this.height - H) / 2;
		g.fill(x - 2, y - 2, x + W + 2, y + H + 2, 0xFF14181B);
		g.fill(x, y, x + W, y + H, 0xFF3A444B);
		for (int i = 0; i < W; i += 12) {
			g.fill(x + i, y, x + Math.min(W, i + 6), y + 4, 0xFFE2B824);
			g.fill(x + i + 6, y, x + Math.min(W, i + 12), y + 4, 0xFF1A1A1A);
		}
		g.fill(x + 10, y + 22, x + W - 10, y + 52, 0xFF0B1A10);
		if (this.cover > 0) {
			g.fill(x + 102, y + H - 32, x + 198, y + H - 8, 0xFFD02020);
		}
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		super.extractRenderState(g, mouseX, mouseY, a);
		int x = (this.width - W) / 2, y = (this.height - H) / 2;
		g.centeredText(this.font, this.title, x + W / 2, y + 9, 0xFFFFFFFF);
		int phase = this.state.phase();
		int colour = phase == SelfDestruct.READY ? 0xFF56F27A : phase == SelfDestruct.NO_REACTOR || phase == SelfDestruct.DESTROYED ? 0xFF9AA5A0 : 0xFFFF5A48;
		Component line = phase == SelfDestruct.COUNTDOWN ? Component.translatable("screen.radiation.destruct.phase.2", (this.state.ticks() + 19) / 20)
				: Component.translatable("screen.radiation.destruct.phase." + phase);
		g.text(this.font, line, x + 15, y + 27, colour, false);
		if (phase != SelfDestruct.NO_REACTOR && phase != SelfDestruct.DESTROYED) {
			g.text(this.font, Component.translatable("screen.radiation.destruct.reading", String.format(Locale.ROOT, "%.1f", this.state.power() / 1e6),
					String.format(Locale.ROOT, "%.0f", this.state.nominal() / 1e6), String.format(Locale.ROOT, "%.0f", this.state.temp()),
					this.state.reactor().toShortString()), x + 15, y + 39, 0xFF8FC79C, false);
		}
		int shown = phase >= SelfDestruct.COUNTDOWN && phase <= SelfDestruct.MELTING ? this.state.mode() : this.mode;
		boolean through = phase >= SelfDestruct.COUNTDOWN && phase <= SelfDestruct.MELTING ? this.state.breach() : this.breach;
		String note = shown == SelfDestruct.MELTDOWN ? "0" : shown + (through ? "b" : "a");
		int ty = y + 110;
		for (var l : this.font.split(Component.translatable("screen.radiation.destruct.note." + note), W - 24)) {
			g.text(this.font, l, x + 12, ty, 0xFFDDE3E6, false);
			ty += 10;
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
