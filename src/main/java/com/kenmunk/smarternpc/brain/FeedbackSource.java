package com.kenmunk.smarternpc.brain;

/**
 * Where a reward came from. The weight sets how strongly a closed decision counts in training:
 * player feedback is rare and deliberate, so it counts most.
 */
public enum FeedbackSource
{
    /** Automatic: what happened when the recipe was actually used (crafting exploration results). */
    CRAFT_OUTCOME(1.0),
    /** The player, via clickable chat buttons or the feedback command. */
    PLAYER(3.0),
    /** Other citizens: the requester, building-mates, peers. */
    NPC(0.5),
    /** The citizen's own later judgement of a recipe it learned: needed, or an accident. */
    SELF(0.8),
    /** What came of a mass-demand decision: was the colony's need met, and how did the player respond? */
    OUTCOME(1.0);

    private final double sampleWeight;

    FeedbackSource(final double sampleWeight)
    {
        this.sampleWeight = sampleWeight;
    }

    public double sampleWeight()
    {
        return sampleWeight;
    }
}
