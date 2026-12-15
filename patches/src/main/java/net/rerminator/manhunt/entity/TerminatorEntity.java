package net.rerminator.manhunt.entity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.rerminator.manhunt.ai.*;
import net.rerminator.manhunt.session.DetectorHighlight;
import net.rerminator.manhunt.session.ManhuntManager;

/**
 * A mob in body only: it has a real inventory, real equipment, uses the real recipe/smelting/loot systems,
 * and is driven by TerminatorBrain on the server.
 */
public class TerminatorEntity extends PathfinderMob {
    public final TInv inv = new TInv();
    public int generation;
    public UUID ownerId;
    public Objective objective = Objective.STANDBY;
    public boolean active;
    public ManhuntDifficulty difficulty = ManhuntDifficulty.MEDIUM;
    public int stage = 1;
    /** 0.85..1.25: some Terminators are bolder than others */
    public float personality = 1f;
    /** rises when winning fights, falls when hurt: modulates hunt decisions */
    public float confidence = 1f;
    private final TerminatorBrain brain = new TerminatorBrain(this);

    public TerminatorEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        for (EquipmentSlot s : EquipmentSlot.values()) setDropChance(s, 0f);
        setPersistenceRequired();
        setCanPickUpLoot(false);
        personality = 0.85f + random.nextFloat() * 0.4f;
    }

    public TerminatorBrain brain() { return brain; }

    /** Base 0.313: mobs apply speed twice (input * attribute), so this equals a player's 4.3 blocks/s. */
    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20).add(Attributes.MOVEMENT_SPEED, 0.313)
                .add(Attributes.ATTACK_DAMAGE, 1).add(Attributes.FOLLOW_RANGE, 48);
    }

    @Override protected PathNavigation createNavigation(Level level) {
        GroundPathNavigation nav = new GroundPathNavigation(this, level);
        nav.setCanOpenDoors(true); nav.setCanPassDoors(true); nav.setCanFloat(true);
        return nav;
    }

    @Override protected void registerGoals() {
        targetSelector.addGoal(1, new HurtByTargetGoal(this));
        targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(this, Monster.class, 10, true, false, m -> active && distanceToSqr(m) < 100));
    }

    @Override protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (!level().isClientSide && player instanceof ServerPlayer sp) ManhuntManager.onInteract(this, sp);
        return InteractionResult.sidedSuccess(level().isClientSide);
    }

    @Override protected void customServerAiStep() {
        super.customServerAiStep();
        brain.tick();
    }

    /** Detector highlight: white outline through walls, only for clients that recently pinged. */
    @Override public boolean isCurrentlyGlowing() {
        return level().isClientSide ? DetectorHighlight.isHighlighted(getId(), level().getGameTime()) : super.isCurrentlyGlowing();
    }

    @Override public void remove(RemovalReason reason) {
        if (!level().isClientSide && (reason == RemovalReason.UNLOADED_TO_CHUNK || reason == RemovalReason.UNLOADED_WITH_PLAYER)) {
            ManhuntManager.onTerminatorUnloaded(this);
        }
        super.remove(reason);
    }

    /** The two-argument LivingEntity.eat method is final; customize its supported three-argument hook. */
    @Override public ItemStack eat(Level level, ItemStack food, net.minecraft.world.food.FoodProperties properties) {
        ItemStack result = super.eat(level, food, properties);
        if (!level.isClientSide) heal(properties.nutrition());
        return result;
    }

    @Override protected void dropCustomDeathLoot(ServerLevel lv, DamageSource src, boolean hit) {
        super.dropCustomDeathLoot(lv, src, hit);
        for (int i = 0; i < inv.c.getContainerSize(); i++) { spawnAtLocation(inv.c.getItem(i)); inv.c.setItem(i, ItemStack.EMPTY); }
        for (EquipmentSlot s : EquipmentSlot.values()) { spawnAtLocation(getItemBySlot(s)); setItemSlot(s, ItemStack.EMPTY); }
    }

    // ---------- inventory helpers ----------
    public List<ItemStack> allStacks() {
        List<ItemStack> l = new ArrayList<>();
        for (int i = 0; i < inv.c.getContainerSize(); i++) if (!inv.c.getItem(i).isEmpty()) l.add(inv.c.getItem(i));
        for (EquipmentSlot s : EquipmentSlot.values()) if (!getItemBySlot(s).isEmpty()) l.add(getItemBySlot(s));
        return l;
    }

    public boolean owns(java.util.function.Predicate<ItemStack> p) {
        for (ItemStack s : allStacks()) if (p.test(s)) return true;
        return false;
    }

    public void giveItem(ItemStack s) {
        ItemStack rest = inv.add(s);
        if (!rest.isEmpty()) spawnAtLocation(rest);
    }

    /** Moves the best-scoring eligible stack (hand or inventory) into the main hand. */
    public void holdBest(java.util.function.Predicate<ItemStack> eligible, java.util.function.ToDoubleFunction<ItemStack> score) {
        ItemStack cur = getMainHandItem();
        double best = !cur.isEmpty() && eligible.test(cur) ? score.applyAsDouble(cur) : -1e9;
        int bi = -1;
        for (int i = 0; i < inv.c.getContainerSize(); i++) {
            ItemStack s = inv.c.getItem(i);
            if (s.isEmpty() || !eligible.test(s)) continue;
            double v = score.applyAsDouble(s);
            if (v > best) { best = v; bi = i; }
        }
        if (bi >= 0) swapMainWith(bi);
    }

    public void swapMainWith(int slot) {
        ItemStack n = inv.c.getItem(slot), cur = getMainHandItem();
        inv.c.setItem(slot, cur);
        setItemSlot(EquipmentSlot.MAINHAND, n);
    }

    /** Armour progression: always wears the best piece it owns; shield goes to the offhand. */
    public void equipBest() {
        for (EquipmentSlot s : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            ItemStack cur = getItemBySlot(s);
            double best = Gear.armorScore(cur);
            int bi = -1;
            for (int i = 0; i < inv.c.getContainerSize(); i++) {
                ItemStack st = inv.c.getItem(i);
                if (st.getItem() instanceof ArmorItem a && a.getEquipmentSlot() == s && Gear.armorScore(st) > best) { best = Gear.armorScore(st); bi = i; }
            }
            if (bi >= 0) { ItemStack n = inv.c.getItem(bi); inv.c.setItem(bi, cur); setItemSlot(s, n); }
        }
        if (difficulty.shield && !(getOffhandItem().getItem() instanceof ShieldItem)) {
            for (int i = 0; i < inv.c.getContainerSize(); i++) {
                if (inv.c.getItem(i).getItem() instanceof ShieldItem) {
                    ItemStack n = inv.c.getItem(i), cur = getOffhandItem();
                    inv.c.setItem(i, cur); setItemSlot(EquipmentSlot.OFFHAND, n); break;
                }
            }
        }
    }

    // ---------- lifecycle ----------
    public void setStandby() { active = false; objective = Objective.STANDBY; setInvulnerable(true); setNoAi(false); }
    public void activate(ManhuntDifficulty d) { difficulty = d; active = true; setInvulnerable(false); objective = Objective.GATHER_WOOD; }

    @Override public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.put("TInv", inv.c.createTag(registryAccess()));
        tag.putInt("Gen", generation);
        if (ownerId != null) tag.putUUID("Owner", ownerId);
        tag.putInt("Obj", objective.ordinal());
        tag.putBoolean("Active", active);
        tag.putInt("Diff", difficulty.ordinal());
        tag.putInt("Stage", stage);
        tag.putFloat("Personality", personality);
        tag.putFloat("Confidence", confidence);
        brain.save(tag);
    }

    @Override public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        inv.c.fromTag(tag.getList("TInv", 10), registryAccess());
        generation = tag.getInt("Gen");
        ownerId = tag.hasUUID("Owner") ? tag.getUUID("Owner") : null;
        int o = tag.getInt("Obj"), d = tag.getInt("Diff");
        objective = o >= 0 && o < Objective.values().length ? Objective.values()[o] : Objective.STANDBY;
        difficulty = d >= 0 && d < ManhuntDifficulty.values().length ? ManhuntDifficulty.values()[d] : ManhuntDifficulty.MEDIUM;
        active = tag.getBoolean("Active");
        stage = Math.max(1, tag.getInt("Stage"));
        personality = tag.contains("Personality") ? tag.getFloat("Personality") : 1f;
        confidence = tag.contains("Confidence") ? tag.getFloat("Confidence") : 1f;
        brain.load(tag);
    }
}