package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.colony.career.CareerAI;
import com.kenmunk.smarternpc.colony.crew.CrewService;
import com.kenmunk.smarternpc.colony.militia.MilitiaService;
import com.minecolonies.api.entity.ai.combat.CombatAIStates;
import com.minecolonies.api.entity.ai.statemachine.AIEventTarget;
import com.minecolonies.api.entity.ai.statemachine.AITarget;
import com.minecolonies.api.entity.ai.statemachine.states.AIBlockingEventType;
import com.minecolonies.api.entity.ai.statemachine.states.CitizenAIState;
import com.minecolonies.api.entity.ai.statemachine.states.IState;
import com.minecolonies.api.entity.ai.statemachine.tickratestatemachine.ITickRateStateMachine;
import com.minecolonies.core.entity.ai.visitor.EntityAIVisitor;
import com.minecolonies.core.entity.citizen.EntityCitizen;
import com.minecolonies.core.entity.visitor.VisitorCitizen;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Adds the Feature 2–4 AI states to citizens (apprentice, crew shift, militia) and travelers (crew shift, enlisted), the
 * same way {@link VisitService} adds the board visit. Called when the entity joins the world, which can be before the
 * server (and the runtime) has started, so every check looks the runtime up when it runs.
 */
public final class NewStates
{
    private static final Set<Object> REGISTERED = Collections.newSetFromMap(new WeakHashMap<>());

    private NewStates()
    {
    }

    private static SmartNpcRuntime rt()
    {
        return SmartNpcRuntime.get();
    }

    public static void register(final EntityCitizen c)
    {
        final ITickRateStateMachine<IState> ai = c.getCitizenAI();
        if (ai == null || !REGISTERED.add(c))
        {
            return;
        }
        // militia first: during a raid MineColonies keeps everyone hidden in its sleep task, so this is an EVENT check
        ai.addTransition(new AIEventTarget<IState>(AIBlockingEventType.EVENT, () -> rt() != null && rt().militia().needsMuster(c),
            () -> MilitiaService.State.MILITIA_ARM, 10));
        ai.addTransition(new AITarget<IState>(MilitiaService.State.MILITIA_ARM, () -> true,
            () -> rt() == null ? CitizenAIState.IDLE : rt().militia().tickArm(c), 5));
        ai.addTransition(new AITarget<IState>(MilitiaService.State.MILITIA_RALLY, () -> true,
            () -> rt() == null ? CitizenAIState.IDLE : rt().militia().tickRally(c), 5));
        ai.addTransition(new AITarget<IState>(CombatAIStates.NO_TARGET, () -> rt() == null || rt().militia().idleInCombat(c),
            () -> MilitiaService.State.MILITIA_RALLY, 20));
        ai.addTransition(new AITarget<IState>(CombatAIStates.ATTACKING, () -> rt() == null || c.getCitizenData() == null
            || !rt().militia().serving(c.getCitizenData()), () -> CitizenAIState.IDLE, 20));

        // crew shift (Feature 3)
        ai.addTransition(new AITarget<IState>(CitizenAIState.IDLE, () -> rt() != null && rt().crews().wantsShift(c),
            () -> CrewService.State.CREW_SHIFT, 43));
        ai.addTransition(new AITarget<IState>(CrewService.State.CREW_SHIFT, () -> true,
            () -> rt() == null ? CitizenAIState.IDLE : rt().crews().tickShift(c, CitizenAIState.IDLE), 10));

        // apprentice (Feature 2)
        ai.addTransition(new AITarget<IState>(CitizenAIState.IDLE, () -> CareerAI.wants(c), () -> CareerAI.State.APPRENTICE, 41));
        ai.addTransition(new AITarget<IState>(CareerAI.State.APPRENTICE, () -> true, () -> CareerAI.tick(c), 10));
    }

    public static void register(final VisitorCitizen v)
    {
        final ITickRateStateMachine<IState> ai = v.getEntityStateController();
        if (ai == null || !REGISTERED.add(v))
        {
            return;
        }
        ai.addTransition(new AIEventTarget<IState>(AIBlockingEventType.EVENT, () -> rt() != null && rt().militia().needsEnlist(v),
            () -> MilitiaService.State.ENLISTED, 20));
        ai.addTransition(new AITarget<IState>(MilitiaService.State.ENLISTED, () -> true,
            () -> rt() == null ? EntityAIVisitor.VisitorState.IDLE : rt().militia().tickEnlisted(v), 10));
        ai.addTransition(new AIEventTarget<IState>(AIBlockingEventType.EVENT, () -> rt() != null && rt().crews().wantsShift(v)
            && ai.getState() != CrewService.State.CREW_SHIFT && ai.getState() != EntityAIVisitor.VisitorState.COMBAT && v.getTarget() == null,
            () -> CrewService.State.CREW_SHIFT, 20));
        ai.addTransition(new AITarget<IState>(CrewService.State.CREW_SHIFT, () -> true,
            () -> rt() == null ? EntityAIVisitor.VisitorState.IDLE : rt().crews().tickShift(v, EntityAIVisitor.VisitorState.IDLE), 10));
    }
}
