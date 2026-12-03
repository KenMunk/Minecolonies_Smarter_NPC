package com.kenmunk.smarternpc.colony.work;

import com.kenmunk.smarternpc.brain.Calling;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.entity.citizen.Skill;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import com.minecolonies.core.colony.jobs.AbstractJobGuard;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Small helpers over MineColonies jobs, families and skills, shared by Features 2–4. */
public final class Jobs
{
    private Jobs()
    {
    }

    public static List<WorkerBuildingModule> workerModules(final IBuilding b)
    {
        return b == null ? List.of() : b.getModulesByType(WorkerBuildingModule.class);
    }

    /** The worker module the citizen is assigned in, or null when jobless. */
    @Nullable
    public static WorkerBuildingModule moduleOf(final ICitizenData c)
    {
        final IBuilding b = c.getWorkBuilding();
        if (b == null)
        {
            return null;
        }
        for (final WorkerBuildingModule m : workerModules(b))
        {
            if (m.getAssignedCitizen().contains(c))
            {
                return m;
            }
        }
        return null;
    }

    public static String jobPath(final WorkerBuildingModule m)
    {
        return m.getJobEntry().getKey().getPath();
    }

    /** "" when jobless. */
    public static String jobPath(final ICitizenData c)
    {
        return c.getJob() == null ? "" : c.getJob().getJobRegistryEntry().getKey().getPath();
    }

    @Nullable
    public static Calling callingOf(final WorkerBuildingModule m)
    {
        return Calling.ofJob(jobPath(m), m.getPrimarySkill().name());
    }

    @Nullable
    public static Calling callingOf(final ICitizenData c)
    {
        final WorkerBuildingModule m = moduleOf(c);
        return m == null ? null : callingOf(m);
    }

    public static boolean isGuard(final ICitizenData c)
    {
        return c.getJob() instanceof AbstractJobGuard;
    }

    /** An adult with no work building. */
    public static boolean jobless(final ICitizenData c)
    {
        return !c.isChild() && c.getWorkBuilding() == null;
    }

    public static List<ICitizenData> adults(final IColony colony)
    {
        final List<ICitizenData> out = new ArrayList<>();
        for (final ICitizenData c : colony.getCitizenManager().getCitizens())
        {
            if (!c.isChild())
            {
                out.add(c);
            }
        }
        return out;
    }

    /** MineColonies stores parents by name only, so parents are found through their children lists. */
    public static List<ICitizenData> parents(final ICitizenData c, final Collection<ICitizenData> all)
    {
        final List<ICitizenData> out = new ArrayList<>();
        for (final ICitizenData p : all)
        {
            if (p.getId() != c.getId() && p.getChildren().contains(c.getId()))
            {
                out.add(p);
            }
        }
        return out;
    }

    public static boolean family(final ICitizenData a, final ICitizenData b)
    {
        if (a.getId() == b.getId())
        {
            return true;
        }
        return a.getChildren().contains(b.getId()) || b.getChildren().contains(a.getId()) || a.getSiblings().contains(b.getId())
            || (a.getPartner() != null && a.getPartner().getId() == b.getId());
    }

    /** primary + half secondary: the job's skill sum. */
    public static double skillScore(final ICitizenData c, final Skill primary, final Skill secondary)
    {
        return c.getCitizenSkillHandler().getLevel(primary) + 0.5 * c.getCitizenSkillHandler().getLevel(secondary);
    }

    /** The citizen's skill for a job as a percentile among the given adults (0..1). */
    public static double aptitude(final ICitizenData c, final Skill primary, final Skill secondary, final Collection<ICitizenData> adults)
    {
        final double mine = skillScore(c, primary, secondary);
        int below = 0;
        int n = 0;
        for (final ICitizenData o : adults)
        {
            n++;
            if (skillScore(o, primary, secondary) < mine)
            {
                below++;
            }
        }
        return n <= 1 ? 0.5 : (double) below / (n - 1);
    }

    public static int skillSum(final ICitizenData c)
    {
        int s = 0;
        for (final Skill k : Skill.values())
        {
            s += c.getCitizenSkillHandler().getLevel(k);
        }
        return s;
    }
}
