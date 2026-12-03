package com.kenmunk.smarternpc.colony.work;

import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.entity.citizen.Skill;
import com.minecolonies.api.research.util.ResearchConstants;
import com.minecolonies.core.entity.citizen.citizenhandlers.CitizenExperienceHandler;

/**
 * Practice XP through MineColonies' own experience rules (Features 2–4). MineColonies' {@code addExperience} exits when
 * the citizen has no work building, so this mirrors its steps for a citizen practising at someone else's hut:
 * the building/home modifier, Intelligence, saturation and {@code LEVELING} research; then the primary/secondary split
 * with the complement and adverse shares; levels and caps through {@code addXpToSkill}/{@code removeXpFromSkill}.
 */
public final class Practice
{
    private Practice()
    {
    }

    /**
     * @param at the hut the citizen practises at (stands in for the work building)
     * @param xp base XP, before modifiers
     * @return the XP after modifiers (0 when starving)
     */
    public static double award(final ICitizenData c, final IBuilding at, final Skill primary, final Skill secondary, final double xp)
    {
        if (xp <= 0 || c.getSaturation() <= 0)
        {
            return 0;
        }
        final IBuilding home = c.getHomeBuilding();
        final double homeLevel = home == null ? 0 : home.getBuildingLevelEquivalent();
        final double workLevel = at == null ? 0 : at.getBuildingLevelEquivalent();
        double local = xp * (1 + (workLevel + homeLevel) / 10);
        local += local * (c.getCitizenSkillHandler().getLevel(Skill.Intelligence) / 100.0);
        local *= 1 + c.getColony().getResearchManager().getResearchEffects().getEffectStrength(ResearchConstants.LEVELING);

        final double primaryShare = local / (100.0 / CitizenExperienceHandler.PRIMARY_DEPENDENCY_SHARE);
        c.getCitizenSkillHandler().addXpToSkill(primary, local, c);
        if (primary.getComplimentary() != null)
        {
            c.getCitizenSkillHandler().addXpToSkill(primary.getComplimentary(), primaryShare, c);
        }
        if (primary.getAdverse() != null)
        {
            c.getCitizenSkillHandler().removeXpFromSkill(primary.getAdverse(), primaryShare, c);
        }
        final double secondaryShare = local / (100.0 / CitizenExperienceHandler.SECONDARY_DEPENDENCY_SHARE);
        c.getCitizenSkillHandler().addXpToSkill(secondary, local / 2.0, c);
        if (secondary.getComplimentary() != null)
        {
            c.getCitizenSkillHandler().addXpToSkill(secondary.getComplimentary(), secondaryShare, c);
        }
        if (secondary.getAdverse() != null)
        {
            c.getCitizenSkillHandler().removeXpFromSkill(secondary.getAdverse(), secondaryShare, c);
        }
        return local;
    }
}
