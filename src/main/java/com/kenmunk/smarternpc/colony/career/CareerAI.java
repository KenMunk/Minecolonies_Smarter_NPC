package com.kenmunk.smarternpc.colony.career;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.colony.SmartNpcRuntime;
import com.kenmunk.smarternpc.colony.work.Jobs;
import com.kenmunk.smarternpc.colony.work.Practice;
import com.kenmunk.smarternpc.data.CareerRecord;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.entity.ai.statemachine.states.CitizenAIState;
import com.minecolonies.api.entity.ai.statemachine.states.IState;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import com.minecolonies.core.entity.citizen.EntityCitizen;
import com.minecolonies.core.entity.pathfinding.navigation.EntityNavigationUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;

import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;

/**
 * The apprentice's day (Feature 2): during daylight it goes to its master's hut and practises there, beside the master
 * when the master is around. Practice earns its <b>own</b> XP through MineColonies' experience rules ({@link Practice}),
 * whether or not the master is there. MineColonies' sleep, eating, sickness and fleeing still take priority.
 */
public final class CareerAI
{
    public enum State implements IState
    {
        APPRENTICE
    }

    private static final int PRACTICE_INTERVAL = 200;
    private static final Map<EntityCitizen, Long> lastPractice = new WeakHashMap<>();

    private CareerAI()
    {
    }

    public static boolean wants(final EntityCitizen e)
    {
        final SmartNpcRuntime rt = SmartNpcRuntime.get();
        final ICitizenData cd = e.getCitizenData();
        if (rt == null || cd == null || !CareerService.enabled() || !e.level().isDay() || cd.getColony().getRaiderManager().isRaided())
        {
            return false;
        }
        final CareerRecord r = rt.careers().record(cd);
        if (r.role != CareerRecord.Role.APPRENTICE || (rt.crews() != null && rt.crews().onShift(cd)))
        {
            return false;
        }
        final ICitizenData master = cd.getColony().getCitizenManager().getCivilian(r.masterId);
        return master != null && master.getWorkBuilding() != null;
    }

    public static IState tick(final EntityCitizen e)
    {
        if (!wants(e))
        {
            return CitizenAIState.IDLE;
        }
        final SmartNpcRuntime rt = SmartNpcRuntime.get();
        final ICitizenData cd = e.getCitizenData();
        final CareerRecord r = rt.careers().record(cd);
        final ICitizenData master = cd.getColony().getCitizenManager().getCivilian(r.masterId);
        final IBuilding hut = master.getWorkBuilding();
        final WorkerBuildingModule m = Jobs.moduleOf(master);
        if (m == null)
        {
            return CitizenAIState.IDLE;
        }
        final Optional<AbstractEntityCitizen> me = master.getEntity();
        final boolean masterAround = me.isPresent() && me.get().blockPosition().distSqr(hut.getPosition()) <= 48 * 48;
        final BlockPos goal = masterAround ? me.get().blockPosition() : hut.getPosition();
        final double d2 = e.blockPosition().distSqr(goal);
        if (d2 > 16)
        {
            EntityNavigationUtils.walkToPos(e, goal, 3, false);
        }
        else
        {
            e.getNavigation().stop();
            if (masterAround)
            {
                e.getLookControl().setLookAt(me.get(), 30, 30);
            }
            if (e.getRandom().nextInt(30) == 0)
            {
                e.swing(InteractionHand.MAIN_HAND);
            }
        }
        final long now = e.level().getGameTime();
        final long last = lastPractice.getOrDefault(e, now);
        if (now - last >= PRACTICE_INTERVAL)
        {
            lastPractice.put(e, now);
            if (d2 <= 100)
            {
                r.practiceTicks += PRACTICE_INTERVAL;
                if (masterAround && e.distanceToSqr(me.get()) <= 64)
                {
                    r.practiceTicksWithMaster += PRACTICE_INTERVAL;
                }
                Practice.award(cd, hut, m.getPrimarySkill(), m.getSecondarySkill(), Config.APPRENTICE_XP_PER_PRACTICE.get());
            }
        }
        else if (!lastPractice.containsKey(e))
        {
            lastPractice.put(e, now);
        }
        return State.APPRENTICE;
    }
}
