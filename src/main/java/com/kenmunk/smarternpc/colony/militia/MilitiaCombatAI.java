package com.kenmunk.smarternpc.colony.militia;

import com.kenmunk.smarternpc.Config;
import com.minecolonies.api.entity.ai.statemachine.states.IState;
import com.minecolonies.api.entity.ai.statemachine.tickratestatemachine.ITickRateStateMachine;
import com.minecolonies.api.entity.mobs.AbstractEntityMinecoloniesMonster;
import com.minecolonies.core.entity.ai.combat.AttackMoveAI;
import com.minecolonies.core.entity.citizen.EntityCitizen;
import com.minecolonies.core.entity.pathfinding.navigation.EntityNavigationUtils;
import com.minecolonies.core.entity.pathfinding.pathresults.PathResult;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

/**
 * A militia member's fighting (Feature 4): MineColonies' shared attack-move AI (the one its guards and raiders use),
 * modeled on {@code RaiderMeleeAI}, which needs no guard job. Targets only raiders within the leash of the member's
 * guard. Damage follows the guard formula (held weapon, enchantments) at {@code militiaDamageFactor}: untrained hands.
 * Dormant unless the citizen is put into the combat states, which only the militia AI does.
 */
public final class MilitiaCombatAI extends AttackMoveAI<EntityCitizen>
{
    @SuppressWarnings({"rawtypes", "unchecked"})
    public MilitiaCombatAI(final EntityCitizen owner, final ITickRateStateMachine<IState> stateMachine)
    {
        super(owner, (ITickRateStateMachine) stateMachine);
    }

    @Override
    protected void doAttack(final LivingEntity target)
    {
        double damage = user.getAttributeValue(Attributes.ATTACK_DAMAGE);
        final ItemStack held = user.getItemInHand(InteractionHand.MAIN_HAND);
        final DamageSource source = user.level().damageSources().mobAttack(user);
        if (!held.isEmpty() && user.level() instanceof ServerLevel level)
        {
            damage = EnchantmentHelper.modifyDamage(level, held, target, source, (float) damage);
        }
        damage *= Config.MILITIA_DAMAGE_FACTOR.get();
        target.hurt(source, (float) damage);
        user.swing(InteractionHand.MAIN_HAND);
        target.setLastHurtByMob(user);
        if (!held.isEmpty())
        {
            held.hurtAndBreak(1, user, EquipmentSlot.MAINHAND);
        }
    }

    @Override
    protected double getAttackDistance()
    {
        return 2.5;
    }

    @Override
    protected int getAttackDelay()
    {
        return 20;
    }

    @Override
    protected PathResult moveInAttackPosition(final LivingEntity target)
    {
        EntityNavigationUtils.walkToPos(user, target.blockPosition(), 2, false);
        return user.getNavigation().getPathResult();
    }

    @Override
    protected boolean isAttackableTarget(final LivingEntity target)
    {
        return target instanceof AbstractEntityMinecoloniesMonster && MilitiaService.withinLeash(user, target);
    }

    @Override
    protected boolean isWithinPersecutionDistance(final LivingEntity target)
    {
        return MilitiaService.withinLeash(user, target);
    }

    @Override
    protected int getSearchRange()
    {
        return 8;
    }

    @Override
    public boolean canAttack()
    {
        return MilitiaService.armed(user);
    }
}
