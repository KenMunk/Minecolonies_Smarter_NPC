package com.kenmunk.smarternpc.mixin;

import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.core.entity.ai.workers.AbstractAISkeleton;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reads a worker AI's citizen ({@code AbstractAISkeleton.worker} is protected and declared on a superclass). */
@Mixin(value = AbstractAISkeleton.class, remap = false)
public interface AbstractAISkeletonAccessor
{
    @Accessor("worker")
    AbstractEntityCitizen smarternpc$worker();
}
