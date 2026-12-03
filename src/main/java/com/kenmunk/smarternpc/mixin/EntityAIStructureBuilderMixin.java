package com.kenmunk.smarternpc.mixin;

import com.kenmunk.smarternpc.colony.crew.CrewService;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.core.entity.ai.workers.builder.EntityAIStructureBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Builder crews (Feature 3): a crew at hand makes the builder faster. Only the builder's AI is touched.
 * <ul>
 *     <li>{@code getPlaceSpeedLevel}: MineColonies' per-block delay is {@code 15·10 / (level/2 + 10)}; a higher effective
 *     level {@code m·L + 20·(m − 1)} divides that delay by exactly the crew multiplier {@code m}.</li>
 *     <li>{@code getBlockMiningTime}: divided by the multiplier.</li>
 * </ul>
 */
@Mixin(value = EntityAIStructureBuilder.class, remap = false)
public abstract class EntityAIStructureBuilderMixin
{
    private static final double BASE_DELAY = 15.0 * 10.0;

    private AbstractEntityCitizen smarternpc$builder()
    {
        return ((AbstractAISkeletonAccessor) this).smarternpc$worker();
    }

    @Inject(method = "getPlaceSpeedLevel", at = @At("RETURN"), cancellable = true)
    private void smarternpc$crewPlaceSpeed(final CallbackInfoReturnable<Integer> cir)
    {
        final AbstractEntityCitizen builder = smarternpc$builder();
        final double m = CrewService.multiplier(builder);
        if (m <= 1.0001)
        {
            return;
        }
        final int level = cir.getReturnValue();
        final double before = BASE_DELAY / (level / 2.0 + 10);
        CrewService.saved(builder, before - before / m);
        cir.setReturnValue((int) Math.round(m * level + 20 * (m - 1)));
    }

    @Inject(method = "getBlockMiningTime", at = @At("RETURN"), cancellable = true)
    private void smarternpc$crewMining(final BlockState state, final BlockPos pos, final CallbackInfoReturnable<Integer> cir)
    {
        final AbstractEntityCitizen builder = smarternpc$builder();
        final double m = CrewService.multiplier(builder);
        if (m <= 1.0001)
        {
            return;
        }
        final int time = cir.getReturnValue();
        final int faster = Math.max(1, (int) Math.round(time / m));
        CrewService.saved(builder, time - faster);
        cir.setReturnValue(faster);
    }
}
