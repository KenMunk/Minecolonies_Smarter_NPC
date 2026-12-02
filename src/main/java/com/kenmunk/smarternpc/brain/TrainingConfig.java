package com.kenmunk.smarternpc.brain;

/**
 * Hyperparameters for online training. These are deliberately conservative: feedback in-game is sparse
 * and noisy, and one angry click should not rewrite the brain.
 *
 * @param learningRate     Adam step size
 * @param beta1            Adam first-moment decay
 * @param beta2            Adam second-moment decay
 * @param l2               weight decay that pulls the network back toward the heuristic prior
 * @param gradientClipNorm maximum global gradient norm per step
 * @param replayBatch      replayed samples mixed into every update, so new lessons don't erase old ones
 * @param rewardClip       targets are clipped to [-rewardClip, rewardClip]
 */
public record TrainingConfig(
    double learningRate,
    double beta1,
    double beta2,
    double l2,
    double gradientClipNorm,
    int replayBatch,
    double rewardClip)
{
    public static TrainingConfig defaults()
    {
        return new TrainingConfig(0.003, 0.9, 0.999, 1e-4, 1.0, 16, 3.0);
    }
}
