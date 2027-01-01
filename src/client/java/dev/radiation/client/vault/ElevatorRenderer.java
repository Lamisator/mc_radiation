package dev.radiation.client.vault;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.radiation.RadiationMod;
import dev.radiation.vault.ElevatorBlock;
import dev.radiation.vault.ElevatorBlockEntity;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** The cabin of an elevator: floor, two side walls, a ceiling with a lamp, and the ropes it hangs on. */
public class ElevatorRenderer implements BlockEntityRenderer<ElevatorBlockEntity, ElevatorRenderer.State> {
	private static final RenderType FLOOR = type("vault_floor"), WALL = type("vault_wall"), STRIPE = type("vault_wall_stripe"), LAMP = type("vault_light_panel"), FRAME = type("vault_hazard_stripes");
	private static final int LIGHT = LightCoordsUtil.pack(14, 0), FULL = LightCoordsUtil.pack(15, 15);
	/** Half the width, just inside the shaft and its lamps; the height inside. */
	private static final float R = 1.49F, SIDE = 1.34F, H = 2.4F;

	public static class State extends BlockEntityRenderState {
		float height;
		float rope;
		Direction facing = Direction.NORTH;
	}

	public ElevatorRenderer(BlockEntityRendererProvider.Context context) {
	}

	private static RenderType type(String texture) {
		return RenderTypes.entityCutout(RadiationMod.id("textures/block/" + texture + ".png"));
	}

	@Override
	public State createRenderState() {
		return new State();
	}

	@Override
	public void extractRenderState(ElevatorBlockEntity be, State state, float partialTicks, Vec3 camera, ModelFeatureRenderer.@Nullable CrumblingOverlay breaking) {
		BlockEntityRenderer.super.extractRenderState(be, state, partialTicks, camera, breaking);
		state.height = (float) be.height(partialTicks);
		state.rope = Math.max(0, be.top() + 4 - state.height);
		state.facing = be.getBlockState().getValue(ElevatorBlock.FACING);
	}

	@Override
	public void submit(State s, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera) {
		pose.pushPose();
		pose.translate(0.5, 1 + s.height, 0.5);
		pose.rotate(Axis.YP.rotationDegrees(-s.facing.toYRot()));
		// open towards +z and -z
		collector.submitCustomGeometry(pose, FLOOR, (p, b) -> box(p, b, LIGHT, -R, -0.12F, -R, R, 0.012F, R));
		collector.submitCustomGeometry(pose, STRIPE, (p, b) -> {
			box(p, b, LIGHT, -SIDE - 0.06F, 1, -1.4F, -SIDE, 2, 1.4F);
			box(p, b, LIGHT, SIDE, 1, -1.4F, SIDE + 0.06F, 2, 1.4F);
		});
		collector.submitCustomGeometry(pose, WALL, (p, b) -> {
			for (float[] y : new float[][]{{0, 1}, {2, H}}) {
				box(p, b, LIGHT, -SIDE - 0.06F, y[0], -1.4F, -SIDE, y[1], 1.4F);
				box(p, b, LIGHT, SIDE, y[0], -1.4F, SIDE + 0.06F, y[1], 1.4F);
			}
			box(p, b, LIGHT, -R, H, -R, R, H + 0.12F, R);
			for (float x : new float[]{-0.3F, 0.3F}) {
				box(p, b, LIGHT, x - 0.03F, H + 0.12F, -0.03F, x + 0.03F, s.rope, 0.03F);
			}
		});
		collector.submitCustomGeometry(pose, FRAME, (p, b) -> {
			for (float x : new float[]{-1.44F, 1.34F}) {
				for (float z : new float[]{-1.44F, 1.34F}) {
					box(p, b, LIGHT, x, 0, z, x + 0.1F, H, z + 0.1F);
				}
			}
		});
		collector.submitCustomGeometry(pose, LAMP, (p, b) -> box(p, b, FULL, -0.5F, H - 0.04F, -0.5F, 0.5F, H, 0.5F));
		pose.popPose();
	}

	/** A box whose faces show one texture per block, cut at whole blocks from its corner. */
	private static void box(PoseStack.Pose p, VertexConsumer b, int light, float x0, float y0, float z0, float x1, float y1, float z1) {
		face(p, b, light, 0, 0, 1, x0, y0, z1, 1, 0, 0, 0, 1, 0, x1 - x0, y1 - y0);
		face(p, b, light, 0, 0, -1, x1, y0, z0, -1, 0, 0, 0, 1, 0, x1 - x0, y1 - y0);
		face(p, b, light, 1, 0, 0, x1, y0, z1, 0, 0, -1, 0, 1, 0, z1 - z0, y1 - y0);
		face(p, b, light, -1, 0, 0, x0, y0, z0, 0, 0, 1, 0, 1, 0, z1 - z0, y1 - y0);
		face(p, b, light, 0, 1, 0, x0, y1, z1, 1, 0, 0, 0, 0, -1, x1 - x0, z1 - z0);
		face(p, b, light, 0, -1, 0, x0, y0, z0, 1, 0, 0, 0, 0, 1, x1 - x0, z1 - z0);
	}

	private static void face(PoseStack.Pose p, VertexConsumer b, int light, float nx, float ny, float nz, float x, float y, float z,
			float ux, float uy, float uz, float vx, float vy, float vz, float w, float h) {
		for (float i = 0; i < w - 1e-4F; i++) {
			for (float j = 0; j < h - 1e-4F; j++) {
				float i1 = Math.min(w, i + 1), j1 = Math.min(h, j + 1);
				float[][] c = {{i, j}, {i1, j}, {i1, j1}, {i, j1}};
				for (float[] q : c) {
					b.addVertex(p, x + ux * q[0] + vx * q[1], y + uy * q[0] + vy * q[1], z + uz * q[0] + vz * q[1]).setColor(-1).setUv(q[0] - i, 1 - (q[1] - j))
							.setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(p, nx, ny, nz);
				}
			}
		}
	}

	@Override
	public boolean shouldRenderOffScreen() {
		return true;
	}

	@Override
	public int getViewDistance() {
		return 256;
	}
}
