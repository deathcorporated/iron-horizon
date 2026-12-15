package net.ironhorizon.titi;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class TitiEntities {
    static final DeferredRegister<EntityType<?>> TYPES =
            DeferredRegister.create(Registries.ENTITY_TYPE, TitiMod.MOD_ID);

    public static final DeferredHolder<EntityType<?>, EntityType<TitiCat>> TITI =
            TYPES.register("titi", () -> EntityType.Builder.<TitiCat>of(TitiCat::new, MobCategory.MISC)
                    .sized(0.6F, 0.7F)
                    .clientTrackingRange(5)
                    .noSave()
                    .noSummon()
                    .build(TitiMod.MOD_ID + ":titi"));

    private TitiEntities() {}

    static void addAttributes(EntityAttributeCreationEvent event) {
        event.put(TITI.get(), TitiCat.attributes().build());
    }
}
