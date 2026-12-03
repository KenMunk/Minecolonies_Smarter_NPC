package com.kenmunk.smarternpc.mixin;

import com.kenmunk.smarternpc.colony.career.Hiring;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.managers.interfaces.ICitizenManager;
import com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Hiring by fit (Feature 2): MineColonies' auto-hire gives a free slot to {@code getJoblessCitizen()}, the first jobless
 * adult in its list. This hands the choice to {@link Hiring#pick}, which holds the slot (returns null) while a hiring
 * window collects applicants, and falls back to MineColonies' choice whenever careers are off.
 */
@Mixin(value = WorkerBuildingModule.class, remap = false)
public abstract class WorkerBuildingModuleMixin
{
    @Redirect(method = "onColonyTick", at = @At(value = "INVOKE",
        target = "Lcom/minecolonies/api/colony/managers/interfaces/ICitizenManager;getJoblessCitizen()Lcom/minecolonies/api/colony/ICitizenData;"))
    private ICitizenData smarternpc$pickHire(final ICitizenManager citizens)
    {
        final WorkerBuildingModule self = (WorkerBuildingModule) (Object) this;
        return Hiring.pick(self, self.getBuilding(), citizens);
    }
}
