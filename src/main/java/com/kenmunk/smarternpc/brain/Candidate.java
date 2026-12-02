package com.kenmunk.smarternpc.brain;

/**
 * One option the scorer can choose: for example "Alice teaches recipe R to the Sawmill" or "WAIT for the player".
 *
 * @param features  encoded feature vector (see the feature encoder in the colony layer)
 * @param heuristic hand-tuned utility of this option; the network learns a correction on top of it
 * @param payload   what the option means to the caller (opaque to the brain)
 */
public record Candidate<T>(double[] features, double heuristic, T payload)
{
}
