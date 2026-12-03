package com.kenmunk.smarternpc.colony;

import com.kenmunk.smarternpc.Config;
import com.kenmunk.smarternpc.SmarterNpc;
import com.kenmunk.smarternpc.brain.FeedbackSource;
import com.kenmunk.smarternpc.data.DecisionRecord;
import com.kenmunk.smarternpc.data.Goodwill;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.api.entity.citizen.happiness.ExpirationBasedHappinessModifier;
import com.minecolonies.api.entity.citizen.happiness.StaticHappinessSupplier;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The player thanking colonists, which builds goodwill:
 * <ul>
 *     <li>goodwill (0..1) warms the colonist's personality: more helpful and diligent, and more polite in chat</li>
 *     <li>it shows up in MineColonies' happiness as an "Appreciated" modifier for a few days</li>
 *     <li>thanks for a recent decision also rewards that decision (player feedback for the brain)</li>
 * </ul>
 * Repeated thanks the same day give less and less; goodwill fades slowly without them.
 */
public final class Thanks
{
    public static final String HAPPINESS_ID = "smarternpc_thanks";
    private static final Pattern THANKS = Pattern.compile("\\b(thanks|thank you|thank u|thankyou|thx|ty|cheers|much appreciated|well done|good job)\\b");
    private static final long SPAM_TICKS = 100;
    private static final long DEED_WINDOW = 24000;

    private Thanks()
    {
    }

    public static Component thank(final SmartNpcRuntime rt, final ServerLevel level, @Nullable final ServerPlayer player, final ICitizenData c)
    {
        final long now = level.getGameTime();
        final Goodwill g = rt.data().goodwillOf(c.getColony().getID(), c.getId());
        g.current(now);
        if (now - g.lastThankTick < SPAM_TICKS)
        {
            return Component.literal(c.getName() + " already heard you.").withStyle(ChatFormatting.GRAY);
        }

        // what for? the most recent thing this colonist decided or wrote down
        DecisionRecord deed = null;
        for (final DecisionRecord d : rt.data().decisions.values())
        {
            if (d.colonyId == c.getColony().getID() && d.citizenId == c.getId() && !d.thanked && !d.undone
                && now - d.openedTick <= DEED_WINDOW && (deed == null || d.openedTick > deed.openedTick))
            {
                deed = d;
            }
        }
        final double gain = 0.2 * Math.pow(0.5, g.thanksToday) * (deed != null ? 1.5 : 1.0);
        g.value = Math.min(1.0, g.value + gain * (1.0 - g.value));
        g.thanksToday++;
        g.total++;
        g.lastThankTick = now;
        rt.careers().thanked(c);
        if (deed != null)
        {
            deed.thanked = true;
            if (rt.data().brain.ledger().isOpen(deed.id))
            {
                rt.data().brain.ledger().addFeedback(deed.id, FeedbackSource.PLAYER, 1.0);
            }
        }
        rt.data().setDirty();

        try
        {
            c.getCitizenHappinessHandler().addModifier(
                new ExpirationBasedHappinessModifier(HAPPINESS_ID, 1.0, new StaticHappinessSupplier(1.0 + g.value), 3));
            c.markDirty(0);
        }
        catch (final RuntimeException e)
        {
            SmarterNpc.LOGGER.debug("[smarternpc] Could not add the happiness modifier for {}", c.getName(), e);
        }

        final String who = player != null ? player.getName().getString() : "friend";
        final String key = g.value >= 0.6 ? "welcome_warm" : "welcome";
        CitizenChat.say(level, c, CitizenChat.line(rt.personality(c), key, who));
        SmarterNpc.LOGGER.info("[smarternpc] {} thanked {}{}; goodwill {}", who, c.getName(),
            deed != null ? " for decision #" + deed.id : "", String.format("%.2f", g.value));
        return Component.literal("You thanked " + c.getName() + (deed != null && deed.learn ? " for learning " + deed.recipeName : "")
            + ". Goodwill " + Math.round(g.value * 100) + "%.").withStyle(ChatFormatting.LIGHT_PURPLE);
    }

    /** A chat message like "thanks Alice!" or "good job everyone". Returns the colonists it was meant for. */
    public static List<ICitizenData> addressees(final ServerPlayer player, final String message)
    {
        final List<ICitizenData> out = new ArrayList<>();
        final String msg = message.toLowerCase(Locale.ROOT);
        if (!THANKS.matcher(msg).find() || !(player.level() instanceof ServerLevel level))
        {
            return out;
        }
        final double r2 = (double) Config.PLAYER_HEARING_RANGE.get() * Config.PLAYER_HEARING_RANGE.get();
        ICitizenData nearest = null;
        double best = 36.0; // unnamed thanks go to a colonist within 6 blocks
        for (final IColony colony : IColonyManager.getInstance().getColonies(level))
        {
            for (final ICitizenData c : colony.getCitizenManager().getCitizens())
            {
                final Optional<AbstractEntityCitizen> e = c.getEntity();
                if (e.isEmpty())
                {
                    continue;
                }
                final double d = e.get().distanceToSqr(player);
                if (d > r2)
                {
                    continue;
                }
                if (named(msg, c.getName()))
                {
                    out.add(c);
                }
                else if (d < best)
                {
                    best = d;
                    nearest = c;
                }
            }
        }
        if (out.isEmpty() && nearest != null)
        {
            out.add(nearest);
        }
        return out;
    }

    private static boolean named(final String msg, final String fullName)
    {
        final String name = fullName.toLowerCase(Locale.ROOT);
        if (msg.contains(name))
        {
            return true;
        }
        final String first = name.split(" ")[0];
        return first.length() >= 3 && Pattern.compile("\\b" + Pattern.quote(first) + "\\b").matcher(msg).find();
    }
}
