package net.ironhorizon.titi;

import java.util.EnumSet;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

public final class TitiCat extends TamableAnimal {
    private float restAmount;
    private float previousRestAmount;

    public TitiCat(EntityType<? extends TitiCat> type, Level level) {
        super(type, level);
        setCanPickUpLoot(false);
        setSilent(true);
        blocksBuilding = false;
    }

    static AttributeSupplier.Builder attributes() {
        return createMobAttributes()
                .add(Attributes.MAX_HEALTH, 8.0)
                .add(Attributes.MOVEMENT_SPEED, 0.30)
                .add(Attributes.FOLLOW_RANGE, 24.0);
    }

    @Override
    protected void registerGoals() {
        // Never inherit vanilla Cat behavior: it also scares away other mobs.
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(1, new FollowNearbyOwner());
        goalSelector.addGoal(2, new LookAtPlayerGoal(this, Player.class, 6.0F));
        goalSelector.addGoal(3, new RandomLookAroundGoal(this));
    }

    @Override
    public void tick() {
        if (!level().isClientSide()) {
            if (!isAlive() || !(getOwner() instanceof ServerPlayer owner)
                    || owner.isSpectator() || !owner.isAlive()
                    || distanceToSqr(owner) > TitiPolicy.MAX_OWNER_DISTANCE_SQUARED
                    || !TitiSummoner.isActive(owner, this)) {
                discard();
                return;
            }
            if (tickCount % 5 == 0) {
                setInSittingPose(onGround() && !isInWater() && getNavigation().isDone()
                        && distanceToSqr(owner) <= 9.0);
            }
        }
        super.tick();
        if (level().isClientSide()) {
            previousRestAmount = restAmount;
            boolean rests = isInSittingPose() && Math.floorMod(tickCount + getId(), 240) >= 160;
            restAmount = Mth.clamp(restAmount + (rests ? 0.09F : -0.16F), 0.0F, 1.0F);
        }
    }

    public float getLieDownAmount(float partialTick) {
        return Mth.lerp(partialTick, previousRestAmount, restAmount);
    }

    @Override
    public InteractionResult interactAt(Player player, Vec3 point, InteractionHand hand) {
        return mobInteract(player, hand);
    }

    @Override
    public InteractionResult mobInteract(Player player, InteractionHand hand) {
        // Never forward to the vanilla feeding, dyeing, sitting or leash logic.
        if (hand == InteractionHand.MAIN_HAND && player.getUUID().equals(getOwnerUUID())
                && player instanceof ServerPlayer owner) {
            TitiSummoner.openPanel(owner, this);
        }
        return InteractionResult.sidedSuccess(level().isClientSide());
    }

    @Override public boolean isPushable() { return false; }
    @Override public boolean canBeCollidedWith() { return false; }
    @Override public boolean canCollideWith(Entity entity) { return false; }
    @Override protected void doPush(Entity entity) {}
    @Override public boolean isIgnoringBlockTriggers() { return true; }
    @Override public boolean dampensVibrations() { return true; }
    @Override protected MovementEmission getMovementEmission() { return MovementEmission.NONE; }
    @Override public boolean isAttackable() { return false; }
    @Override public boolean canBeSeenAsEnemy() { return false; }
    @Override public boolean canBeHitByProjectile() { return false; }
    @Override public boolean canAttack(LivingEntity target) { return false; }
    @Override public boolean doHurtTarget(Entity target) { return false; }
    @Override public boolean hurt(DamageSource source, float amount) { return false; }
    @Override public boolean canBeLeashed() { return false; }
    @Override public boolean canUsePortal(boolean allowVehicles) { return false; }
    @Override public boolean canChangeDimensions(Level from, Level to) { return false; }
    @Override protected boolean canRide(Entity entity) { return false; }
    @Override protected boolean canAddPassenger(Entity entity) { return false; }
    @Override public boolean isFood(ItemStack stack) { return false; }
    @Override public boolean canMate(Animal other) { return false; }
    @Override public TitiCat getBreedOffspring(ServerLevel level, AgeableMob other) { return null; }

    @Override
    public void die(DamageSource source) {
        // Discard the synthetic companion without dropping anything or giving XP.
        discard();
    }

    private final class FollowNearbyOwner extends Goal {
        private LivingEntity owner;
        private int pathDelay;

        FollowNearbyOwner() {
            setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            owner = getOwner();
            return canFollow(3.0 * 3.0);
        }

        @Override
        public boolean canContinueToUse() {
            return canFollow(2.0 * 2.0);
        }

        private boolean canFollow(double minimumDistanceSquared) {
            if (owner == null || owner.level() != level() || !owner.isAlive()
                    || (owner instanceof ServerPlayer player && player.isSpectator())) {
                return false;
            }
            double distance = distanceToSqr(owner);
            return distance >= minimumDistanceSquared && distance <= 18.0 * 18.0;
        }

        @Override
        public void start() {
            setInSittingPose(false);
            pathDelay = 0;
        }

        @Override
        public void tick() {
            if (!canFollow(2.0 * 2.0)) {
                return;
            }
            getLookControl().setLookAt(owner, 35.0F, 30.0F);
            if (--pathDelay <= 0) {
                pathDelay = adjustedTickDelay(16);
                getNavigation().moveTo(owner, 1.0);
            }
        }

        @Override
        public void stop() {
            getNavigation().stop();
            owner = null;
        }
    }
}
