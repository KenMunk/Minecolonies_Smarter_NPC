package com.kenmunk.smarternpc.brain;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Keeps decisions open while delayed feedback arrives, then turns each one into a training {@link Sample}.
 * <p>
 * Rewards arrive from different places and at different times: a crafting result an hour later, a chat
 * click, an NPC reaction. The caller adds each one with {@link #addFeedback} using the decision id.
 * A decision closes explicitly ({@link #close}) or when its timeout passes ({@link #expire}).
 */
public final class DecisionLedger
{
    private final Map<Long, OpenDecision> open = new LinkedHashMap<>();
    private long nextId = 1;
    private final double rewardClip;

    public DecisionLedger(final double rewardClip)
    {
        this.rewardClip = rewardClip;
    }

    /**
     * Records a decision and returns its id, which goes into chat buttons and NPC feedback.
     *
     * @param chosenProbability how likely the softmax was to pick this option (logged for analysis)
     */
    public long open(final Candidate<?> chosen, final double chosenProbability, final long nowTick, final long timeoutTicks)
    {
        final long id = nextId++;
        open.put(id, new OpenDecision(id, chosen.features().clone(), chosen.heuristic(), chosenProbability,
            nowTick, nowTick + timeoutTicks, new EnumMap<>(FeedbackSource.class)));
        return id;
    }

    /** @return false if the decision is unknown or already closed */
    public boolean addFeedback(final long id, final FeedbackSource source, final double reward)
    {
        final OpenDecision d = open.get(id);
        if (d == null)
        {
            return false;
        }
        d.rewards.merge(source, reward, Double::sum);
        return true;
    }

    public boolean isOpen(final long id)
    {
        return open.containsKey(id);
    }

    public Optional<OpenDecision> get(final long id)
    {
        return Optional.ofNullable(open.get(id));
    }

    public int openCount()
    {
        return open.size();
    }

    /** Closes one decision. Empty if it got no feedback at all (nothing to learn from). */
    public Optional<Sample> close(final long id)
    {
        final OpenDecision d = open.remove(id);
        return d == null ? Optional.empty() : toSample(d);
    }

    /** Closes every decision whose timeout has passed and returns the samples it produced. */
    public List<Sample> expire(final long nowTick)
    {
        final List<Sample> out = new ArrayList<>();
        final Iterator<OpenDecision> it = open.values().iterator();
        while (it.hasNext())
        {
            final OpenDecision d = it.next();
            if (nowTick >= d.expiresAtTick)
            {
                it.remove();
                toSample(d).ifPresent(out::add);
            }
        }
        return out;
    }

    private Optional<Sample> toSample(final OpenDecision d)
    {
        if (d.rewards.isEmpty())
        {
            return Optional.empty();
        }
        double total = 0;
        double weight = 0;
        for (final Map.Entry<FeedbackSource, Double> e : d.rewards.entrySet())
        {
            total += e.getValue();
            weight = Math.max(weight, e.getKey().sampleWeight());
        }
        total = Math.max(-rewardClip, Math.min(rewardClip, total));
        return Optional.of(new Sample(d.features, d.heuristic, total, weight));
    }

    // ---- persistence ----

    public void write(final DataOutput out) throws IOException
    {
        out.writeLong(nextId);
        out.writeInt(open.size());
        for (final OpenDecision d : open.values())
        {
            out.writeLong(d.id);
            out.writeInt(d.features.length);
            for (final double f : d.features)
            {
                out.writeDouble(f);
            }
            out.writeDouble(d.heuristic);
            out.writeDouble(d.chosenProbability);
            out.writeLong(d.openedAtTick);
            out.writeLong(d.expiresAtTick);
            out.writeInt(d.rewards.size());
            for (final Map.Entry<FeedbackSource, Double> e : d.rewards.entrySet())
            {
                out.writeUTF(e.getKey().name());
                out.writeDouble(e.getValue());
            }
        }
    }

    public static DecisionLedger read(final DataInput in, final double rewardClip) throws IOException
    {
        final DecisionLedger ledger = new DecisionLedger(rewardClip);
        ledger.nextId = in.readLong();
        final int count = in.readInt();
        for (int i = 0; i < count; i++)
        {
            final long id = in.readLong();
            final double[] features = new double[in.readInt()];
            for (int f = 0; f < features.length; f++)
            {
                features[f] = in.readDouble();
            }
            final double heuristic = in.readDouble();
            final double prob = in.readDouble();
            final long opened = in.readLong();
            final long expires = in.readLong();
            final EnumMap<FeedbackSource, Double> rewards = new EnumMap<>(FeedbackSource.class);
            final int rc = in.readInt();
            for (int r = 0; r < rc; r++)
            {
                final String name = in.readUTF();
                final double value = in.readDouble();
                try
                {
                    rewards.put(FeedbackSource.valueOf(name), value);
                }
                catch (final IllegalArgumentException ignored)
                {
                    // A feedback source removed in a newer version: drop it.
                }
            }
            ledger.open.put(id, new OpenDecision(id, features, heuristic, prob, opened, expires, rewards));
        }
        return ledger;
    }

    public record OpenDecision(
        long id,
        double[] features,
        double heuristic,
        double chosenProbability,
        long openedAtTick,
        long expiresAtTick,
        EnumMap<FeedbackSource, Double> rewards)
    {
        public Map<FeedbackSource, Double> rewardView()
        {
            return Collections.unmodifiableMap(rewards);
        }
    }
}
