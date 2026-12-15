package net.ironhorizon.titi.client;

import java.util.List;
import net.ironhorizon.titi.TitiCat;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/** Chepukha's original silhouette and animation rig. Coordinates use 16 model units per block. */
public final class TitiModel extends HierarchicalModel<TitiCat> {
    static final String NAMESPACE = "ironhorizon_titi";
    public static final ModelLayerLocation LAYER = new ModelLayerLocation(
            ResourceLocation.fromNamespaceAndPath(NAMESPACE, "titi"), "main");

    private final ModelPart root;
    private final List<ModelPart> parts;
    private final ModelPart body;
    private final ModelPart head;
    private final ModelPart leftEar;
    private final ModelPart rightEar;
    private final ModelPart frontLeft;
    private final ModelPart frontRight;
    private final ModelPart rearLeft;
    private final ModelPart rearRight;
    private final ModelPart tail;
    private final ModelPart tailMiddle;
    private final ModelPart tailTip;

    public TitiModel(ModelPart root) {
        this.root = root;
        this.parts = root.getAllParts().toList();
        body = root.getChild("body");
        head = body.getChild("head");
        leftEar = head.getChild("left_ear");
        rightEar = head.getChild("right_ear");
        frontLeft = root.getChild("front_left");
        frontRight = root.getChild("front_right");
        rearLeft = root.getChild("rear_left");
        rearRight = root.getChild("rear_right");
        tail = body.getChild("tail");
        tailMiddle = tail.getChild("tail_middle");
        tailTip = tailMiddle.getChild("tail_tip");
    }

    @Override
    public ModelPart root() {
        return root;
    }

    @Override
    public void setupAnim(TitiCat cat, float limbSwing, float limbSwingAmount,
                          float ageInTicks, float headYaw, float headPitch) {
        // The renderer reuses this model for different cats; never accumulate a pose.
        parts.forEach(ModelPart::resetPose);
        final float partialTick = Mth.clamp(ageInTicks - cat.tickCount, 0.0F, 1.0F);
        final float nap = cat.getLieDownAmount(partialTick);
        final float sit = cat.isInSittingPose() ? 1.0F - nap : 0.0F;
        final float gait = Mth.clamp(limbSwingAmount, 0.0F, 1.0F) * (1.0F - sit - nap);
        final float step = Mth.cos(limbSwing * 0.82F) * gait;
        final float breath = Mth.sin(ageInTicks * 0.145F);

        body.y += sit * 1.15F + nap * 3.15F + breath * 0.09F;
        body.xRot -= sit * 0.32F;
        body.zRot += step * 0.045F + nap * 0.075F;

        frontLeft.xRot += step * 0.76F - nap * 0.92F;
        frontRight.xRot -= step * 0.76F + nap * 0.92F;
        rearLeft.xRot -= step * 0.69F + sit * 1.02F + nap * 1.08F;
        rearRight.xRot += step * 0.69F - sit * 1.02F - nap * 1.08F;
        frontLeft.y += nap * 2.45F;
        frontRight.y += nap * 2.45F;
        rearLeft.y += sit * 2.45F + nap * 2.7F;
        rearRight.y += sit * 2.45F + nap * 2.7F;

        final float radians = 0.017453293F;
        head.yRot += Mth.clamp(headYaw * radians, -0.95F, 0.95F) * (1.0F - nap);
        head.xRot += Mth.clamp(headPitch * radians, -0.65F, 0.65F) * (1.0F - nap)
                - body.xRot * 0.74F + nap * 0.16F;
        head.zRot += Mth.sin(ageInTicks * 0.074F) * 0.045F + nap * 0.21F;
        head.y += nap * 1.0F;

        // A brief, staggered ear flick and a smooth three-segment tail sway.
        final float flick = Mth.sin(ageInTicks * 0.11F + (cat.getId() & 31));
        leftEar.zRot += Math.max(0.0F, flick - 0.78F) * 0.55F;
        rightEar.zRot -= Math.max(0.0F, -flick - 0.78F) * 0.55F;
        final float sway = ageInTicks * 0.13F + limbSwing * 0.22F;
        tail.xRot += breath * 0.05F - sit * 0.31F - nap * 0.24F;
        tail.yRot += Mth.sin(sway) * (0.18F + gait * 0.13F) - nap * 0.38F;
        tailMiddle.yRot += Mth.sin(sway - 0.85F) * 0.23F - nap * 0.47F;
        tailTip.yRot += Mth.sin(sway - 1.45F) * 0.24F - nap * 0.45F;
        tailTip.xRot += Mth.sin(sway - 1.0F) * 0.09F - nap * 0.12F;
    }
}
