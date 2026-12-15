package net.ironhorizon.titi.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.ironhorizon.titi.TitiCat;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.layers.EyesLayer;
import net.minecraft.resources.ResourceLocation;

public final class TitiRenderer extends MobRenderer<TitiCat, TitiModel> {
    private static final ResourceLocation TEXTURE = texture("titi.png");
    private static final ResourceLocation EYES = texture("titi_eyes.png");

    public TitiRenderer(EntityRendererProvider.Context context) {
        super(context, new TitiModel(context.bakeLayer(TitiModel.LAYER)), 0.30F);
        addLayer(new EyesLayer<TitiCat, TitiModel>(this) {
            @Override
            public RenderType renderType() {
                return RenderType.eyes(EYES);
            }

            @Override
            public void render(PoseStack pose, MultiBufferSource buffers, int packedLight, TitiCat cat,
                               float limbSwing, float limbSwingAmount, float partialTick, float ageInTicks,
                               float headYaw, float headPitch) {
                if (!cat.isInvisible()) {
                    super.render(pose, buffers, packedLight, cat, limbSwing, limbSwingAmount,
                            partialTick, ageInTicks, headYaw, headPitch);
                }
            }
        });
    }

    @Override
    public ResourceLocation getTextureLocation(TitiCat cat) {
        return TEXTURE;
    }

    @Override
    protected void scale(TitiCat cat, PoseStack pose, float partialTick) {
        pose.scale(0.88F, 0.88F, 0.88F);
    }

    private static ResourceLocation texture(String file) {
        return ResourceLocation.fromNamespaceAndPath(TitiModel.NAMESPACE, "textures/entity/" + file);
    }
}
