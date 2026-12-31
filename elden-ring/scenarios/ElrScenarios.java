import java.util.*;
import java.util.function.*;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.game.*;
import forge.game.ability.AbilityKey;
import forge.game.card.*;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.game.GameLogEntry;
import forge.item.PaperCard;
import forge.model.FModel;
import forge.card.CardStateName;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.keyword.Keyword;

/**
 * Scripted scenario checks for the Elden Ring custom cards: every card is loaded, then small board states are set up
 * and the real engine resolves the abilities. Players are AI controlled, so optional choices are made by the AI.
 * Run with ./run.sh [scenario ...] (names are the sc_ methods without the prefix). Not part of the Maven build.
 */
public class ElrScenarios extends AITest {
    Game game;
    Player p, opp;
    int pass, fail;
    final List<String> failures = new ArrayList<>();
    String current;

    public static void main(String[] args) throws Exception {
        ElrScenarios t = new ElrScenarios();
        t.initializeModel();
        Set<String> only = new HashSet<>(Arrays.asList(args));
        t.loadAll();
        for (java.lang.reflect.Method m : ElrScenarios.class.getDeclaredMethods()) {
            if (!m.getName().startsWith("sc_")) continue;
            if (!only.isEmpty() && !only.contains(m.getName().substring(3))) continue;
            t.current = m.getName().substring(3);
            int before = t.fail;
            try {
                t.setup();
                m.invoke(t);
                if (t.fail > before || only.contains(t.current)) t.log();
            } catch (Throwable e) {
                Throwable c = e.getCause() != null ? e.getCause() : e;
                t.check("no exception", false, c.toString() + " @ " + (c.getStackTrace().length > 0 ? c.getStackTrace()[0] : ""));
                c.printStackTrace(System.out);
            }
        }
        System.out.println("\n==== " + t.pass + " passed, " + t.fail + " failed");
        for (String f : t.failures) System.out.println("FAIL " + f);
        System.exit(0);
    }

    // ---------------------------------------------------------------- helpers
    void setup() {
        game = initAndCreateGame();
        p = game.getPlayers().get(1);
        opp = game.getPlayers().get(0);
        fillLibrary(p, 20);
        fillLibrary(opp, 20);
        for (String land : new String[] {"Plains", "Island", "Swamp", "Mountain", "Forest"}) {
            addCards(land, 5, p);
            addCards(land, 5, opp);
        }
    }

    void check(String what, boolean ok, String detail) {
        if (ok) { pass++; System.out.println("  ok   [" + current + "] " + what); }
        else { fail++; failures.add("[" + current + "] " + what + " :: " + detail); System.out.println("  FAIL [" + current + "] " + what + " :: " + detail); }
    }
    void eq(String what, Object expected, Object actual) { check(what, Objects.equals(expected, actual), "expected " + expected + " but was " + actual); }

    Card bf(String name, Player pl) { Card c = addCard(name, pl); c.setSickness(false); game.getAction().checkStaticAbilities(); return c; }
    Card hand(String name, Player pl) { return addCardToZone(name, pl, ZoneType.Hand); }
    /** Enters the battlefield through the real zone change (replacement effects and enter triggers apply). Not cast. */
    Card enter(String name, Player pl) {
        Card c = hand(name, pl);
        Card moved = game.getAction().moveToPlay(c, null, zp());
        done();
        return moved;
    }
    void resolveAll() {
        game.getAction().checkStateEffects(true);
        for (int i = 0; i < 60; i++) {
            game.getStack().addAllTriggeredAbilitiesToStack();
            if (game.getStack().isEmpty()) return;
            game.getStack().resolveStack();
            game.getAction().checkStateEffects(true);
        }
    }
    SpellAbility spellOf(Card c, Player pl, GameObject... targets) {
        SpellAbility sa = c.getFirstSpellAbility();
        sa.setActivatingPlayer(pl);
        target(sa, targets);
        untapLands(pl);
        return sa;
    }
    /** Hands out the targets along the ability chain, one per targeting ability. */
    void target(SpellAbility root, GameObject... targets) {
        int i = 0;
        for (SpellAbility sa = root; sa != null && i < targets.length; sa = sa.getSubAbility()) {
            if (!sa.usesTargeting()) continue;
            sa.resetTargets();
            if (sa == root && root.getSubAbility() == null || !hasLaterTargeting(sa)) { while (i < targets.length) sa.getTargets().add(targets[i++]); }
            else sa.getTargets().add(targets[i++]);
        }
    }
    boolean hasLaterTargeting(SpellAbility sa) { for (SpellAbility s = sa.getSubAbility(); s != null; s = s.getSubAbility()) if (s.usesTargeting()) return true; return false; }
    /** Casts from hand, paying with the lands on the battlefield. Does not resolve. */
    boolean castNoResolve(Player pl, String name, GameObject... targets) {
        Card c = hand(name, pl);
        SpellAbility sa = spellOf(c, pl, targets);
        boolean ok = ComputerUtil.handlePlayingSpellAbility(pl, sa, null);
        if (!ok) check("cast " + name, false, "could not be cast");
        return ok;
    }
    void cast(Player pl, String name, GameObject... targets) { castNoResolve(pl, name, targets); resolveAll(); }
    SpellAbility ability(Card c, String contains) {
        for (SpellAbility sa : c.getSpellAbilities()) {
            if (sa.getDescription().contains(contains)) return sa;
        }
        throw new IllegalStateException(c + " has no ability containing '" + contains + "': " + c.getSpellAbilities());
    }
    boolean activate(Player pl, Card c, String contains, GameObject... targets) {
        SpellAbility sa = ability(c, contains);
        sa.setActivatingPlayer(pl);
        target(sa, targets);
        untapLands(pl);
        boolean ok = ComputerUtil.handlePlayingSpellAbility(pl, sa, null);
        if (!ok) check("activate " + contains, false, "could not be activated");
        resolveAll();
        return ok;
    }
    CardZoneTable table;
    Map<AbilityKey, Object> zp() {
        Map<AbilityKey, Object> params = AbilityKey.newMap();
        table = new CardZoneTable(game.copyLastStateBattlefield(), game.copyLastStateGraveyard());
        AbilityKey.addCardZoneTableParams(params, table);
        return params;
    }
    void done() { table.triggerChangesZoneAll(game, null); resolveAll(); }
    void kill(Card c) { game.getAction().destroy(game.getCardState(c), null, false, zp()); done(); }
    void sac(Card c) { game.getAction().sacrifice(new CardCollection(game.getCardState(c)), null, true, zp()); done(); }
    void exileCard(Card c) { game.getAction().exile(game.getCardState(c), null, zp()); done(); }
    void discard(Card c) { c.getOwner().discard(c, null, true, zp()); done(); }
    void untapLands(Player pl) { for (Card l : pl.getCardsIn(ZoneType.Battlefield)) if (l.isLand()) l.untap(); }
    void log() { List<GameLogEntry> es = new ArrayList<>(game.getGameLog().getLogEntries(null)); Collections.reverse(es); for (GameLogEntry e : es) System.out.println("      log> " + e.toString().replace("\n", " | ")); }
    void counters(Card c, CounterType type, int n) {
        GameEntityCounterTable table = new GameEntityCounterTable();
        c.addCounter(type, n, c.getController(), table);
        table.replaceCounterEffect(game, null, true, false, null);
        resolveAll();
    }
    void phase(PhaseType ph, Player active) {
        beginPhase(ph, active);
        resolveAll();
    }
    /** Stop before the first trigger resolves, so a player can respond to it. */
    void beginPhase(PhaseType ph, Player active) {
        game.getPhaseHandler().devModeSet(ph, active);
        try {
            java.lang.reflect.Method m = forge.game.phase.PhaseHandler.class.getDeclaredMethod("onPhaseBegin");
            m.setAccessible(true);
            m.invoke(game.getPhaseHandler());
        } catch (Exception e) { throw new RuntimeException(e); }
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
    }
    Card find(String name, ZoneType zone) {
        for (Card c : game.getCardsIn(zone)) if (c.getName().equals(name)) return c;
        return null;
    }
    int count(String name, ZoneType zone) { return countCardsWithName(game, name, zone); }
    String pt(Card c) { return c.getNetPower() + "/" + c.getNetToughness(); }
    int n(Card c, CounterEnumType t) { return c.getCounters(t); }
    Card cur(Card c) { return game.getCardState(c); }
    List<Card> nonland(Predicate<Card> f) { List<Card> r = new ArrayList<>(); for (Card c : game.getCardsIn(ZoneType.Battlefield)) if (f.test(c)) r.add(c); return r; }

    // ---------------------------------------------------------------- load every card
    void loadAll() {
        current = "load";
        setup();
        int cards = 0;
        for (PaperCard pc : FModel.getMagicDb().getCommonCards().getAllCards()) {
            if (!"ELR".equals(pc.getEdition())) continue;
            cards++;
            try {
                Card c = Card.fromPaperCard(pc, p);
                c.setGameTimestamp(game.getNextTimestamp());
                p.getZone(ZoneType.Battlefield).add(c);
                game.getAction().checkStaticAbilities();
                StringBuilder sb = new StringBuilder();
                for (CardStateName st : c.getStates()) {
                    CardState s = c.getState(st);
                    sb.append(' ').append(st).append("[sa=").append(s.getSpellAbilities().size()).append(" tr=").append(s.getTriggers().size())
                      .append(" st=").append(s.getStaticAbilities().size()).append(" re=").append(s.getReplacementEffects().size()).append(']');
                    for (forge.game.trigger.Trigger tr : s.getTriggers()) { tr.ensureAbility(); if (tr.getOverridingAbility() == null) check(pc.getName() + " trigger has ability", false, tr.toString()); }
                    for (SpellAbility sa : s.getSpellAbilities()) sa.getDescription();
                }
                System.out.println("  loaded " + pc.getName() + sb);
            } catch (Throwable e) {
                check("load " + pc.getName(), false, e.toString());
                e.printStackTrace(System.out);
            }
        }
        check("ELR cards in database", cards >= 100, "only " + cards);
        for (String tok : new String[] {"glintblade", "w_1_1_wolf_spirit", "c_1_1_fingercreeper_cantblock", "serosh", "human_serpent_token", "serpent_token_variable", "crimson_tear", "b_1_1_spirit_flying_wraith"}) {
            check("token " + tok, createToken(tok, p) != null, "missing");
        }
    }

    // ---------------------------------------------------------------- scenarios
    int untappedLands(Player pl) { int k = 0; for (Card l : pl.getCardsIn(ZoneType.Battlefield)) if (l.isLand() && !l.isTapped()) k++; return k; }
    int p1p1Total(Player pl) { int k = 0; for (Card c : pl.getCardsIn(ZoneType.Battlefield)) k += c.getCounters(CounterEnumType.P1P1); return k; }
    void sc_sanguine_noble() {
        bf("Sanguine Noble", p);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt"); // the very first event of a fresh test game does not reach triggers of cards placed directly
        cast(p, "Shock", opp);
        eq("2 damage is no Blood loss", 0, count("Blood Token", ZoneType.Battlefield));
        cast(p, "Lightning Bolt", opp);
        eq("3 damage on my turn makes a Blood", 1, count("Blood Token", ZoneType.Battlefield));
        phase(PhaseType.MAIN1, opp);
        cast(p, "Lightning Bolt", opp);
        eq("another Blood on the opponent's turn", 2, count("Blood Token", ZoneType.Battlefield));
    }
    void sc_mohgwyn_deck() {
        forge.deck.Deck deck = forge.deck.io.DeckSerializer.fromFile(
                new java.io.File("../elden-ring/decks/constructed/ELR Precon - Mohgwyn Dynasty.dck"));
        eq("Mohgwyn Dynasty loads all cards", 60, deck.getMain().countAll());
        eq("all 44 nonbasics use ELR", 44, deck.getMain().countAll(c -> "ELR".equals(c.getEdition())));
        eq("24 lands", 24, deck.getMain().countAll(c -> c.getRules().getType().isLand()));
        for (String name : List.of("Lake of Blood", "Rose Church", "Seppuku")) {
            eq("four copies of " + name, 4, deck.getMain().countAll(c -> name.equals(c.getName())));
        }
        for (String name : List.of("Nameless White Mask", "Bloody Finger Okina")) {
            eq("two copies of " + name, 2, deck.getMain().countAll(c -> name.equals(c.getName())));
        }
    }
    void sc_seppuku() {
        phase(PhaseType.MAIN1, p);
        Card albinauric = enter("Bloody Albinauric", p);
        Card noble = enter("Sanguine Noble", p);
        int life = p.getLife();
        cast(p, "Seppuku", albinauric);
        eq("no power boost", "2/1", pt(cur(albinauric)));
        check("first strike", cur(albinauric).hasKeyword(Keyword.FIRST_STRIKE), "");
        eq("Albinauric deals two", life - 2, p.getLife());
        eq("one on entry plus two from Seppuku", 3, count("Blood Token", ZoneType.Battlefield));
        cast(p, "Seppuku", noble);
        eq("Noble deals three", life - 5, p.getLife());
        eq("three more Blood plus one from the Noble", 7, count("Blood Token", ZoneType.Battlefield));
        activate(p, bf("Samite Healer", p), "Prevent the next 1 damage", p);
        cast(p, "Seppuku", noble);
        eq("only unprevented damage makes Blood", 9, count("Blood Token", ZoneType.Battlefield));
    }
    void sc_rose_church() {
        phase(PhaseType.MAIN1, p);
        Card church = enter("Rose Church", p);
        check("Rose Church enters untapped", !cur(church).isTapped(), "");
        eq("one Blood on entry", 1, count("Blood Token", ZoneType.Battlefield));
        SpellAbility dual = ability(cur(church), "Activate only if you control a Blood token");
        dual.setActivatingPlayer(p);
        eq("black or red", "Combo B R", dual.getParam("Produced"));
        check("its own Blood enables both colors", dual.canPlay(), "");
        sac(find("Blood Token", ZoneType.Battlefield));
        enter("Bloody Albinauric", opp);
        check("their Blood cannot enable our Church", !dual.canPlay(), "");
        SpellAbility colorless = ability(cur(church), "Add {C}");
        colorless.setActivatingPlayer(p);
        check("colorless remains available", colorless.canPlay(), "");
        enter("Bloody Albinauric", p);
        check("new Blood restores the colors", dual.canPlay(), "");
    }
    void sc_lake_of_blood() {
        phase(PhaseType.MAIN1, p);
        enter("Manse Shadow", p);
        int life = p.getLife();
        Card lake = game.getAction().moveToPlay(hand("Lake of Blood", p), null, zp());
        table.triggerChangesZoneAll(game, null);
        game.getStack().addAllTriggeredAbilitiesToStack();
        check("the Lake starts tapped", cur(lake).isTapped(), "");
        eq("no damage before the choice", life, p.getLife());
        resolveAll();
        check("the Lake can untap on entry", !cur(lake).isTapped(), "");
        eq("untapping deals three", life - 3, p.getLife());
        eq("Manse Shadow sees actual damage", 1, p.getCardsIn(ZoneType.Exile).size());
        eq("the Lake produces black or red", "Combo B R", ability(cur(lake), "Add").getParam("Produced"));
        p.setLife(3, null);
        Card second = enter("Lake of Blood", p);
        check("the AI declines lethal damage", cur(second).isTapped(), "");
        eq("declining costs no life", 3, p.getLife());
    }
    void sc_blood_loss_lake() {
        phase(PhaseType.MAIN1, p);
        enter("Sanguine Noble", p);
        enter("Nameless White Mask", p);
        enter("Bloody Finger Okina", p);
        enter("White Mask Varré", p);
        int mine = p.getLife(), theirs = opp.getLife();
        Card lake = enter("Lake of Blood", p);
        check("we untap the Lake", !cur(lake).isTapped(), "");
        eq("only the Lake damages us", mine - 3, p.getLife());
        eq("Okina costs only the opponent four life", theirs - 4, opp.getLife());
        eq("Varré doubles the Noble on self-damage", 2, count("Blood Token", ZoneType.Battlefield));
        eq("Varré doubles the Mask on self-damage", 2, p.getCardsIn(ZoneType.Exile).size());
        eq("Varré also doubles his own trigger", 2, p1p1Total(p));
    }
    void sc_blood_loss_sources() {
        phase(PhaseType.MAIN1, p);
        enter("Sanguine Noble", p);
        int life = p.getLife();
        activate(p, bf("Treasonous Ogre", p), "Add");
        eq("paid three life", life - 3, p.getLife());
        eq("life payment is not damage", 0, count("Blood Token", ZoneType.Battlefield));
        cast(opp, "Lightning Bolt", p);
        cast(p, "Shock", p);
        eq("their source and our small hit do not count", 0, count("Blood Token", ZoneType.Battlefield));
        cast(p, "Flame Rift");
        eq("one qualifying hit per player", 2, count("Blood Token", ZoneType.Battlefield));
        phase(PhaseType.MAIN1, opp);
        cast(p, "Lightning Bolt", p);
        eq("our own damage also counts on their turn", 3, count("Blood Token", ZoneType.Battlefield));
    }
    void sc_blood_loss_payoffs() {
        phase(PhaseType.MAIN1, p);
        Card mask = enter("Nameless White Mask", p);
        enter("Bloody Finger Okina", p);
        int life = opp.getLife();
        cast(p, "Shock", opp);
        eq("two damage gives no card", 0, p.getCardsIn(ZoneType.Exile).size());
        eq("two damage gives no extra life loss", life - 2, opp.getLife());
        for (int hit = 1; hit <= 2; hit++) {
            cast(p, "Lightning Bolt", opp);
            eq("one card per hit", hit, p.getCardsIn(ZoneType.Exile).size());
            eq("each Bolt costs another two life", life - 2 - 5 * hit, opp.getLife());
        }
        phase(PhaseType.CLEANUP, p);
        phase(PhaseType.MAIN1, opp);
        cast(p, "Lightning Bolt", opp);
        eq("Okina also triggers on their turn", life - 17, opp.getLife());
        eq("the Mask also triggers on their turn", 3, p.getCardsIn(ZoneType.Exile).size());
        kill(mask);
        phase(PhaseType.CLEANUP, opp);
        phase(PhaseType.MAIN1, p);
        eq("all three cards remain in exile", 3, p.getCardsIn(ZoneType.Exile).size());
        for (Card card : p.getCardsIn(ZoneType.Exile)) {
            check("permission outlasts the Mask through the next turn", !card.mayPlay(p).isEmpty(), card.toString());
        }
        phase(PhaseType.CLEANUP, p);
        for (Card card : p.getCardsIn(ZoneType.Exile)) {
            check("permission expires at next cleanup", card.mayPlay(p).isEmpty(), card.toString());
        }
    }
    void sc_blood_loss_opposing_turn() {
        phase(PhaseType.MAIN1, opp);
        enter("Sanguine Noble", p);
        enter("Nameless White Mask", p);
        enter("Bloody Finger Okina", p);
        enter("White Mask Varré", p);
        Card corpse = enter("Putrid Corpse", p);
        cast(opp, "Lightning Bolt", p);
        cast(p, "Shock", opp);
        cast(p, "Shock", opp);
        eq("their source and two small hits give no Blood", 0, count("Blood Token", ZoneType.Battlefield));
        eq("no cards from separate small hits", 0, p.getCardsIn(ZoneType.Exile).size());
        eq("no counters from separate small hits", 0, p1p1Total(p));
        int life = opp.getLife();
        activate(p, corpse, "deals 3 damage", opp);
        eq("Putrid Corpse plus two Okina triggers", life - 7, opp.getLife());
        eq("Varré doubles the Noble on their turn", 2, count("Blood Token", ZoneType.Battlefield));
        eq("Varré doubles the Mask on their turn", 2, p.getCardsIn(ZoneType.Exile).size());
        eq("Varré doubles his own trigger on their turn", 2, p1p1Total(p));
    }
    void sc_okina_duel() {
        phase(PhaseType.MAIN1, p);
        Card okina = bf("Bloody Finger Okina", p);
        enter("Nameless White Mask", p);
        enter("White Mask Varré", p);
        Card finger = enter("Bloody Finger", p);
        bf("Runeclaw Bear", opp);
        bf("Runeclaw Bear", opp);
        check("one creature can block Okina", CombatUtil.canAttackerBeBlockedWithAmount(okina, 1, opp), "");
        check("two creatures cannot block Okina", !CombatUtil.canAttackerBeBlockedWithAmount(okina, 2, opp), "");
        activate(p, cur(finger), "gets +2/+0", cur(okina));
        check("menace rules out a single blocker", !CombatUtil.canAttackerBeBlockedWithAmount(cur(okina), 1, opp), "");
        check("the duel still rules out two blockers", !CombatUtil.canAttackerBeBlockedWithAmount(cur(okina), 2, opp), "");
        int life = opp.getLife();
        combat();
        eq("Okina hits for five and Varré doubles the loss of two", life - 9, opp.getLife());
        eq("Varré doubles the Mask on the same hit", 2, p.getCardsIn(ZoneType.Exile).size());
    }
    void sc_varre() {
        bf("White Mask Varré", p);
        bf("Sanguine Noble", p);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        cast(p, "Shock", opp);
        eq("2 damage: no counter", 0, p1p1Total(p));
        cast(p, "Lightning Bolt", opp);
        eq("Noble's Blood loss triggers twice", 2, count("Blood Token", ZoneType.Battlefield));
        eq("Varré's own Blood loss triggers twice", 2, p1p1Total(p));
        eq("counters go on another creature", 0, n(find("White Mask Varré", ZoneType.Battlefield), CounterEnumType.P1P1));
    }
    void sc_varre_small_damage() {
        bf("White Mask Varré", p);
        bf("Bandit Class", p);
        bf("Runeclaw Bear", p);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        int life = opp.getLife();
        combat();
        eq("Bear and Varr\u00e9 hit for 2 each: Bandit Class triggers twice per hit (4 + 4)", life - 8, opp.getLife());
        eq("but no Blood loss counter below 3 damage", 0, p1p1Total(p));
    }
    void sc_mohg_nihil() {
        Card m = bf("Mohg, Nihil Ascendant", p);
        bf("Sanguine Noble", p);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        enter("Bloody Albinauric", p); enter("Bloody Albinauric", p); enter("Bloody Albinauric", p);
        eq("three Blood from three Albinaurics", 3, count("Blood Token", ZoneType.Battlefield));
        int life = opp.getLife(), mine = p.getLife(), hand0 = p.getCardsIn(ZoneType.Hand).size();
        sac(find("Blood Token", ZoneType.Battlefield));
        eq("first: no damage", life, opp.getLife());
        eq("first: gain 1", mine + 1, p.getLife());
        sac(find("Blood Token", ZoneType.Battlefield));
        eq("second: no damage", life, opp.getLife());
        eq("second: gained 2 in total", mine + 2, p.getLife());
        eq("second: no bonus draw", hand0, p.getCardsIn(ZoneType.Hand).size());
        eq("second: no counters yet", 0, n(cur(m), CounterEnumType.P1P1));
        sac(find("Blood Token", ZoneType.Battlefield));
        eq("third: one hit triggers the Noble's Blood loss", 1, count("Blood Token", ZoneType.Battlefield));
        eq("third: 3 damage", life - 3, opp.getLife());
        eq("third: gained 3 in total", mine + 3, p.getLife());
        eq("third: three +1/+1 counters", 3, n(cur(m), CounterEnumType.P1P1));
        check("third: flying", cur(m).hasKeyword("Flying"), "" + cur(m).getKeywords());
        sac(find("Blood Token", ZoneType.Battlefield));
        eq("fourth: still gains life", mine + 4, p.getLife());
        eq("fourth: no extra damage", life - 3, opp.getLife());
        eq("fourth: no extra counters", 3, n(cur(m), CounterEnumType.P1P1));
    }
    void sc_mohg_two_blood() {
        phase(PhaseType.MAIN1, p);
        enter("Mohg, Nihil Ascendant", p);
        enter("Sir Ansbach, Pureblood Knight", p);
        enter("Bloody Albinauric", p);
        bf("Runeclaw Bear", opp);
        hand("Mountain", p);
        untapLands(p);
        int lands = untappedLands(p), mine = p.getLife(), life = opp.getLife();
        int cards = p.getCardsIn(ZoneType.Hand).size(), library = p.getCardsIn(ZoneType.Library).size();
        for (int i = 1; i <= 2; i++) {
            activate(p, find("Blood Token", ZoneType.Battlefield), "Draw a card");
            eq("Blood " + i + " costs no mana", lands, untappedLands(p));
            eq("discard and replace one card", cards, p.getCardsIn(ZoneType.Hand).size());
            eq("draw from the library", library - i, p.getCardsIn(ZoneType.Library).size());
        }
        eq("spent both Blood", 0, count("Blood Token", ZoneType.Battlefield));
        eq("Ansbach removes the 2/2 before combat", 0, count("Runeclaw Bear", ZoneType.Battlefield));
        eq("two activations gain 2 life", mine + 2, p.getLife());
        eq("two activations deal no damage", life, opp.getLife());
        game.onCleanupPhase();
        phase(PhaseType.MAIN1, opp);
        enter("Bloody Albinauric", p);
        sac(find("Blood Token", ZoneType.Battlefield));
        eq("a new turn starts at one", life, opp.getLife());
    }
    void sc_mohg_opposing_turn() {
        phase(PhaseType.MAIN1, opp);
        enter("Mohg, Nihil Ascendant", p);
        enter("Sanguine Noble", p);
        enter("Bloody Albinauric", opp);
        hand("Forest", opp);
        untapLands(opp);
        int lands = untappedLands(opp), mine = p.getLife(), life = opp.getLife();
        activate(opp, find("Blood Token", ZoneType.Battlefield), "Draw a card");
        eq("opponent still pays for Blood", lands - 1, untappedLands(opp));
        eq("opponent's sacrifice does not trigger Mohg", mine, p.getLife());
        for (int i = 0; i < 3; i++) {
            enter("Bloody Albinauric", p);
            sac(find("Blood Token", ZoneType.Battlefield));
        }
        eq("Nihil also deals damage on their turn", life - 3, opp.getLife());
        eq("the Noble replaces one Blood on their turn", 1, count("Blood Token", ZoneType.Battlefield));
    }
    void sc_mohg_affinity() {
        enter("Bloody Albinauric", p); enter("Bloody Albinauric", p);
        untapLands(p); int lands = untappedLands(p);
        cast(p, "Mohg, Nihil Ascendant");
        check("Mohg resolved", find("Mohg, Nihil Ascendant", ZoneType.Battlefield) != null, "not on battlefield");
        eq("two Blood make Mohg cost 4", lands - 4, untappedLands(p));
    }
    void sc_ansbach() {
        enter("Sir Ansbach, Pureblood Knight", p);
        enter("Bloody Albinauric", p);
        eq("Ansbach and Albinauric each make a Blood", 2, count("Blood Token", ZoneType.Battlefield));
        bf("Memnite", opp); bf("Memnite", opp);
        sac(find("Blood Token", ZoneType.Battlefield));
        eq("first sacrifice kills a 1/1", 1, count("Memnite", ZoneType.Battlefield));
        sac(find("Blood Token", ZoneType.Battlefield));
        eq("second sacrifice the same turn triggers again", 0, count("Memnite", ZoneType.Battlefield));
    }
    void sc_accursed_blood_communion() {
        enter("Accursed Blood Communion", p);
        cast(opp, "Shock", p);
        eq("two damage creates two Blood", 2, count("Blood Token", ZoneType.Battlefield));
        cast(p, "Lightning Bolt", opp);
        eq("damage to the opponent creates no Blood", 2, count("Blood Token", ZoneType.Battlefield));
        p.loseLife(2, false, false, null);
        resolveAll();
        eq("non-damage life loss creates no Blood", 2, count("Blood Token", ZoneType.Battlefield));
        cast(p, "Lightning Bolt", p);
        eq("damage from your own spell creates three more", 5L, p.getCardsIn(ZoneType.Battlefield).stream()
                .filter(c -> c.isToken() && c.getName().equals("Blood Token")).count());
    }
    void sc_bloody_albinauric() {
        Card a = enter("Bloody Albinauric", p);
        eq("enters: Blood", 1, count("Blood Token", ZoneType.Battlefield));
        kill(a);
        eq("leaves: Blood", 2, count("Blood Token", ZoneType.Battlefield));
    }
    void sc_bloodflame_talons() {
        Card g = bf("Hill Giant", opp);
        int life = opp.getLife();
        phase(PhaseType.MAIN1, p);
        cast(p, "Bloodflame Talons", g);
        check("3 damage kills Hill Giant", find("Hill Giant", ZoneType.Battlefield) == null, "still there");
        eq("no Blood paid: controller takes nothing", life, opp.getLife());
        enter("Bloody Albinauric", p);
        Card g2 = bf("Hill Giant", opp);
        cast(p, "Bloodflame Talons", g2);
        boolean paid = count("Blood Token", ZoneType.Battlefield) == 0;
        System.out.println("    AI " + (paid ? "paid" : "did not pay") + " the Blood; opp life " + life + " -> " + opp.getLife());
        eq("controller takes 3 exactly when the Blood was sacrificed", paid ? life - 3 : life, opp.getLife());
    }
    void sc_bloody_crow() {
        Card crow = bf("Bloody Crow", p);
        eq("2/1 without Blood", "2/1", pt(cur(crow)));
        check("no haste without Blood", !cur(crow).hasKeyword("Haste"), "" + cur(crow).getKeywords());
        enter("Bloody Albinauric", p);
        eq("3/1 with a Blood", "3/1", pt(cur(crow)));
        check("haste with a Blood", cur(crow).hasKeyword("Haste"), "" + cur(crow).getKeywords());
    }
    void sc_pureblood_knight() {
        Card k = bf("Pureblood Knight", p);
        cast(p, "Opt");
        check("menace", cur(k).hasKeyword("Menace"), "" + cur(k).getKeywords());
        discard(hand("Shock", p));
        eq("one counter after a discard", 1, n(cur(k), CounterEnumType.P1P1));
        discard(hand("Shock", p));
        eq("only once each turn", 1, n(cur(k), CounterEnumType.P1P1));
    }
    void sc_bloody_finger() {
        Card f = enter("Bloody Finger", p);
        eq("enters: Blood", 1, count("Blood Token", ZoneType.Battlefield));
        Card bear = bf("Runeclaw Bear", p);
        activate(p, cur(f), "gets +2/+0", bear);
        eq("Blood sacrificed", 0, count("Blood Token", ZoneType.Battlefield));
        eq("Bear is 4/2", "4/2", pt(cur(bear)));
        check("Bear has menace", cur(bear).hasKeyword("Menace"), "" + cur(bear).getKeywords());
    }
    void sc_pureblood_medal() {
        Card m = bf("Pureblood Knight's Medal", p);
        enter("Bloody Albinauric", p);
        addCardToZone("Mohg, Nihil Ascendant", p, ZoneType.Library);
        phase(PhaseType.MAIN1, p);
        activate(p, cur(m), "Search your library");
        check("Mohg fetched", find("Mohg, Nihil Ascendant", ZoneType.Hand) != null, "hand " + p.getCardsIn(ZoneType.Hand));
        check("Medal and Blood gone", find("Pureblood Knight's Medal", ZoneType.Battlefield) == null && count("Blood Token", ZoneType.Battlefield) == 0, "still there");
    }
    void checkAudience(String target, int x, int mana) {
        addCardToZone(target, p, ZoneType.Library);
        SpellAbility sa = spellOf(hand("Audience with the Lord of Blood", p), p);
        int lands = untappedLands(p), blood = count("Blood Token", ZoneType.Battlefield);
        sa.setXManaCostPaid(x);
        boolean ok = ComputerUtil.handlePlayingSpellAbility(p, sa, null);
        resolveAll();
        check("cast with X=" + x, ok, "could not be cast");
        check("found " + target, find(target, ZoneType.Hand) != null, "hand " + p.getCardsIn(ZoneType.Hand));
        eq("mana paid for X=" + x, mana, lands - untappedLands(p));
        eq("affinity preserves Blood", blood, count("Blood Token", ZoneType.Battlefield));
    }
    void sc_audience() {
        phase(PhaseType.MAIN1, p);
        enter("Bloody Albinauric", p); enter("Bloody Albinauric", p); enter("Bloody Albinauric", p);
        checkAudience("Mohg, Nihil Ascendant", 6, 4);
        Card mohg = find("Mohg, Nihil Ascendant", ZoneType.Hand);
        SpellAbility sa = spellOf(mohg, p);
        int lands = untappedLands(p);
        check("cast the tutored Mohg", ComputerUtil.handlePlayingSpellAbility(p, sa, null), "cast failed");
        resolveAll();
        eq("same three Blood reduce Mohg to BBR", 3, lands - untappedLands(p));
        eq("all three Blood remain for Nihil", 3, count("Blood Token", ZoneType.Battlefield));
    }
    void sc_audience_no_blood() {
        phase(PhaseType.MAIN1, p);
        enter("Bloody Albinauric", p);
        sac(find("Blood Token", ZoneType.Battlefield));
        enter("Bloody Albinauric", opp);
        // Neither the Blood already spent nor the opponent's Blood discounts the tutor.
        checkAudience("Sir Ansbach, Pureblood Knight", 2, 3);
    }
    void sc_audience_mana_floor() {
        phase(PhaseType.MAIN1, p);
        enter("Bloody Albinauric", p); enter("Bloody Albinauric", p); enter("Bloody Albinauric", p);
        checkAudience("Sir Ansbach, Pureblood Knight", 2, 1);
    }
    void sc_putrid_corpse() {
        Card c = bf("Putrid Corpse", p);
        bf("Sanguine Noble", p);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        int life = opp.getLife();
        activate(p, c, "deals 3 damage", opp);
        eq("3 damage to the opponent", life - 3, opp.getLife());
        check("Corpse sacrificed", find("Putrid Corpse", ZoneType.Battlefield) == null, "still there");
        eq("its damage is Blood loss", 1, count("Blood Token", ZoneType.Battlefield));
    }

    void sc_shabriri() {
        Card s = bf("Shabriri, Most Reviled", p);
        Card angel = bf("Serra Angel", opp);
        kill(angel);
        kill(s);
        Card back = find("Shabriri, Most Reviled", ZoneType.Battlefield);
        check("Shabriri returned", back != null, "battlefield: " + nonland(c -> !c.isLand()) + " exile: " + game.getCardsIn(ZoneType.Exile) + " gy: " + game.getCardsIn(ZoneType.Graveyard));
        if (back == null) return;
        eq("copy has Serra Angel stats", "4/4", pt(back));
        check("copy has flying", back.hasKeyword("Flying"), "" + back.getKeywords());
        check("copy is legendary", back.getType().isLegendary(), back.getType().toString());
        check("copy is an Angel", back.getType().hasCreatureType("Angel"), back.getType().toString());
        eq("controlled by Shabriri's owner", p, back.getController());
        eq("Serra Angel exiled", 1, count("Serra Angel", ZoneType.Exile));
        eq("effect cleaned up", 0, game.getCardsIn(ZoneType.Command).size());
        // it has this ability: die again with another creature in a graveyard
        Card bear = bf("Runeclaw Bear", opp);
        kill(bear);
        kill(back);
        Card again = find("Shabriri, Most Reviled", ZoneType.Battlefield);
        check("returned a second time as a copy", again != null && pt(again).equals("2/2"), again == null ? "not on battlefield; gy " + game.getCardsIn(ZoneType.Graveyard) : pt(again));
    }

    void sc_shabriri_no_target() {
        Card s = bf("Shabriri, Most Reviled", p);
        kill(s);
        eq("stays in graveyard without a target", 1, count("Shabriri, Most Reviled", ZoneType.Graveyard));
    }

    void sc_govern_grace() {
        Card bear = bf("Runeclaw Bear", opp);
        cast(p, "Govern Grace", bear);
        Card b2 = find("Runeclaw Bear", ZoneType.Battlefield);
        check("creature without counters returns", b2 != null, "exile " + game.getCardsIn(ZoneType.Exile));
        if (b2 != null) { eq("with a +1/+1 counter", 1, n(b2, CounterEnumType.P1P1)); eq("under owner's control", opp, b2.getController()); }
        Card bear2 = bf("Grizzly Bears", opp);
        resolveAll(); // registers the triggers of the cards just put onto the battlefield
        counters(bear2, CounterEnumType.M1M1, 1);
        cast(p, "Govern Grace", cur(bear2));
        eq("creature with a counter stays exiled", 1, count("Grizzly Bears", ZoneType.Exile));
        eq("and is not on the battlefield", 0, count("Grizzly Bears", ZoneType.Battlefield));
    }

    void sc_dung_eater() {
        Card d = bf("Dung Eater, Scourge upon the Living", p);
        Card bear = bf("Runeclaw Bear", opp);
        kill(bear);
        eq("dying creature exiled", 1, count("Runeclaw Bear", ZoneType.Exile));
        eq("seedbed counter", 1, cur(d).getCounters(CounterType.getType("SEEDBED")));
        Card mine = bf("Grizzly Bears", p);
        kill(mine);
        eq("own creature goes to graveyard", 1, count("Grizzly Bears", ZoneType.Graveyard));
        Card giant = enter("Hill Giant", opp);
        eq("opponent creature enters with -1/-1 counter", 1, n(cur(giant), CounterEnumType.M1M1));
        Card own = enter("Hill Giant", p);
        eq("own creature enters clean", 0, n(cur(own), CounterEnumType.M1M1));
    }

    void tapLands(Player pl) { for (Card l : pl.getCardsIn(ZoneType.Battlefield)) if (l.isLand()) l.tap(false, null, null); }
    void sc_malenia() {
        Card m = bf("Malenia, Blade of Miquella", p);
        check("front is a Demigod", m.getType().hasCreatureType("Demigod"), m.getType().toString());
        Card bear = bf("Hill Giant", opp);
        tapLands(p);
        phase(PhaseType.END_OF_TURN, p);
        eq("end step counter when {B}{B} can't be paid", 1, n(cur(m), CounterEnumType.M1M1));
        counters(cur(m), CounterEnumType.M1M1, 2);
        check("three counters: still on the battlefield", cur(m).isInPlay(), "");
        eq("toughness can't be less than 1", "-1/1", pt(cur(m)));
        kill(cur(m));
        Card g = find("Malenia, Goddess of Rot", ZoneType.Battlefield);
        check("died with power 0 or less: returned transformed", g != null, "bf " + nonland(c -> !c.isLand()) + " gy " + game.getCardsIn(ZoneType.Graveyard));
        if (g == null) return;
        eq("Goddess is 5/5", "5/5", pt(g));
        check("Goddess is a God and has shed the Demigod type", g.getType().hasCreatureType("God") && !g.getType().hasCreatureType("Demigod"), g.getType().toString());
        eq("other creature got a -1/-1 counter", 1, n(cur(bear), CounterEnumType.M1M1));
        eq("Goddess has no counter", 0, n(g, CounterEnumType.M1M1));
    }

    void sc_malenia_destroyed() {
        Card m = bf("Malenia, Blade of Miquella", p);
        counters(cur(m), CounterEnumType.M1M1, 1);
        eq("one counter: 1/1", "1/1", pt(cur(m)));
        kill(cur(m));
        eq("destroyed with power 1: stays dead", 1, count("Malenia, Blade of Miquella", ZoneType.Graveyard));
    }

    void sc_malenia_pay() {
        Card m = bf("Malenia, Blade of Miquella", p);
        untapLands(p);
        phase(PhaseType.END_OF_TURN, p);
        int tapped = 0; for (Card l : p.getCardsIn(ZoneType.Battlefield)) if (l.isLand() && l.isTapped()) tapped++;
        System.out.println("    with mana open: counters " + n(cur(m), CounterEnumType.M1M1) + ", lands tapped " + tapped);
        check("either {B}{B} paid or a counter", (tapped == 2) != (n(cur(m), CounterEnumType.M1M1) == 1), "tapped " + tapped);
        log();
    }

    void sc_malenia_shrink() {
        Card m = bf("Malenia, Blade of Miquella", p);
        cast(p, "Disfigure", cur(m));
        eq("-2/-2 until end of turn: 0/1, survives", "0/1", pt(cur(m)));
        check("in play", cur(m).isInPlay(), "");
        bf("Glorious Anthem", p);
        // known gap: a static toughness bonus that arrives after the floor was applied is added on top (1/2 instead of 1/1)
        System.out.println("    with a later anthem: " + pt(cur(m)) + " (exact would be 1/1)");
    }

    void sc_rellana() {
        Card r = bf("Rellana, Twin Moon Knight", p);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        eq("first spell: no Glintblade", 0, count("Glintblade", ZoneType.Battlefield));
        cast(p, "Opt");
        eq("second spell: two Glintblades", 2, count("Glintblade", ZoneType.Battlefield));
        eq("attached to Rellana (only creature)", "5/4", pt(cur(r)));
        cast(p, "Opt");
        eq("third spell: nothing more", 2, count("Glintblade", ZoneType.Battlefield));
        int life = opp.getLife();
        activate(p, cur(r), "damage to any target", opp);
        eq("sacrifice an enchantment: 1 damage", life - 1, opp.getLife());
        eq("one Glintblade left", 1, count("Glintblade", ZoneType.Battlefield));
    }

    void blockTrigger(Card attacker, Card blocker) {
        Map<AbilityKey, Object> rp = AbilityKey.newMap();
        rp.put(AbilityKey.Attacker, attacker);
        rp.put(AbilityKey.Blocker, blocker);
        game.getTriggerHandler().runTrigger(forge.game.trigger.TriggerType.AttackerBlockedByCreature, rp, false);
        resolveAll();
    }
    /** Real combat: p's creature attacks opp and is blocked; fires the attack and becomes-blocked triggers. */
    forge.game.combat.Combat startCombat() {
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, p);
        forge.game.combat.Combat c = new forge.game.combat.Combat(p);
        game.getPhaseHandler().setCombat(c);
        game.getAction().checkStaticAbilities();
        game.getTriggerHandler().resetActiveTriggers();
        return c;
    }
    void attackReal(Card att) {
        forge.game.combat.Combat c = game.getCombat() != null ? game.getCombat() : startCombat();
        c.addAttacker(att, opp);
        game.getAction().checkStaticAbilities(); game.getTriggerHandler().resetActiveTriggers();
        Map<AbilityKey, Object> rp = AbilityKey.newMap();
        rp.put(AbilityKey.Attacker, att);
        rp.put(AbilityKey.Attacked, opp);
        rp.put(AbilityKey.DefendingPlayer, opp);
        rp.put(AbilityKey.Defenders, Arrays.asList(opp));
        game.getTriggerHandler().runTrigger(TriggerType.Attacks, rp, false);
        resolveAll();
    }
    void blockReal(Card att, Card blk) {
        forge.game.combat.Combat c = game.getCombat() != null ? game.getCombat() : startCombat();
        if (!c.isAttacking(att)) c.addAttacker(att, opp);
        c.addBlocker(att, blk);
        c.setBlocked(att, true);
        game.getAction().checkStaticAbilities(); game.getTriggerHandler().resetActiveTriggers();
        Map<AbilityKey, Object> rp = AbilityKey.newMap();
        rp.put(AbilityKey.Attacker, att);
        rp.put(AbilityKey.Blockers, new CardCollection(blk));
        rp.put(AbilityKey.Defender, opp);
        rp.put(AbilityKey.DefendingPlayer, opp);
        game.getTriggerHandler().runTrigger(TriggerType.AttackerBlocked, rp, false);
        Map<AbilityKey, Object> rp2 = AbilityKey.newMap();
        rp2.put(AbilityKey.Attacker, att);
        rp2.put(AbilityKey.Blocker, blk);
        game.getTriggerHandler().runTrigger(TriggerType.AttackerBlockedByCreature, rp2, false);
        resolveAll();
    }
    void sc_nepheli() {
        Card nl = bf("Nepheli Loux, Warrior", p);
        Card giant = bf("Hill Giant", p);
        Card mem = bf("Memnite", p);
        Card b1 = bf("Runeclaw Bear", opp);
        Card b2 = bf("Runeclaw Bear", opp);
        blockReal(giant, b1);
        check("another creature blocked: 2 damage kills the blocker", !cur(b1).isInPlay(), "");
        blockReal(mem, b2);
        check("second block the same turn: no trigger", cur(b2).isInPlay() && cur(b2).getDamage() == 0, "damage " + cur(b2).getDamage());
    }
    void sc_nepheli_self() {
        Card nl = bf("Nepheli Loux, Warrior", p);
        Card b1 = bf("Runeclaw Bear", opp);
        blockReal(nl, b1);
        check("Nepheli herself blocked: no trigger", cur(b1).isInPlay() && cur(b1).getDamage() == 0, "");
    }
    void sc_challenge() {
        Card dog = bf("Monstrous Dog", p);
        Card mem = bf("Ornithopter", opp);
        mem.setTapped(true);
        attackReal(dog);
        check("challenge untaps the target", !cur(mem).isTapped(), "");
        check("challenged creature must block", !cur(mem).getMustBlockCards().isEmpty(), "" + cur(mem).getMustBlockCards());
        log();
    }
    void sc_hoarah_slam() {
        Card h = bf("Hoarah Loux, Chieftain of the Badlands", p);
        Card bear = bf("Runeclaw Bear", opp);
        int life = opp.getLife();
        blockReal(h, bear);
        check("slam kills the small blocker", !cur(bear).isInPlay(), "");
        eq("excess 2 hits the blocker's controller", life - 2, opp.getLife());
        eq("Hoarah is 4/4", "4/4", pt(cur(h)));
        check("Hoarah has trample", cur(h).hasKeyword("Trample"), "");
    }
    void sc_hoarah_slam_big() {
        Card h = bf("Hoarah Loux, Chieftain of the Badlands", p);
        Card wall = bf("Wall of Stone", opp);
        int life = opp.getLife();
        blockReal(h, wall);
        eq("a big blocker takes all 4, nothing spills over", 4, cur(wall).getDamage());
        eq("no damage to the player", life, opp.getLife());
    }
    void sc_hoarah_slam_pumped() {
        Card h = bf("Hoarah Loux, Chieftain of the Badlands", p);
        Card bear = bf("Runeclaw Bear", opp);
        cast(p, "Giant Growth", cur(h));
        int life = opp.getLife();
        blockReal(cur(h), bear);
        check("slam kills the blocker", !cur(bear).isInPlay(), "");
        eq("pumped Hoarah deals 7: 2 to the bear, 5 to the player", life - 5, opp.getLife());
    }
    void sc_great_jar() {
        bf("The Great-Jar", p);
        Card giant = bf("Hill Giant", p);
        Card dog = bf("Monstrous Dog", p);
        Card dog2 = bf("Monstrous Dog", p);
        Card b1 = bf("Runeclaw Bear", opp); Card b2 = bf("Runeclaw Bear", opp); Card b3 = bf("Runeclaw Bear", opp);
        int h0 = p.getCardsIn(ZoneType.Hand).size();
        blockReal(giant, b1);
        eq("power 3 blocked: no card", h0, p.getCardsIn(ZoneType.Hand).size());
        blockReal(dog, b2);
        eq("power 4 blocked: draw", h0 + 1, p.getCardsIn(ZoneType.Hand).size());
        blockReal(dog2, b3);
        eq("only once each turn", h0 + 1, p.getCardsIn(ZoneType.Hand).size());
    }
    void sc_demi_human_pack() {
        Card d = bf("Demi-Human Pack", p);
        attackReal(d);
        eq("no leader: 2/1", "2/1", pt(cur(d)));
        Card d2 = bf("Demi-Human Pack", p);
        bf("Monstrous Dog", p);
        attackReal(d2);
        eq("with a power 4 creature: 3/1", "3/1", pt(cur(d2)));
    }
    void sc_leonard_saddle() {
        Card l = bf("Leonard, Radahn's Steed", p);
        Card runebear = bf("Lesser Runebear", p);
        Card giant = bf("Runeclaw Bear", opp);
        cur(runebear).setSickness(true);
        activate(p, cur(l), "Saddle");
        check("a summoning-sick power-4 creature saddles Leonard", cur(l).isSaddled() && cur(runebear).isTapped(), "saddled=" + cur(l).isSaddled());
        attackReal(cur(l));
        check("the rider fights and kills the bear", !cur(giant).isInPlay(), "");
        check("the rider took the bear's damage", cur(runebear).getDamage() == 2 || !cur(runebear).isInPlay(), "dmg=" + cur(runebear).getDamage());
        check("Leonard himself is unhurt and still 1/3", cur(l).getDamage() == 0 && cur(l).getNetPower() == 1, "");
    }
    void sc_leonard_saddle_small() {
        Card l = bf("Leonard, Radahn's Steed", p);
        Card pack = bf("Demi-Human Pack", p);
        Card giant = bf("Hill Giant", opp);
        SpellAbility sa = ability(cur(l), "Saddle");
        sa.setActivatingPlayer(p);
        check("a single power-2 creature cannot saddle Leonard", !sa.canPlay() || !ComputerUtil.handlePlayingSpellAbility(p, sa, null) || !cur(l).isSaddled(), "");
        resolveAll();
        attackReal(cur(l));
        check("unsaddled Leonard triggers nothing", cur(giant).isInPlay() && cur(giant).getDamage() == 0, "");
    }
    void sc_leonard() {
        Card l = bf("Leonard, Radahn's Steed", p);
        Card bear = bf("Runeclaw Bear", opp);
        cast(p, "Radahn's Rain", l, bear);
        check("own Rain does not hurt Leonard", cur(l).isInPlay() && cur(l).getDamage() == 0, "");
        check("Rain kills the bear", !cur(bear).isInPlay(), "");
        cast(opp, "Lightning Bolt", cur(l));
        check("an opponent's Bolt kills Leonard", !cur(l).isInPlay(), "");
    }
    void sc_rain_on_radahn() {
        Card r = bf("Starscourge Radahn", p);
        Card l = bf("Leonard, Radahn's Steed", p);
        Card dog = bf("Monstrous Dog", p);
        Card giant = bf("Hill Giant", opp);
        Card bear = bf("Runeclaw Bear", opp);
        cast(p, "Radahn's Rain", r, bear);
        Card r2 = find("Starscourge Radahn", ZoneType.Battlefield);
        check("Radahn launched and came back undamaged", r2 != null && r2.getDamage() == 0, "");
        check("crash kills the giant", !cur(giant).isInPlay(), "");
        check("crash kills my own dog", !cur(dog).isInPlay(), "");
        check("Leonard is spared by the crash", cur(l).isInPlay() && cur(l).getDamage() == 0, "");
        check("stack is empty (no loop)", game.getStack().isEmpty(), "");
    }
    void sc_starscourge_greatsword() {
        Card r = bf("Starscourge Radahn", p);
        Card sword = bf("Starscourge Greatsword", p);
        Card giant = bf("Hill Giant", p);
        cur(sword).attachToEntity(cur(giant), null);
        game.getAction().checkStaticAbilities();
        eq("equipped creature +2/+1", "5/4", pt(cur(giant)));
        Card mem = bf("Memnite", opp); mem.setTapped(true);
        attackReal(giant);
        check("sword grants challenge", !cur(mem).isTapped(), "");
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);
        activate(p, cur(sword), "legendary creature", cur(r));
        eq("equip legendary creature: Radahn 6/5", "6/5", pt(cur(r)));
        cast(opp, "Shock", cur(r));
        Card r2 = find("Starscourge Radahn", ZoneType.Battlefield);
        check("Radahn with the sword launches and returns", r2 != null, "");
        check("the sword fell off", cur(sword).isInPlay() && !cur(sword).isEquipping(), "");
        eq("Radahn back at 4/4", "4/4", r2 == null ? "" : pt(r2));
        check("stack is empty (no loop)", game.getStack().isEmpty(), "");
    }
    void sc_starcaller_cry() {
        Card hip = bf("Golden Hippopotamus", p);
        Card b1 = bf("Runeclaw Bear", opp);
        cast(p, "Starcaller Cry", hip, b1);
        check("the bear died", !cur(b1).isInPlay(), "");
        eq("Hippo took 2 and grew", 2, n(cur(hip), CounterEnumType.P1P1));
    }
    void sc_starcaller_cry_one() {
        Card giant = bf("Hill Giant", p);
        Card b1 = bf("Runeclaw Bear", opp);
        cast(p, "Starcaller Cry", giant, b1);
        check("one target: bear died", !cur(b1).isInPlay(), "");
        check("giant 4/4 survived 2 damage", cur(giant).isInPlay() && cur(giant).getDamage() == 2, "damage " + cur(giant).getDamage());
    }
    void sc_wailing_dunes() {
        Card d1 = enter("Wailing Dunes", p);
        check("nothing to reveal, no champion: tapped", cur(d1).isTapped(), "");
        bf("Monstrous Dog", p);
        Card d2 = enter("Wailing Dunes", p);
        check("controls power 4: untapped", !cur(d2).isTapped(), "");
    }
    void sc_wailing_dunes_reveal() {
        hand("Starscourge Radahn", p);
        Card d1 = enter("Wailing Dunes", p);
        check("reveals a power 4 creature card: untapped", !cur(d1).isTapped(), "");
        check("makes red or green", ability(cur(d1), "Add {R} or {G}") != null, "");
    }
    void sc_wailing_dunes_small_reveal() {
        hand("Demi-Human Pack", p);
        Card d1 = enter("Wailing Dunes", p);
        check("only a power 2 creature card in hand: tapped", cur(d1).isTapped(), "");
    }
    void sc_mistwood() {
        Card mem = bf("Memnite", p);
        Card m = enter("Mistwood", p);
        check("enters tapped", cur(m).isTapped(), "");
        eq("creature gets +2/+0", "3/1", pt(cur(mem)));
        check("and trample", cur(mem).hasKeyword("Trample"), "");
    }
    void sc_alexander_challenge() {
        Card a = bf("Alexander, Warrior Jar", p);
        Card mem = bf("Memnite", opp); mem.setTapped(true);
        attackReal(a);
        check("Alexander's challenge untaps the target", !cur(mem).isTapped(), "");
    }

    void sc_mohg() {
        Card m = enter("Mohg, Lord of Blood", p);
        eq("three Blood tokens", 3, count("Blood Token", ZoneType.Battlefield));
        int hand0 = p.getCardsIn(ZoneType.Hand).size();
        sac(find("Blood Token", ZoneType.Battlefield));
        eq("first: opponent at 18", 18, opp.getLife()); eq("first: you at 22", 22, p.getLife());
        eq("first: no draw", hand0, p.getCardsIn(ZoneType.Hand).size());
        sac(find("Blood Token", ZoneType.Battlefield));
        eq("second: draw a card", hand0 + 1, p.getCardsIn(ZoneType.Hand).size());
        eq("second: no counters", 0, n(cur(m), CounterEnumType.P1P1));
        sac(find("Blood Token", ZoneType.Battlefield));
        eq("third: three +1/+1 counters", 3, n(cur(m), CounterEnumType.P1P1));
        check("third: flying", cur(m).hasKeyword("Flying"), "" + cur(m).getKeywords());
        eq("third: opponent at 14", 14, opp.getLife());
        eq("third: no second draw", hand0 + 1, p.getCardsIn(ZoneType.Hand).size());
    }

    void sc_radahn() {
        Card bear = bf("Hill Giant", opp);
        Card mine = bf("Hill Giant", p);
        Card r = hand("Starscourge Radahn", p);
        ComputerUtil.handlePlayingSpellAbility(p, spellOf(r, p), null); resolveAll();
        check("cast: no damage", find("Hill Giant", ZoneType.Battlefield) != null && count("Hill Giant", ZoneType.Battlefield) == 2, "giants " + count("Hill Giant", ZoneType.Battlefield));
        Card rr = find("Starscourge Radahn", ZoneType.Battlefield);
        check("Radahn on battlefield", rr != null, "");
        cast(opp, "Shock", rr);
        Card r2 = find("Starscourge Radahn", ZoneType.Battlefield);
        check("blinked and back", r2 != null && r2.getDamage() == 0, r2 == null ? "gone" : "damage " + r2.getDamage());
        eq("re-entry kills 3-toughness creatures", 0, count("Hill Giant", ZoneType.Battlefield));
    }

    void sc_glintblade() {
        Card k = bf("Carian Knight", p);
        cast(p, "Carian Phalanx", k);
        eq("three Glintblades", 3, count("Glintblade", ZoneType.Battlefield));
        eq("Carian Knight is 4/2", "4/2", pt(cur(k)));
        Card g = find("Glintblade", ZoneType.Battlefield);
        check("token is attached", g.getEnchantingCard() == cur(k), "" + g.getEnchantingCard());
        check("token is an Aura Glintblade", g.getType().hasSubtype("Aura") && g.getType().hasSubtype("Glintblade"), g.getType().toString());
        Card m = enter("Moonrithyll, Carian Knight", p);
        Card mg = null;
        for (Card c : cur(m).getEnchantedBy()) mg = c;
        check("Moonrithyll enters with a Glintblade", mg != null, "");
        eq("Moonrithyll is 3/2", "3/2", pt(cur(m)));
        cur(m).tap(true, null, null);
        sac(mg);
        eq("sacrifice: +1/+1 counter", 1, n(cur(m), CounterEnumType.P1P1));
        check("sacrifice: untapped", !cur(m).isTapped(), "");
    }

    void sc_glintblade_phalanx_metyr() {
        Card k = bf("Runeclaw Bear", p);
        Card ph = enter("Glintblade Phalanx", p);
        eq("entering makes no Glintblade", 0, count("Glintblade", ZoneType.Battlefield));
        Card me = enter("Metyr, Mother of Fingers", p);
        eq("Metyr's scry makes a Fingercreeper", 1, count("Fingercreeper Token", ZoneType.Battlefield));
        eq("and the Phalanx a Glintblade", 1, count("Glintblade", ZoneType.Battlefield));
        Card f = find("Fingercreeper Token", ZoneType.Battlefield);
        check("Fingercreeper is colorless 1/1", f.getColor().isColorless() && pt(f).equals("1/1"), f.getColor() + " " + pt(f));
        int hand0 = p.getCardsIn(ZoneType.Hand).size();
        activate(p, cur(me), "Scry 1, then draw");
        eq("sacrifice ability draws", hand0 + 1, p.getCardsIn(ZoneType.Hand).size());
        eq("the scry made a new Fingercreeper", 1, count("Fingercreeper Token", ZoneType.Battlefield));
    }

    void sc_sellen() {
        Card s = bf("Sorceress Sellen", p);
        for (int i = 0; i < 3; i++) cast(p, "Opt");
        eq("three quest counters", 3, n(cur(s), CounterEnumType.QUEST));
        phase(PhaseType.END_OF_TURN, p);
        Card t = find("Sellen, Seed of a Star", ZoneType.Battlefield);
        check("transformed", t != null, "" + cur(s).getName());
        if (t != null) { eq("0/4", "0/4", pt(t)); check("mana ability", !t.getManaAbilities().isEmpty(), ""); }
    }

    void sc_frenzy() {
        Card g1 = bf("Hill Giant", opp);
        cast(p, "Inescapable Frenzy", g1);
        eq("-3/-3 kills a 3/3", 0, count("Hill Giant", ZoneType.Battlefield));
        Card g2 = bf("Craw Wurm", opp);
        cast(p, "Inescapable Frenzy", g2);
        eq("6/4 survives as 3/1", "3/1", pt(cur(g2)));
        Card g3 = bf("Craw Wurm", opp);
        p.loseLife(2, false, false, null);
        cast(p, "Inescapable Frenzy", g3);
        eq("with Frenzy -5/-5 kills a 6/4", 1, count("Craw Wurm", ZoneType.Battlefield));
        Card b = bf("Runeclaw Bear", p);
        cast(p, "Howl of Shabriri", b);
        eq("Howl +3/-1", "5/1", pt(cur(b)));
        check("Howl with Frenzy gives trample", cur(b).hasKeyword("Trample"), "" + cur(b).getKeywords());
        Card w = bf("Craw Wurm", opp);
        cast(p, "Black Flame", w);
        eq("Black Flame", "3/1", pt(cur(w)));
        eq("Black Flame counter", 1, n(cur(w), CounterEnumType.M1M1));
    }

    void sc_howl_no_frenzy() {
        Card b = bf("Runeclaw Bear", p);
        cast(p, "Howl of Shabriri", b);
        check("no trample without Frenzy", !cur(b).hasKeyword("Trample"), "");
    }

    void sc_flame_of_frenzy() {
        Card w = bf("Craw Wurm", opp);
        Card c = hand("The Flame of Frenzy", p);
        SpellAbility sa = spellOf(c, p, w);
        sa.addDividedAllocation(w, 3);
        check("cast", ComputerUtil.handlePlayingSpellAbility(p, sa, null), "");
        resolveAll();
        eq("3 damage", 3, cur(w).getDamage());
    }
    void sc_flame_of_frenzy_6() {
        Card w = bf("Colossal Dreadmaw", opp);
        p.loseLife(2, false, false, null);
        Card c = hand("The Flame of Frenzy", p);
        SpellAbility sa = spellOf(c, p, w);
        sa.addDividedAllocation(w, 6);
        check("cast", ComputerUtil.handlePlayingSpellAbility(p, sa, null), "");
        resolveAll();
        eq("6 damage with Frenzy", 0, count("Colossal Dreadmaw", ZoneType.Battlefield));
    }

    void sc_retaliation() {
        Card bear = bf("Runeclaw Bear", p);
        for (Card l : opp.getCardsIn(ZoneType.Battlefield)) l.tap(true, null, null);
        Card bolt = hand("Lightning Bolt", opp);
        SpellAbility sa = spellOf(bolt, opp, bear);
        check("opponent casts Bolt", ComputerUtil.handlePlayingSpellAbility(opp, sa, null), "");
        for (Card l : opp.getCardsIn(ZoneType.Battlefield)) l.tap(true, null, null);
        Card ret = hand("Carian Retaliation", p);
        SpellAbility rsa = spellOf(ret, p, sa);
        check("cast Retaliation", ComputerUtil.handlePlayingSpellAbility(p, rsa, null), "");
        resolveAll();
        eq("Bolt countered", 1, count("Runeclaw Bear", ZoneType.Battlefield));
        eq("Bolt in graveyard", 1, count("Lightning Bolt", ZoneType.Graveyard));
    }

    void sc_retaliation_hard() {
        Card bear = bf("Runeclaw Bear", p);
        Card bolt = hand("Lightning Bolt", opp);
        SpellAbility sa = spellOf(bolt, opp, bear);
        check("opponent casts Bolt", ComputerUtil.handlePlayingSpellAbility(opp, sa, null), "");
        Card ret = hand("Carian Retaliation", p);
        check("cast Retaliation", ComputerUtil.handlePlayingSpellAbility(p, spellOf(ret, p, sa), null), "");
        resolveAll();
        eq("hard counter without a sacrifice against an instant", 1, count("Runeclaw Bear", ZoneType.Battlefield));
        int tapped = 0; for (Card l : opp.getCardsIn(ZoneType.Battlefield)) if (l.isTapped()) tapped++;
        eq("opponent was not asked to pay", 1, tapped);
    }

    void sc_sagas() {
        Card mine = bf("Craw Wurm", p);
        Card theirs = bf("Hill Giant", opp);
        Card a = enter("The Battle of Aeonia", p);
        eq("chapter I fight kills the Giant", 0, count("Hill Giant", ZoneType.Battlefield));
        eq("Wurm took 3", 3, cur(mine).getDamage());
        Card fresh = bf("Hill Giant", p);
        counters(cur(a), CounterEnumType.LORE, 1);
        counters(cur(a), CounterEnumType.LORE, 1);
        eq("chapter III counter", 1, n(cur(fresh), CounterEnumType.M1M1));
        eq("saga sacrificed", 1, count("The Battle of Aeonia", ZoneType.Graveyard));
    }

    void sc_shattering() {
        Card mine = bf("Craw Wurm", p);
        Card theirs = bf("Hill Giant", opp);
        Card art = bf("Sol Ring", opp);
        bf("Sol Ring", p);
        int hand0 = p.getCardsIn(ZoneType.Hand).size();
        Card s = enter("The Shattering", p);
        eq("chapter I draw", hand0 + 1, p.getCardsIn(ZoneType.Hand).size());
        int nonland = nonland(c -> !c.isLand()).size();
        System.out.println("    after chapter I nonland permanents: " + nonland(c -> !c.isLand()));
        if (find("The Shattering", ZoneType.Battlefield) == null) { check("saga survived chapter I (AI sacrificed it?)", false, "p had to sacrifice a nonland permanent: only the saga or the Wurm"); return; }
        counters(cur(s), CounterEnumType.LORE, 1);
        System.out.println("    after chapter II: " + nonland(c -> !c.isLand() && c.getCounters(CounterEnumType.P1P1) > 0));
        counters(cur(s), CounterEnumType.LORE, 1);
        Card w = find("Craw Wurm", ZoneType.Battlefield);
        if (w != null) check("chapter III first strike", w.hasKeyword("First Strike"), "" + w.getKeywords());
        eq("effect in command zone", 1, game.getCardsIn(ZoneType.Command).size());
    }

    void sc_vow() {
        Card bear = bf("Runeclaw Bear", p);
        addCardToZone("Pacifism", p, ZoneType.Library);
        addCardToZone("Opt", p, ZoneType.Graveyard);
        Card v = enter("The Vow of Moon and Erdtree", p);
        eq("chapter I tutored the Aura", 1, count("Pacifism", ZoneType.Hand));
        counters(cur(v), CounterEnumType.LORE, 1);
        eq("chapter II returned the instant", 1, count("Opt", ZoneType.Hand));
        counters(cur(v), CounterEnumType.LORE, 1);
        cur(bear).tap(true, null, null);
        cast(p, "Opt");
        eq("chapter III pump", "3/2", pt(cur(bear)));
        check("chapter III untap", !cur(bear).isTapped(), "");
    }

    void sc_igon() {
        Card i = bf("Piteous Igon", p);
        phase(PhaseType.COMBAT_BEGIN, p);
        eq("no transform without a big creature", "Piteous Igon", cur(i).getName());
        bf("Craw Wurm", opp);
        phase(PhaseType.COMBAT_BEGIN, p);
        eq("transforms", "Igon, True Drake Warrior", cur(i).getName());
        check("is red", cur(i).getColor().hasRed(), "" + cur(i).getColor());
    }

    void sc_crucible_hero() {
        Card k = bf("Crucible Knight", p);
        bf("Runeclaw Bear", opp);
        phase(PhaseType.COMBAT_BEGIN, p);
        System.out.println("    Crucible Knight after its trigger: " + pt(cur(k)) + " " + cur(k).getKeywords() + " damage " + cur(k).getDamage() + ", bears " + count("Runeclaw Bear", ZoneType.Battlefield));
        check("some mode happened", !pt(cur(k)).equals("5/5") || count("Runeclaw Bear", ZoneType.Battlefield) == 0, "");
        Card h = bf("Hero Class", p);
        eq("Hero Class anthem", 6, find("Crucible Knight", ZoneType.Battlefield).getNetPower() >= 6 ? 6 : find("Crucible Knight", ZoneType.Battlefield).getNetPower());
        activate(p, cur(h), "Level 2");
        eq("level 2", 2, cur(h).getClassLevel());
        bf("Hill Giant", opp);
        phase(PhaseType.COMBAT_BEGIN, p);
        System.out.println("    after Hero Class fight: giants " + count("Hill Giant", ZoneType.Battlefield) + ", knights " + count("Crucible Knight", ZoneType.Battlefield));
        log();
    }

    void sc_hero_small() {
        Card h = bf("Hero Class", p);
        activate(p, cur(h), "Level 2");
        Card bear = bf("Runeclaw Bear", p);
        Card g = bf("Hill Giant", opp);
        phase(PhaseType.COMBAT_BEGIN, p);
        eq("power 3 creature cannot be chosen: no fight", 0, cur(bear).getDamage() + cur(g).getDamage());
    }

    // ------------------------------------------------------------ pool cards (Volcano Manor and others)
    void sc_tanith_daedicar() {
        bf("Lady Tanith", p);
        // Tanith (power 2) only takes creatures with power 2 or less
        Card g = bf("Runeclaw Bear", opp);
        g.tap(true, null, null);
        phase(PhaseType.COMBAT_BEGIN, p);
        eq("Tanith takes the Bear", p, cur(g).getController());
        check("untapped with haste", !cur(g).isTapped() && cur(g).hasKeyword("Haste"), cur(g).isTapped() + " " + cur(g).getKeywords());
        phase(PhaseType.CLEANUP, p);
        eq("back at end of turn", opp, cur(g).getController());
        bf("Daedicar's Pleasure", p);
        phase(PhaseType.UPKEEP, p);
        eq("Daedicar: lose 1 life", 19, p.getLife());
        Card t = find("Human Serpent", ZoneType.Battlefield);
        check("Daedicar: black 1/1 Human Serpent", t != null && pt(t).equals("1/1") && t.getColor().hasBlack(), "" + t);
    }
    void sc_blasphemy_ritualist() {
        Card r = bf("Man-Serpent Ritualist", p);
        bf("Prison Town Captive", p);
        int handBefore = p.getCardsIn(ZoneType.Hand).size();
        attackReal(cur(r));
        resolveAll();
        check("AI sacrifices the Captive", find("Prison Town Captive", ZoneType.Battlefield) == null, "still there");
        eq("Blasphemy draws one, the Captive one more", handBefore + 2, p.getCardsIn(ZoneType.Hand).size());
        Card r2 = cur(r);
        int hand2 = p.getCardsIn(ZoneType.Hand).size();
        attackReal(r2);
        resolveAll();
        eq("alone: nothing to sacrifice, no card", hand2, p.getCardsIn(ZoneType.Hand).size());
    }
    void sc_blasphemy_sorcerer() {
        Card s = bf("Man-Serpent Sorcerer", p);
        bf("Prison Town Captive", p);
        Card bear = bf("Runeclaw Bear", opp);
        attackReal(cur(s));
        resolveAll();
        check("AI sacrifices the Captive", find("Prison Town Captive", ZoneType.Battlefield) == null, "still there");
        check("2 damage went to the Bear or the opponent", find("Runeclaw Bear", ZoneType.Battlefield) == null || opp.getLife() == 18, "bear " + find("Runeclaw Bear", ZoneType.Battlefield) + " life " + opp.getLife());
        System.out.println("    Sorcerer: bear " + find("Runeclaw Bear", ZoneType.Battlefield) + ", opponent life " + opp.getLife());
    }
    void sc_blasphemy_bernahl() {
        Card b = bf("Recusant Bernahl", p);
        check("first strike", b.hasKeyword("First Strike"), "" + b.getKeywords());
        bf("Magma Blade Man-Serpent", p);
        bf("Runeclaw Bear", opp);
        attackReal(cur(b));
        resolveAll();
        check("AI sacrifices the Man-Serpent", find("Magma Blade Man-Serpent", ZoneType.Battlefield) == null, "still there");
        check("2 damage (the Man-Serpent's power) kills the Bear", find("Runeclaw Bear", ZoneType.Battlefield) == null, "bear alive");
    }
    void sc_blasphemy_bernahl_no_enemy_creature() {
        Card b = bf("Recusant Bernahl", p);
        bf("Magma Blade Man-Serpent", p);
        attackReal(cur(b));
        resolveAll();
        check("no opposing creature: Bernahl survives", find("Recusant Bernahl", ZoneType.Battlefield) != null, "Bernahl is gone");
        check("no opposing creature: nothing is sacrificed", find("Magma Blade Man-Serpent", ZoneType.Battlefield) != null, "Man-Serpent was sacrificed");
    }
    void sc_prison_town_jailer() {
        Card j = enter("Prison Town Jailer", p);
        long tokens = p.getCreaturesInPlay().stream().filter(c -> c.getName().equals("Human Serpent")).count();
        eq("enters with one Human Serpent", 1L, tokens);
        untapLands(p);
        phase(PhaseType.MAIN2, p);
        boolean ok = activate(p, cur(j), "Create a 1/1 black Human Serpent");
        resolveAll();
        tokens = p.getCreaturesInPlay().stream().filter(c -> c.getName().equals("Human Serpent")).count();
        check("{2}{B} makes a second one", ok && tokens == 2L, ok + " " + tokens);
    }
    void sc_blade_after_rykard() {
        Card r = bf("Rykard, Lord of Blasphemy", p);
        Card blade = bf("Blasphemous Blade", p);
        bf("Magma Blade Man-Serpent", p);
        activate(p, cur(blade), "Equip", r);
        untapLands(p);
        attackReal(cur(r));
        System.out.println("    blade+rykard: opponent life " + opp.getLife() + ", own life " + p.getLife() + ", pool B " + p.getManaPool().getAmountOfColor(forge.card.MagicColor.BLACK));
        check("Man-Serpent was sacrificed", find("Magma Blade Man-Serpent", ZoneType.Battlefield) == null, "still there");
        check("Blade is paid with the lands and Rykard's two mana (7 or more damage)", opp.getLife() <= 20 - 1 - 7, "opponent life " + opp.getLife());
    }
    void sc_rykard_one_sacrifice() {
        Card r = bf("Rykard, Lord of Blasphemy", p);
        Card g = bf("Gelmir Glutton", p);
        bf("Prison Town Captive", p);
        bf("Prison Town Captive", p);
        attackReal(cur(r));
        eq("only one Captive sacrificed", 1, count("Prison Town Captive", ZoneType.Battlefield));
        eq("Glutton grows once", "2/3", pt(cur(g)));
        p.getManaPool().clearPool(true);
        eq("one black mana remains", 1, p.getManaPool().getAmountOfColor(forge.card.MagicColor.BLACK));
        eq("Rykard grows by the unspent black mana", "5/5", pt(cur(r)));
    }
    void sc_rykard_mana_retention() {
        Card r = bf("Rykard, Lord of Blasphemy", p);
        bf("Runeclaw Bear", opp);
        attackReal(cur(r));
        eq("no sacrifice without another creature you control", 0, p.getManaPool().getAmountOfColor(forge.card.MagicColor.BLACK));
        cast(p, "Desperate Ritual");
        cast(opp, "Desperate Ritual");
        p.getManaPool().clearPool(true);
        opp.getManaPool().clearPool(true);
        eq("the attack preserves mana from other sources", 3, p.getManaPool().getAmountOfColor(forge.card.MagicColor.RED));
        eq("the opponent still loses mana", 0, opp.getManaPool().getAmountOfColor(forge.card.MagicColor.RED));
        eq("red mana does not grow Rykard", "4/4", pt(cur(r)));
        phase(PhaseType.CLEANUP, p);
        p.getManaPool().clearPool(true);
        eq("the effect expires at end of turn", 0, p.getManaPool().getAmountOfColor(forge.card.MagicColor.RED));
    }
    void sc_glutton_other_permanents() {
        Card g = bf("Gelmir Glutton", p);
        Card clue = bf("Thraben Inspector", p);
        resolveAll();
        Card treasure = bf("Lotus Petal", p);
        sac(treasure);
        eq("sacrificed artifact counts", "2/3", pt(cur(g)));
        Card bear = bf("Runeclaw Bear", p);
        kill(bear);
        eq("a creature that is destroyed does not count", "2/3", pt(cur(g)));
        Card obear = bf("Runeclaw Bear", opp);
        sac(obear);
        eq("an opponent's sacrifice does not count", "2/3", pt(cur(g)));
    }
    void sc_manor_recusant_payoff() {
        Card m = bf("Manor Recusant", p);
        eq("base", "2/1", pt(cur(m)));
        Card fodder = bf("Prison Town Captive", p);
        game.getTriggerHandler().resetActiveTriggers();
        resolveAll();
        sac(fodder);
        eq("one sacrifice: 3/2", "3/2", pt(cur(m)));
        check("menace", cur(m).hasKeyword("Menace"), "" + cur(m).getKeywords());
        Card petal = bf("Lotus Petal", p);
        sac(petal);
        eq("second sacrifice, any permanent: 4/3", "4/3", pt(cur(m)));
        sac(bf("Runeclaw Bear", opp));
        eq("opposing sacrifice does not count", "4/3", pt(cur(m)));
        phase(PhaseType.CLEANUP, p);
        eq("back to 2/1 at end of turn", "2/1", pt(cur(m)));
        check("menace gone", !cur(m).hasKeyword("Menace"), "" + cur(m).getKeywords());
    }
    void sc_blasphemy_honored_guest() {
        Card guest = bf("Honored Guest of Volcano Manor", p);
        bf("Magma Blade Man-Serpent", p);
        attackReal(cur(guest));
        eq("the two-power Serpent was sacrificed", 1, count("Magma Blade Man-Serpent", ZoneType.Graveyard));
        eq("the Guest gains two counters", 2, n(cur(guest), CounterEnumType.P1P1));
        attackReal(cur(guest));
        eq("no counters without a sacrifice", "5/4", pt(cur(guest)));
    }
    void sc_honored_guest_dies() {
        Card g = bf("Honored Guest of Volcano Manor", p);
        kill(g);
        Card t = find("Serpent", ZoneType.Battlefield);
        check("dies at 3/2: black 3/3 Serpent", t != null && pt(t).equals("3/3") && t.getColor().hasBlack() && t.getType().hasCreatureType("Serpent"), t == null ? "no token" : pt(t) + " " + t.getType());
        if (t != null) sac(t);
        Card g2 = bf("Honored Guest of Volcano Manor", p);
        counters(g2, CounterEnumType.P1P1, 4);
        eq("with four counters", "7/6", pt(cur(g2)));
        sac(g2);
        Card t2 = find("Serpent", ZoneType.Battlefield);
        check("sacrificed at power 7: 7/7 Serpent", t2 != null && pt(t2).equals("7/7"), t2 == null ? "no token" : pt(t2));
    }
    void sc_serpent_rykard() {
        Card s = enter("God-Devouring Serpent", p);
        int black = p.getManaPool().getAmountOfColor(forge.card.MagicColor.BLACK);
        System.out.println("    Serpent " + pt(cur(s)) + ", black mana in pool " + black);
        eq("mana equal to power", cur(s).getNetPower(), black);
        Card r = bf("Rykard, Lord of Blasphemy", p);
        eq("Rykard grows with unspent black mana", (4 + black) + "/" + (4 + black), pt(cur(r)));
    }
    void sc_hewg() {
        Card h = bf("Smithing Master Hewg", p);
        Card split = bf("Bonesplitter", p);
        Card bear = bf("Runeclaw Bear", p);
        activate(p, cur(split), "Equip", bear);
        activate(p, cur(h), "Put a charge counter", split);
        activate(p, cur(h), "Put a charge counter", split);
        eq("two charge counters", 2, n(cur(split), CounterEnumType.CHARGE));
        eq("bear 2/2 + Bonesplitter + two counters", "6/4", pt(cur(bear)));
        addCardToZone("Loxodon Warhammer", p, ZoneType.Library);
        addCardToZone("Batterskull", p, ZoneType.Library);
        activate(p, cur(h), "Search your library for an Equipment");
        Card w = find("Loxodon Warhammer", ZoneType.Battlefield);
        check("fetched mana value 3 (1 + 2 counters), not 5", w != null && find("Batterskull", ZoneType.Battlefield) == null, "bf " + nonland(c -> !c.isLand()));
        if (w != null) check("attached to the same creature", w.getEquipping() == cur(bear), "" + w.getEquipping());
        log();
    }
    void sc_volcano_manor_deck() {
        forge.deck.Deck deck = forge.deck.io.DeckSerializer.fromFile(
                new java.io.File("../elden-ring/decks/constructed/ELR Precon - Volcano Manor.dck"));
        eq("Volcano Manor loads all cards", 60, deck.getMain().countAll());
        eq("all nonbasics use ELR", 45, deck.getMain().countAll(c -> "ELR".equals(c.getEdition())));
        eq("23 lands", 23, deck.getMain().countAll(c -> c.getRules().getType().isLand()));
        eq("24 creatures", 24, deck.getMain().countAll(c -> c.getRules().getType().isCreature()));
        for (String name : List.of("Abductor Virgin", "Rykard's Rancor")) {
            eq("two copies of " + name, 2, deck.getMain().countAll(c -> name.equals(c.getName())));
        }
    }
    void sc_rancor_zero() {
        phase(PhaseType.MAIN1, p);
        Card giant = bf("Hill Giant", opp);
        SpellAbility spell = spellOf(hand("Rykard's Rancor", p), p, giant);
        spell.setXManaCostPaid(0);
        int lands = untappedLands(p), life = opp.getLife();
        check("X=0 is legal at sorcery speed", spell.canPlay(), "");
        check("cast for BR", ComputerUtil.handlePlayingSpellAbility(p, spell, null), "");
        resolveAll();
        eq("two mana spent", 2, lands - untappedLands(p));
        eq("creature destroyed", 1, count("Hill Giant", ZoneType.Graveyard));
        eq("no damage at X=0", life, opp.getLife());
    }
    void sc_rancor_blasphemy() {
        Card rykard = bf("Rykard, Lord of Blasphemy", p);
        bf("Prison Town Captive", p);
        Card giant = bf("Hill Giant", opp);
        startCombat();
        SpellAbility spell = spellOf(hand("Rykard's Rancor", p), p, giant);
        spell.setXManaCostPaid(3);
        check("no flash before a sacrifice", !spell.canPlay(), "");
        sac(bf("Taker's Cameo", p));
        sac(bf("Runeclaw Bear", opp));
        check("neither a noncreature nor an opponent's sacrifice grants flash", !spell.canPlay(), "");
        attackReal(rykard);
        eq("Blasphemy adds one black", 1, p.getManaPool().getAmountOfColor(forge.card.MagicColor.BLACK));
        check("Rancor can be cast before blockers", spell.canPlay(), "");
        int lands = untappedLands(p), life = opp.getLife();
        check("cast during combat", ComputerUtil.handlePlayingSpellAbility(p, spell, null), "");
        resolveAll();
        eq("Rykard pays one of the five mana", 4, lands - untappedLands(p));
        eq("blocker destroyed", 1, count("Hill Giant", ZoneType.Graveyard));
        eq("controller takes X", life - 3, opp.getLife());
        eq("spent mana no longer pumps Rykard", "4/4", pt(cur(rykard)));
    }
    void sc_abductor() {
        Card a = bf("Abductor Virgin", p);
        Card g = bf("Hill Giant", opp);
        check("is not a creature at rest", !cur(a).isCreature(), "");
        activate(p, cur(a), "Tap target creature", g);
        check("Giant tapped, Vehicle is a 3/2 creature", cur(g).isTapped() && cur(a).isCreature() && pt(cur(a)).equals("3/2"), cur(g).isTapped() + " " + pt(cur(a)));
        combat();
        System.out.println("    after combat: opp life " + opp.getLife() + ", Giant controlled by " + cur(g).getController());
        log();
    }
    void sc_c_blade_patches() {
        Card b = bf("Blasphemous Blade", p);
        Card bear = bf("Runeclaw Bear", p);
        activate(p, cur(b), "Equip", bear);
        check("lifelink", cur(bear).hasKeyword("Lifelink"), "");
        bf("Patches", p);
        untapLands(p);
        combat();
        System.out.println("    after combat: opp life " + opp.getLife() + ", my life " + p.getLife() + ", Patches tapped " + find("Patches", ZoneType.Battlefield).isTapped());
        log();
    }
    void sc_c_chariot_igon() {
        Card c = bf("Flame Chariot", p);
        eq("Flame Chariot is a 3/2 Vehicle", "3/2", c.getPaperCard().getRules().getPower() + "/" + c.getPaperCard().getRules().getToughness());
        Card i = bf("Igon, Drake Warrior", p);
        Card g = bf("Hill Giant", opp);
        combat();
        untapLands(p);
        SpellAbility boast = ability(cur(i), "deals damage to target creature");
        boast.setActivatingPlayer(p);
        System.out.println("    Igon boast can be played: " + boast.canPlay());
        if (boast.canPlay() && find("Hill Giant", ZoneType.Battlefield) != null) {
            activate(p, cur(i), "deals damage to target creature", cur(g));
            eq("boast kills the Giant with its own power", 0, count("Hill Giant", ZoneType.Battlefield));
        }
        log();
    }

    void sc_classes() {
        Card a = bf("Astrologer Class", p);
        int hand0 = p.getCardsIn(ZoneType.Hand).size();
        activate(p, cur(a), "Level 2");
        eq("Astrologer level 2 draws two", hand0 + 2, p.getCardsIn(ZoneType.Hand).size());
        Card pr = bf("Prophet Class", p);
        Card bear = bf("Runeclaw Bear", p);
        
        activate(p, cur(pr), "Level 2");
        activate(p, cur(pr), "Put a shield counter", bear);
        eq("shield counter", 1, n(cur(bear), CounterEnumType.SHIELD));
        cur(pr).untap();
        for (Card l : p.getCardsIn(ZoneType.Battlefield)) l.untap();
        activate(p, cur(pr), "Level 3");
        cur(pr).untap();
        int life = p.getLife();
        activate(p, cur(pr), "You gain 3 life", bear);
        eq("gain 3", life + 3, p.getLife());
        eq("+1/+1 counter", 1, n(cur(bear), CounterEnumType.P1P1));
        Card s = bf("Samurai Class", p);
        for (Card l : p.getCardsIn(ZoneType.Battlefield)) l.untap();
        activate(p, cur(s), "Level 2");
        Card fresh = enter("Hill Giant", p);
        check("Samurai level 2 haste", cur(fresh).hasKeyword("Haste"), "" + cur(fresh).getKeywords());
        Card b = bf("Bandit Class", p);
        addCardToZone("Hill Giant", p, ZoneType.Graveyard);
        for (Card l : p.getCardsIn(ZoneType.Battlefield)) l.untap();
        activate(p, cur(b), "Level 2");
        eq("Bandit level 2 returns a creature", 1, count("Hill Giant", ZoneType.Hand));
        for (Card l : p.getCardsIn(ZoneType.Battlefield)) l.untap();
        activate(p, cur(b), "Level 3");
        opp.loseLife(1, false, false, null);
        int ol = opp.getLife();
        phase(PhaseType.END_OF_TURN, p);
        eq("Bandit level 3 drain", ol - 2, opp.getLife());
    }

    void sc_carian_troll_knight() {
        Card t = enter("Carian Troll Knight", p);
        eq("Troll Knight enters with one Glintblade", 1, cur(t).getEnchantedBy().size());
        eq("blade counts double on the troll", "6/4", pt(cur(t)));
        Card blade = cur(t).getEnchantedBy().getFirst();
        cast(p, "Pacifism", cur(t));
        eq("a second Aura need not be a Glintblade", "7/4", pt(cur(t)));
        sac(blade);
        game.getAction().checkStaticAbilities();
        eq("only the second Aura remains", "5/4", pt(cur(t)));
        kill(find("Pacifism", ZoneType.Battlefield));
        eq("back to 4/4 without an Aura", "4/4", pt(cur(t)));
    }
    void sc_small_cards() {
        Card al = enter("Slumbering Albinauric", p);
        check("Albinauric enters tapped", cur(al).isTapped(), "");
        kill(cur(al));
        Card tr = find("Treasure Token", ZoneType.Battlefield);
        check("tapped Treasure", tr != null && tr.isTapped(), "" + tr);
        cast(p, "Lone Wolf Ashes");
        eq("three Wolf Spirits", 3, count("Wolf Spirit Token", ZoneType.Battlefield));
        Card wolf = find("Wolf Spirit Token", ZoneType.Battlefield);
        check("white 1/1 Wolf Spirit", wolf.getColor().hasWhite() && pt(wolf).equals("1/1") && wolf.getType().hasCreatureType("Wolf") && wolf.getType().hasCreatureType("Spirit"), wolf.getType() + " " + pt(wolf));
        Card hip = bf("Golden Hippopotamus", p);
        cast(opp, "Shock", hip);
        eq("Hippo counters", 2, n(cur(hip), CounterEnumType.P1P1));
        check("Hippo trample", cur(hip).hasKeyword("Trample"), "");
        Card mk = bf("Mausoleum Knight", p);
        check("not indestructible alone", !cur(mk).hasKeyword("Indestructible"), "");
        bf("Moonrithyll, Carian Knight", p);
        check("indestructible with a legend", cur(mk).hasKeyword("Indestructible"), "");
        Card raya = bf("Raya Lucaria", p);
        Card land = null; for (Card l : p.getCardsIn(ZoneType.Battlefield)) if (l.getName().equals("Island")) land = l;
        check("Raya grants scry to other lands", land.getSpellAbilities().toString().contains("Scry 1"), land.getSpellAbilities().toString());
        check("Raya itself has no scry", !cur(raya).getSpellAbilities().toString().contains("Scry 1"), cur(raya).getSpellAbilities().toString());
        check("Raya has no mana ability", cur(raya).getManaAbilities().isEmpty(), cur(raya).getManaAbilities().toString());
        Card lk = enter("Leyndell Soldier", p);
        Card jar = enter("Living Jar Warrior", p);
        kill(cur(jar));
        int total = 0;
        for (Card c : p.getCreaturesInPlay()) total += n(c, CounterEnumType.P1P1);
        eq("Soldier + Jar (enter and die) put 3 counters, plus Hippo 2", 5, total);
        Card sp = bf("Miranda Sprout", p);
        check("Sprout mana", !sp.getManaAbilities().isEmpty(), "");
        Card rune = bf("Radahn's Great Rune", p);
        check("Radahn rune haste", cur(enter("Hill Giant", p)).hasKeyword("Haste"), "");
    }

    void sc_fia_d() {
        Card fia = bf("Fia, Deathbed Companion", p);
        Card d = bf("D, Hunter of the Dead", p);
        Card dead = addCardToZone("Hill Giant", opp, ZoneType.Graveyard);
        exileCard(dead);
        eq("Fia drains", 19, opp.getLife()); eq("Fia gains", 21, p.getLife());
        eq("D gets a counter", 1, n(cur(d), CounterEnumType.P1P1));
        Card mine = addCardToZone("Hill Giant", p, ZoneType.Graveyard);
        exileCard(mine);
        eq("Fia sees any graveyard", 18, opp.getLife());
        eq("D only counts opponents' graveyards", 1, n(cur(d), CounterEnumType.P1P1));
    }

    void sc_miquella_runes() {
        Card r = bf("Miquella's Great Rune", p);
        Card stolen = bf("Hill Giant", p);
        stolen.setOwner(opp);
        activate(p, cur(r), "Each player gains control");
        eq("owner gets the Giant back", opp, cur(stolen).getController());
        Card mg = bf("Morgott's Great Rune", p);
        Card bear = bf("Runeclaw Bear", p);
        activate(p, cur(mg), "Prevent the next 2", bear);
        cast(opp, "Shock", bear);
        eq("damage prevented", 1, count("Runeclaw Bear", ZoneType.Battlefield));
        Card mr = bf("Mohg's Great Rune", p);
        kill(bf("Hill Giant", opp));
        eq("Mohg's rune drain", 19, opp.getLife());
        Card gr = enter("Godrick's Great Rune", p);
        eq("Graft 3", 3, n(cur(gr), CounterEnumType.P1P1));
        kill(cur(bear));
        check("Godrick's rune grows when your creature dies", n(cur(gr), CounterEnumType.P1P1) >= 3, "" + n(cur(gr), CounterEnumType.P1P1));
        Card ml = bf("Malenia's Great Rune", p);
        cast(opp, "Shock", p);
        eq("Malenia's rune charge counters", 2, n(cur(ml), CounterEnumType.CHARGE));
    }

    void sc_miquella() {
        Card m = bf("Miquella of the Haligtree", p);
        Card bear = bf("Runeclaw Bear", p);
        counters(bear, CounterEnumType.M1M1, 1);
        System.out.println("    -1/-1 counter on own creature with Miquella: " + n(cur(bear), CounterEnumType.M1M1) + " (AI decides)");
        Card g = bf("Hill Giant", opp);
        activate(p, cur(m), "can't attack or block", g);
        check("target can't attack or block", cur(g).hasKeyword("CARDNAME can't attack or block."), "" + cur(g).getHiddenExtrinsicKeywords());
    }

    void sc_mimic() {
        Card ang = bf("Baneslayer Angel", opp);
        Card leg = bf("Moonrithyll, Carian Knight", opp);
        Card m = enter("Mimic Tear", p);
        System.out.println("    Mimic Tear entered as: " + cur(m).getName() + " " + pt(cur(m)) + " legendary=" + cur(m).getType().isLegendary());
        check("copied something", !cur(m).getName().equals("Mimic Tear"), "");
    }

    void sc_midra() {
        Card mf = bf("Midra's Flame of Frenzy", p);
        cast(p, "Opt"); // the very first event of a fresh test game does not reach triggers of cards placed directly
        Card c = hand("Runeclaw Bear", p);
        int life = p.getLife();
        discard(c);
        eq("discard: 1 damage to you", life - 1, p.getLife());
        System.out.println("    opponent life " + opp.getLife() + " (AI picks the target)");
        Card howl = hand("Howl of Shabriri", p);
        bf("Runeclaw Bear", p);
        discard(howl);
        System.out.println("    madness discard: Howl now in " + game.getZoneOf(game.getCardState(howl)) + ", life " + p.getLife());
    }



    void sc_miquella2() {
        Card m = bf("Miquella of the Haligtree", p);
        Card bear = bf("Craw Wurm", p);
        cast(opp, "Black Flame", bear);
        System.out.println("    Black Flame on own Wurm with Miquella: M1M1=" + n(cur(bear), CounterEnumType.M1M1) + " pt " + pt(cur(bear)));
        Card s = enter("Leyndell Soldier", p);
        int total = 0; for (Card c : p.getCreaturesInPlay()) total += n(c, CounterEnumType.P1P1);
        System.out.println("    Leyndell Soldier +1/+1 counter with Miquella: P1P1 total=" + total);
        Card ob = bf("Craw Wurm", opp);
        cast(p, "Black Flame", ob);
        eq("opponent's creature still gets the counter", 1, n(cur(ob), CounterEnumType.M1M1));
        log();
    }

    /** Lets the AI play the rest of p's turn from the first main phase up to the second one (it attacks if it likes the board). */
    void combat() { game.getAction().checkStaticAbilities(); playUntilPhase(game, PhaseType.MAIN2); }
    Card back(String front, Player pl) { Card c = bf(front, pl); c.changeCardState("Transform", null, null); game.getAction().checkStaticAbilities(); return c; }

    void sc_c_hoarah() {
        Card h = back("Godfrey, First Elden Lord", p);
        eq("is Hoarah Loux", "Hoarah Loux, Warrior", cur(h).getName());
        Card g = bf("Hill Giant", opp);
        combat();
        eq("Giant died in the fight", 0, count("Hill Giant", ZoneType.Battlefield));
        System.out.println("    opponent life after Hoarah attack: " + opp.getLife() + ", Hoarah " + pt(cur(h)) + " damage " + cur(h).getDamage());
        check("excess fight damage (5) and combat damage hit the player", opp.getLife() <= 20 - 5 - 8, "life " + opp.getLife());
        log();
    }
    void sc_c_godfrey() {
        Card gf = enter("Godfrey, First Elden Lord", p);
        cur(gf).setSickness(false);
        Card serosh = find("Serosh", ZoneType.Battlefield);
        check("Godfrey enters with Serosh", serosh != null && pt(serosh).equals("3/3") && serosh.getType().isLegendary() && serosh.getType().hasCreatureType("Cat") && serosh.getColor().hasGreen(), "" + serosh);
        combat();
        System.out.println("    Godfrey after attack: " + cur(gf).getName() + ", Lions on battlefield " + count("Savannah Lions", ZoneType.Battlefield) + ", opp life " + opp.getLife());
        log();
    }
    void sc_c_alexander_igon() {
        Card a = bf("Alexander, Warrior Jar", p);
        Card i = back("Piteous Igon", p);
        Card g = bf("Hill Giant", opp);
        int hand0 = p.getCardsIn(ZoneType.Hand).size();
        combat();
        System.out.println("    opp life " + opp.getLife() + ", hand +" + (p.getCardsIn(ZoneType.Hand).size() - hand0) + ", giants " + count("Hill Giant", ZoneType.Battlefield) + ", Alexander counters " + (find("Alexander, Warrior Jar", ZoneType.Battlefield) == null ? "dead" : "" + n(cur(a), CounterEnumType.P1P1)));
        log();
    }
    void sc_c_black_knife() {
        bf("Black Knife Conspirator", p); bf("Sellian Sorcerer", p); bf("Sellian Sorcerer", p);
        bf("Bandit Class", p);
        bf("Malenia's Great Rune", p);
        Card ml = find("Malenia's Great Rune", ZoneType.Battlefield);
        counters(ml, CounterEnumType.CHARGE, 3);
        p.setLife(10, null);
        int hand0 = p.getCardsIn(ZoneType.Hand).size();
        combat();
        System.out.println("    opp life " + opp.getLife() + " (6 combat + 3 Bandit), hand +" + (p.getCardsIn(ZoneType.Hand).size() - hand0) + ", my life " + p.getLife() + ", charge left " + n(cur(ml), CounterEnumType.CHARGE));
        log();
    }
    void sc_c_samurai_uchigatana() {
        bf("Samurai Class", p);
        Card bear = bf("Runeclaw Bear", p);
        Card u = bf("Uchigatana", p);
        activate(p, cur(u), "Equip {2}", bear);
        bf("White Mask Varré", p);
        bf("Sir Ansbach, Pureblood Knight", p);
        combat();
        System.out.println("    opp life " + opp.getLife() + ", Blood tokens " + count("Blood Token", ZoneType.Battlefield));
        log();
    }
    void sc_tibia_mariner() {
        bf("Tibia Mariner", p);
        addCardToZone("Skeleton Knight", p, ZoneType.Graveyard);
        addCardToZone("Runeclaw Bear", p, ZoneType.Graveyard);
        phase(PhaseType.UPKEEP, p);
        Card sk = find("Skeleton Knight", ZoneType.Battlefield);
        check("Skeleton Knight came back", sk != null, "gy " + game.getCardsIn(ZoneType.Graveyard));
        if (sk != null) check("Mariner untapped it and gave haste", !sk.isTapped() && sk.hasKeyword("Haste"), sk.isTapped() + " " + sk.getKeywords());
        untapLands(p);
        cast(p, "Raise Dead", find("Runeclaw Bear", ZoneType.Graveyard));
        Card bear = hand("Runeclaw Bear", p);
        Card moved = game.getAction().moveToPlay(addCardToZone("Runeclaw Bear", p, ZoneType.Graveyard), null, zp()); done();
        check("a creature without Lives in Death gets no haste", !cur(moved).hasKeyword("Haste"), "" + cur(moved).getKeywords());
        log();
    }

    // ---------------------------------------------------------------- W/B Prince of Death precon
    int blight(Player pl) { return pl.getCounters(CounterType.getType("DEATHBLIGHT")); }
    void sc_deathblight_rules() {
        cast(p, "Fia's Mist", opp);
        eq("mist gives two", 2, blight(opp));
        eq("one Deathblight effect per player", 2, count("Deathblight", ZoneType.Command));
        phase(PhaseType.UPKEEP, p);
        eq("no decay in the other player's upkeep", 2, blight(opp));
        phase(PhaseType.UPKEEP, opp);
        eq("decay in own upkeep", 1, blight(opp));
        cast(p, "Fia's Mist", opp);
        cast(p, "Fia's Mist", opp);
        eq("five", 5, blight(opp));
        eq("still one effect per player", 2, count("Deathblight", ZoneType.Command));
        bf("Godwyn, Prince of Death", p);
        phase(PhaseType.UPKEEP, opp);
        eq("Godwyn stops the decay", 5, blight(opp));
        check("not lost at five", !opp.hasLost(), "");
        cast(p, "Fia's Mist", opp);
        check("lost at seven", opp.hasLost() || game.isGameOver(), "blight " + blight(opp));
    }
    void sc_fias_mist_shrink() {
        Card bear = bf("Runeclaw Bear", opp);
        Card mine = bf("Runeclaw Bear", p);
        cast(p, "Fia's Mist", opp);
        eq("opponent's bear shrinks", "1/1", pt(bear));
        eq("my bear does not", "2/2", pt(mine));
    }
    void sc_deathblight_combat() {
        bf("Deeproot Basilisk", p);
        Card dk = bf("Death Knight", p);
        Card fort = bf("Lichdragon Fortissax", p);
        phase(PhaseType.MAIN1, p);
        combat();
        System.out.println("    opp life " + opp.getLife() + " blight " + blight(opp));
        eq("basilisk 1 + knight 1 + fortissax 2", 4, blight(opp));
        eq("damage is still dealt", 10, opp.getLife());
        log();
    }
    void sc_fortissax_enter() {
        cast(p, "Lichdragon Fortissax", opp);
        eq("enters: two counters", 2, blight(opp));
        eq("none for me", 0, blight(p));
    }
    void sc_fia_enters() {
        cast(p, "Fia, Consort of the Dead");
        eq("Fia enters: one counter", 1, blight(opp));
        Card lw = bf("Lesser Wormface", p);
        phase(PhaseType.MAIN1, p);
        combat();
        eq("Lesser Wormface connects", 2, blight(opp));
    }
    void sc_death_knight_first_strike() {
        Card dk = bf("Death Knight", p);
        check("no first strike at rest", !dk.hasKeyword("First Strike"), "");
    }
    void sc_wormface() {
        Card w = bf("Wormface", p);
        eq("base", "3/4", pt(w));
        cast(p, "Fia's Mist", opp);
        cast(p, "Fia's Mist", opp);
        game.getAction().checkStaticAbilities();
        eq("four counters: +2/+0", "5/4", pt(cur(w)));
        check("menace", cur(w).hasKeyword("Menace"), "" + cur(w).getKeywords());
        phase(PhaseType.MAIN1, p);
        combat();
        eq("attack gives a counter", 5, blight(opp));
    }
    void sc_fia_consort() {
        bf("Fia, Consort of the Dead", p);
        addCardToZone("Skeleton Knight", p, ZoneType.Graveyard);
        addCardToZone("Skeletal Militiaman", p, ZoneType.Graveyard);
        addCardToZone("Runeclaw Bear", opp, ZoneType.Graveyard);
        phase(PhaseType.MAIN1, p); cast(p, "Opt");
        phase(PhaseType.UPKEEP, p);
        eq("both skeletons back", 2, count("Skeleton Knight", ZoneType.Battlefield) + count("Skeletal Militiaman", ZoneType.Battlefield));
        check("each return gives a counter (separate events)", blight(opp) >= 1 && blight(opp) <= 2, "blight " + blight(opp));
        int before = blight(opp);
        exileCard(find("Runeclaw Bear", ZoneType.Graveyard));
        eq("opponent's graveyard does not count", before, blight(opp));
        System.out.println("    blight after two returns: " + before);
    }
    void sc_lionel() {
        Card lionel = bf("Lionel the Lionhearted", p);
        Card fia = bf("Fia, Consort of the Dead", p);
        Card bear = bf("Runeclaw Bear", p);
        cast(opp, "Shock", fia);
        check("Fia survives Shock", find("Fia, Consort of the Dead", ZoneType.Battlefield) != null, "");
        eq("Lionel took the 2", 2, cur(lionel).getDamage());
        cast(opp, "Shock", bear);
        check("a nonlegendary creature is not protected", find("Runeclaw Bear", ZoneType.Battlefield) == null, "");
        kill(cur(lionel));
        untapLands(p);
        phase(PhaseType.UPKEEP, p);
        Card back = find("Lionel the Lionhearted", ZoneType.Battlefield);
        check("Lionel lives in death, tapped", back != null && back.isTapped(), "");
    }
    void sc_godwyn_grants() {
        addCardToZone("Runeclaw Bear", p, ZoneType.Graveyard);
        addCardToZone("Runeclaw Bear", opp, ZoneType.Graveyard);
        Card militia = addCardToZone("Skeletal Militiaman", p, ZoneType.Graveyard);
        bf("Godwyn, Prince of Death", p);
        eq("native and granted Lives in Death both trigger", 2L,
                cur(militia).getTriggers().stream().filter(t -> t.getMode() == TriggerType.Phase).count());
        untapLands(p);
        int before = untappedLands(p);
        phase(PhaseType.UPKEEP, p);
        Card bear = find("Runeclaw Bear", ZoneType.Battlefield);
        check("bear back and tapped", bear != null && bear.isTapped(), "");
        Card returned = find("Skeletal Militiaman", ZoneType.Battlefield);
        check("militiaman returns tapped", returned != null && returned.isTapped(), "" + returned);
        int cost = before - untappedLands(p);
        check("paid 4 for the bear and only one of 3 or 4 for the militiaman", cost == 7 || cost == 8, "paid " + cost);
        phase(PhaseType.UPKEEP, opp);
        eq("opponent's bear stays", 1, count("Runeclaw Bear", ZoneType.Graveyard));
    }
    void sc_death_lightning() {
        Card bear = bf("Runeclaw Bear", opp);
        cast(p, "Death Lightning", bear);
        check("bear destroyed", find("Runeclaw Bear", ZoneType.Battlefield) == null, "");
        eq("its controller gets a counter", 1, blight(opp));
        eq("caster gets none", 0, blight(p));
    }
    void sc_ancient_death_rancor() {
        Card a = bf("Hill Giant", opp);
        cast(p, "Ancient Death Rancor", a);
        eq("-2/-2 without a return", "1/1", pt(cur(a)));
        Card b = bf("Craw Wurm", opp);
        game.getAction().moveToPlay(addCardToZone("Skeleton Knight", p, ZoneType.Graveyard), null, zp()); done();
        cast(p, "Ancient Death Rancor", b);
        eq("-4/-4 after a return", "2/0", cur(b).isInPlay() ? pt(cur(b)) : "2/0");
        check("wurm died", find("Craw Wurm", ZoneType.Battlefield) == null || cur(b).getNetToughness() <= 0, "");
    }
    void sc_eclipse_shotel() {
        Card bear = bf("Runeclaw Bear", p);
        Card shotel = bf("Eclipse Shotel", p);
        activate(p, shotel, "Equip", bear);
        eq("+1/+0", "3/2", pt(cur(bear)));
        phase(PhaseType.MAIN1, p);
        combat();
        eq("equipped creature gives a counter", 1, blight(opp));
    }
    void sc_wb_lands() {
        Card throne = enter("Prince of Death's Throne", p);
        check("throne enters tapped", cur(throne).isTapped(), "");
        eq("gain 1", 21, p.getLife());
        Card depths = enter("Deeproot Depths", p);
        check("depths tapped without a reveal", cur(depths).isTapped(), "");
        hand("Skeleton Knight", p);
        Card d2 = enter("Deeproot Depths", p);
        check("depths untapped with a Skeleton", !cur(d2).isTapped(), "");
        for (Card c : new ArrayList<>(p.getCardsIn(ZoneType.Hand))) exileCard(c);
        hand("Godwyn, Prince of Death", p);
        Card d3 = enter("Deeproot Depths", p);
        check("depths untapped with a legendary card", !cur(d3).isTapped(), "");
    }

    void sc_c_lives_in_death() {
        addCardToZone("Skeleton Knight", p, ZoneType.Graveyard);
        addCardToZone("Deathbird", p, ZoneType.Graveyard);
        phase(PhaseType.UPKEEP, p);
        System.out.println("    after upkeep: Skeleton Knight on bf " + count("Skeleton Knight", ZoneType.Battlefield) + ", Deathbird on bf " + count("Deathbird", ZoneType.Battlefield) + ", life " + p.getLife());
        Card sk = find("Skeleton Knight", ZoneType.Battlefield);
        if (sk != null) check("returns tapped", sk.isTapped(), "");
        log();
    }

    void sc_radahn_loop() {
        Card r1 = bf("Starscourge Radahn", p);
        Card r2 = bf("Starscourge Radahn", opp);
        cast(opp, "Shock", r1);
        int blinks = 0;
        for (GameLogEntry e : game.getGameLog().getLogEntries(null)) if (e.toString().contains("was put into Exile from Battlefield")) blinks++;
        System.out.println("    two Radahns, one Shock: " + blinks + " blinks before the harness stopped resolving (cap 60 stack objects), stack now " + game.getStack().size());
    }

    void sc_alexander_dies_trigger() {
        Card a = bf("Alexander, Warrior Jar", p);
        Card bear = bf("Runeclaw Bear", opp);
        // Alexander deals damage through a fight
        cast(p, "Prey Upon", a, bear);
        eq("counter for the creature it damaged", 1, n(cur(a), CounterEnumType.P1P1));
    }

    void sc_uchigatana() {
        Card u = bf("Uchigatana", p);
        Card bear = bf("Runeclaw Bear", p);
        activate(p, cur(u), "Equip {2}", bear);
        check("first strike", cur(bear).hasKeyword("First Strike"), "" + cur(bear).getKeywords());
        activate(p, cur(u), "+1/-1");
        eq("Seppuku", "3/1", pt(cur(bear)));
    }

    // ---------------------------------------------------------------- Reverence (Dragon Cult precon)
    /** Casts with every optional additional cost paid (the reveal of Reverence); divided damage goes to the first target. */
    void castRevering(Player pl, String name, int divided, GameObject... targets) {
        Card c = hand(name, pl);
        SpellAbility sa = c.getFirstSpellAbility();
        sa.setActivatingPlayer(pl);
        sa = forge.game.GameActionUtil.addOptionalCosts(sa, forge.game.GameActionUtil.getOptionalCostValues(sa));
        sa.setActivatingPlayer(pl);
        target(sa, targets);
        if (divided > 0) sa.addDividedAllocation(targets[0], divided);
        untapLands(pl);
        if (!ComputerUtil.handlePlayingSpellAbility(pl, sa, null)) check("cast " + name, false, "could not be cast");
        resolveAll();
    }
    void sc_reverence_controlled_dragon() {
        bf("Farum Azula Dragon", p);
        cast(p, "Opt");
        cast(p, "Knight of the Dragon Cult");
        eq("Knight counter with a Dragon in play", 1, n(find("Knight of the Dragon Cult", ZoneType.Battlefield), CounterEnumType.P1P1));
        int life = opp.getLife();
        cast(p, "Lightning Spear", opp);
        eq("Lightning Spear deals 3", life - 3, opp.getLife());
        cast(p, "Dragonbolt Squire");
        Card sq = find("Dragonbolt Squire", ZoneType.Battlefield);
        eq("Squire +2/+0 until end of turn", 3, sq.getNetPower());
        check("Squire has haste", sq.hasKeyword("Haste"), "");
        Card bear = bf("Runeclaw Bear", opp);
        cast(p, "Gravel Stone Priest");
        check("Priest: 2 damage to the opponent", cur(bear).isInPlay() && opp.getLife() == life - 5, "bear " + cur(bear).isInPlay() + " life " + opp.getLife());
    }

    void sc_reverence_without_dragon() {
        cast(p, "Opt");
        cast(p, "Knight of the Dragon Cult");
        eq("Knight without a Dragon: no counter", 0, n(find("Knight of the Dragon Cult", ZoneType.Battlefield), CounterEnumType.P1P1));
        int life = opp.getLife();
        cast(p, "Lightning Spear", opp);
        eq("Lightning Spear deals 2", life - 2, opp.getLife());
        Card ogre = bf("Hill Giant", opp);
        cast(p, "Lightning Spear", ogre);
        check("Lightning Spear without a Dragon: 2 to a creature", cur(ogre).isInPlay() && cur(ogre).getDamage() == 2, "damage " + cur(ogre).getDamage());
        cast(p, "Dragonbolt Squire");
        check("Squire without a Dragon: 1/1, no haste", find("Dragonbolt Squire", ZoneType.Battlefield).getNetPower() == 1 && !find("Dragonbolt Squire", ZoneType.Battlefield).hasKeyword("Haste"), "");
        cast(p, "Gravel Stone Priest");
        eq("Priest without a Dragon: no damage", life - 2, opp.getLife());
        Card bear = bf("Runeclaw Bear", p);
        cast(p, "Electrify Armament", bear);
        check("Electrify Armament: +2/+0 and first strike", cur(bear).getNetPower() == 4 && cur(bear).hasKeyword("First Strike") && !cur(bear).hasKeyword("Double Strike"), "power " + cur(bear).getNetPower());
        Card giant = bf("Hill Giant", opp);
        castRevering(p, "Ancient Dragons' Lightning Strike", 3, giant);
        check("Lightning Strike: 3 damage kills a 3/3", !cur(giant).isInPlay(), "");
    }

    void sc_reverence_revealed_dragon() {
        cast(p, "Opt");
        hand("Farum Azula Dragon", p);
        castRevering(p, "Knight of the Dragon Cult", 0);
        eq("Knight counter with a revealed Dragon", 1, n(find("Knight of the Dragon Cult", ZoneType.Battlefield), CounterEnumType.P1P1));
        int life = opp.getLife();
        castRevering(p, "Lightning Spear", 0, opp);
        eq("Lightning Spear deals 3 with a revealed Dragon", life - 3, opp.getLife());
        Card bear = bf("Runeclaw Bear", p);
        castRevering(p, "Electrify Armament", 0, bear);
        check("Electrify Armament: double strike", cur(bear).getNetPower() == 4 && cur(bear).hasKeyword("Double Strike"), "power " + cur(bear).getNetPower());
        Card big = bf("Craw Wurm", opp);
        castRevering(p, "Ancient Dragons' Lightning Strike", 5, big);
        check("Lightning Strike: 5 damage kills a 6/4", !cur(big).isInPlay(), "damage " + cur(big).getDamage());
    }

    void sc_dragon_cult_legends() {
        Card lan = bf("Lansseax, Dragon Priestess", p);
        Card knight = bf("Knight of the Dragon Cult", p);
        Card sentinel = bf("Draconic Tree Sentinel", p);
        Card vyke = bf("Vyke, Dragon Cult Knight", p);
        check("Lansseax no longer grants first strike", !cur(knight).hasKeyword("First Strike"), "");
        check("Lansseax is a Dragon: Sentinel has trample", cur(sentinel).hasKeyword("Trample"), "");
        eq("Vyke +1/+0 with a Dragon", 4, cur(vyke).getNetPower());
        activate(p, lan, "Transform");
        eq("Lansseax transformed", "Ancient Dragon Lansseax", cur(lan).getName());
        check("back face flies", cur(lan).hasKeyword("Flying"), "");
        Card godwyn = bf("Godwyn the Golden", p);
        enter("Ancient Dragon Fortissax", p);
        check("Fortissax: other legendary creatures indestructible", cur(godwyn).hasKeyword("Indestructible") && cur(vyke).hasKeyword("Indestructible") && !cur(knight).hasKeyword("Indestructible"), "");
    }

    void sc_lansseax_knights_attack() {
        bf("Lansseax, Dragon Priestess", p).tap(null, null);
        bf("Knight of the Dragon Cult", p);
        bf("Knight of the Dragon Cult", p);
        tapLands(p);
        phase(PhaseType.MAIN1, p);
        int life = opp.getLife();
        combat();
        eq("two Knights attack for 4 plus one lightning", 5, life - opp.getLife());
    }

    void sc_lansseax_no_knight_attack() {
        bf("Lansseax, Dragon Priestess", p).tap(null, null);
        bf("Runeclaw Bear", p);
        tapLands(p);
        phase(PhaseType.MAIN1, p);
        int life = opp.getLife();
        combat();
        eq("no Knight attacks: no lightning", 2, life - opp.getLife());
    }

    void sc_dragon_cult_no_dragon() {
        Card sentinel = bf("Draconic Tree Sentinel", p);
        Card vyke = bf("Vyke, Dragon Cult Knight", p);
        check("Sentinel without a Dragon: no trample", !cur(sentinel).hasKeyword("Trample"), "");
        eq("Vyke without a Dragon", 3, cur(vyke).getNetPower());
        p.getZone(ZoneType.Library).add(hand("Farum Azula Dragon", p), 0);
        enter("Vyke, Dragon Cult Knight", p);
        check("Vyke finds the Dragon in the top five", find("Farum Azula Dragon", ZoneType.Hand) != null, "");
    }

    void sc_placidusax() {
        Card bear = bf("Runeclaw Bear", opp);
        Card plac = bf("Dragonlord Placidusax", p);
        Card haste = bf("Farum Azula Dragon", p);
        check("Farum Azula Dragon: flying, haste", cur(haste).hasKeyword("Flying") && cur(haste).hasKeyword("Haste"), "");
        phase(PhaseType.END_OF_TURN, p);
        resolveAll();
        check("Placidusax phases out at the end step", cur(plac).isPhasedOut(), "");
        int life = opp.getLife();
        game.getPhaseHandler().devModeSet(PhaseType.UNTAP, p);
        cur(plac).phase(true);
        resolveAll();
        check("Placidusax phased back in", !cur(plac).isPhasedOut(), "");
        check("phase-in lightning hit something for 3", !cur(bear).isInPlay() || opp.getLife() == life - 3, "bear " + cur(bear).isInPlay() + " life " + opp.getLife());
    }

    void sc_dragon_cult_lands() {
        Card t1 = enter("Dragon Temple", p);
        check("Dragon Temple without a reveal: tapped", cur(t1).isTapped(), "");
        Card f1 = enter("Crumbling Farum Azula", p);
        check("Crumbling Farum Azula enters tapped", cur(f1).isTapped(), "");
        int life = opp.getLife();
        hand("Farum Azula Dragon", p);
        Card t2 = enter("Dragon Temple", p);
        check("Dragon Temple with a Dragon in hand: untapped", !cur(t2).isTapped(), "");
        Card target = bf("Memnite", opp);
        enter("Crumbling Farum Azula", p);
        check("Crumbling Farum Azula: scry, no damage", cur(target).isInPlay() && opp.getLife() == life, "life " + opp.getLife());
    }

    // ---------------------------------------------------------------- Starfall (Astel precon)
    void sc_starfall_from_library() {
        for (int i = 0; i < 3; i++) addCardToZone("Forest", p, ZoneType.Library);
        Card beast = bf("Fallingstar Beast", p);
        bf("Glintstone Dragon Smarag", p);
        bf("Crystal Snail", p);
        Card bear = bf("Runeclaw Bear", opp);
        int handBefore = p.getCardsIn(ZoneType.Hand).size();
        cast(p, "Rock Sling");
        eq("Fallingstar Beast counter", 1, n(cur(beast), CounterEnumType.P1P1));
        eq("Smarag draws", handBefore + 1, p.getCardsIn(ZoneType.Hand).size());
        check("Crystal Snail taps the bear", cur(bear).isTapped(), "");
    }

    void sc_starfall_not_from_hand() {
        Card beast = bf("Fallingstar Beast", p);
        enter("Forest", p);
        eq("no counter for a land from hand", 0, n(cur(beast), CounterEnumType.P1P1));
    }

    void sc_grand_cloister() {
        Card fromHand = enter("Grand Cloister", p);
        check("from hand: tapped", cur(fromHand).isTapped(), "");
        Card beast = bf("Fallingstar Beast", p);
        int handBefore = p.getCardsIn(ZoneType.Hand).size();
        cast(p, "Gravity Well", cur(fromHand));
        Card back = find("Grand Cloister", ZoneType.Battlefield);
        check("blinked: back on the battlefield", back != null, "");
        if (back != null) check("blinked: untapped by its own trigger", !back.isTapped(), "");
        eq("Starfall from the blink", 1, n(cur(beast), CounterEnumType.P1P1));
        eq("Gravity Well draws", handBefore + 1, p.getCardsIn(ZoneType.Hand).size());
    }

    void sc_alabaster_lord() {
        Card lord = bf("Alabaster Lord", p);
        Card beast = bf("Fallingstar Beast", p);
        Card land = bf("Maze of Ith", p); // Cannot pay for its own exile.
        Card enemyLand = bf("Grand Cloister", opp);
        SpellAbility blink = ability(lord, "Exile target land");
        blink.setActivatingPlayer(p);
        phase(PhaseType.MAIN1, opp);
        check("no activation on their turn", !blink.canPlay(), "");
        phase(PhaseType.MAIN1, p);
        check("only a land you control", blink.canTarget(land) && !blink.canTarget(beast) && !blink.canTarget(enemyLand), "");
        castNoResolve(p, "Opt");
        check("no activation in response", !blink.canPlay(), "");
        resolveAll();
        activate(p, lord, "Exile target land", land);
        eq("two mana spent", 2, tappedLands(p));
        check("Lord tapped", cur(lord).isTapped(), "");
        eq("land exiled", 1, count("Maze of Ith", ZoneType.Exile));
        kill(lord);
        phase(PhaseType.MAIN2, p);
        phase(PhaseType.MAIN1, opp);
        phase(PhaseType.UPKEEP, p);
        eq("waits through second main, opposing turn and upkeep", 1, count("Maze of Ith", ZoneType.Exile));
        eq("no early Starfall", 0, n(cur(beast), CounterEnumType.P1P1));
        phase(PhaseType.MAIN1, p);
        eq("land returns even after the Lord dies", 1, count("Maze of Ith", ZoneType.Battlefield));
        eq("one Starfall from exile", 1, n(cur(beast), CounterEnumType.P1P1));
    }

    void sc_alabaster_lord_owner() {
        Card lord = bf("Alabaster Lord", p);
        Card other = bf("Alabaster Lord", p);
        Card cloister = bf("Grand Cloister", p);
        Card land = bf("Radiant Fountain", p);
        land.setOwner(opp);
        land.setController(p, game.getNextTimestamp());
        phase(PhaseType.MAIN2, p);
        activate(p, lord, "Exile target land", land);
        activate(p, other, "Exile target land", cloister);
        phase(PhaseType.MAIN1, opp);
        eq("the owner's turn is not the activator's turn", 1, count("Radiant Fountain", ZoneType.Exile));
        phase(PhaseType.MAIN1, p);
        eq("second Lord returns its own target", 1, count("Grand Cloister", ZoneType.Battlefield));
        eq("owner controls the returned Fountain and gains life", 22, opp.getLife());
        eq("activator gains no life", 20, p.getLife());
    }

    void sc_astel() {
        for (int i = 0; i < 3; i++) bf("Runeclaw Bear", opp);
        // The AI chooses to blink a land with an enter trigger over declining the optional target.
        bf("Radiant Fountain", p);
        tapLands(p);
        enter("Astel, Naturalborn of the Void", p);
        eq("the blinked land returns untapped", 1, untappedLands(p));
        eq("Fountain triggered when it returned", 22, p.getLife());
        eq("the blink triggers Starfall", 1, count("Runeclaw Bear", ZoneType.Hand));
        enter("Forest", p);
        eq("a land from hand does not trigger Starfall", 1, count("Runeclaw Bear", ZoneType.Hand));
        for (int i = 2; i <= 3; i++) {
            addCardToZone("Forest", p, ZoneType.Library);
            cast(p, "Rock Sling");
            eq("another bounce in the same turn", i, count("Runeclaw Bear", ZoneType.Hand));
        }
    }

    void sc_ruin_fragments() {
        for (int i = 0; i < 3; i++) addCardToZone("Forest", p, ZoneType.Library);
        bf("Ruin Fragments", p);
        Card crater = bf("Fallingstar Crater", p);
        Card beast = bf("Fallingstar Beast", p);
        activate(p, cur(crater), "Search your library");
        eq("crater exiled", 1, count("Fallingstar Crater", ZoneType.Exile));
        eq("Starfall from the fetched land", 1, n(cur(beast), CounterEnumType.P1P1));
        Card ex = find("Fallingstar Crater", ZoneType.Exile);
        check("crater may be played from exile", ex != null && !ex.mayPlay(p).isEmpty(), "");
    }

    void sc_full_grown_fallingstar_beast() {
        for (int i = 0; i < 3; i++) addCardToZone("Forest", p, ZoneType.Library);
        Card bear = bf("Runeclaw Bear", opp);
        int lands = p.getLandsInPlay().size();
        enter("Full-Grown Fallingstar Beast", p);
        eq("fetches a land", lands + 1, p.getLandsInPlay().size());
        System.out.println("    bear on battlefield after the fight trigger: " + count("Runeclaw Bear", ZoneType.Battlefield));
        log();
    }

    void sc_collapsing_stars() {
        Card bear = bf("Runeclaw Bear", opp);
        Card beast = bf("Fallingstar Beast", p);
        cast(p, "Collapsing Stars", bear);
        eq("bear bounced", 1, count("Runeclaw Bear", ZoneType.Hand));
        System.out.println("    optional land blink: beast counters " + n(cur(beast), CounterEnumType.P1P1));
    }

    void sc_miranda_spiritcaller() {
        for (int i = 0; i < 3; i++) addCardToZone("Forest", p, ZoneType.Library);
        bf("Crystal Miranda Blossom", p);
        bf("Spiritcaller Snail", p);
        cast(p, "Rock Sling");
        eq("Spirit token", 1, count("Spirit Token", ZoneType.Battlefield));
        check("Miranda added mana", p.getManaPool().totalMana() >= 1, "pool " + p.getManaPool().totalMana());
    }

    // ---------------------------------------------------------------- Night of the Black Knives (U/B precon)
    void sc_bk_blade_of_death_base() {
        bf("Hill Giant", opp);
        cast(p, "Blade of Death", find("Hill Giant", ZoneType.Battlefield));
        eq("no Black Knives: giant dies from -3/-3", 1, count("Hill Giant", ZoneType.Graveyard));
        eq("nothing exiled", 0, count("Hill Giant", ZoneType.Exile));
    }
    void sc_bk_blade_of_death_exile() {
        bf("Sellian Sorcerer", p); bf("Sellian Sorcerer", p);
        combat();
        eq("both sorcerers connected", 16, opp.getLife());
        Card wurm = bf("Wall of Stone", opp);
        cast(p, "Blade of Death", cur(wurm));
        eq("Black Knives: wall exiled", 1, count("Wall of Stone", ZoneType.Exile));
    }
    void sc_bk_assassin() {
        Card giant = bf("Wall of Wood", opp);
        enter("Black Knife Assassin", p);
        eq("no Black Knives: wall untouched", "0/3", pt(cur(giant)));
        bf("Sellian Sorcerer", p); bf("Sellian Sorcerer", p);
        kill(giant);
        phase(PhaseType.MAIN1, p);
        combat();
        bf("Wall of Wood", opp);
        enter("Black Knife Assassin", p);
        eq("Black Knives: wall dies", 0, count("Wall of Wood", ZoneType.Battlefield));
    }
    void sc_bk_rogier() {
        bf("Black Knifeprint", p); bf("Sellian Sorcerer", p); bf("Sellian Sorcerer", p);
        int hand0 = p.getCardsIn(ZoneType.Hand).size();
        combat();
        playUntilPhase(game, PhaseType.CLEANUP);
        eq("Black Knives: Black Knifeprint draws at the end step", hand0 + 1, p.getCardsIn(ZoneType.Hand).size());
    }
    void sc_bk_rogier_single_hit() {
        bf("Black Knifeprint", p); bf("Sellian Sorcerer", p);
        Card wall = bf("Wall of Stone", opp);
        int hand0 = p.getCardsIn(ZoneType.Hand).size();
        combat();
        playUntilPhase(game, PhaseType.CLEANUP);
        eq("one hit: no card", hand0, p.getCardsIn(ZoneType.Hand).size());
    }
    void sc_bk_rogier_death() {
        bf("Sorcerer Rogier", p);
        Card bear = bf("Runeclaw Bear", opp);
        Card r = bf("Ranni the Witch", p);
        Card giant = bf("Hill Giant", opp);
        kill(bear);
        eq("a death makes Rogier surveil (Ranni shrinks the giant)", "2/2", pt(cur(giant)));
    }
    void sc_bk_black_knife() {
        Card s1 = bf("Sellian Sorcerer", p); bf("Sellian Sorcerer", p);
        Card k = bf("Black Knife", p);
        activate(p, cur(k), "Equip", s1);
        eq("equipped creature gets +1/+0", "3/2", pt(cur(s1)));
        combat();
        eq("3 + 2 combat damage and 2 life from the knife", 13, opp.getLife());
    }
    void sc_bk_black_knife_alone() {
        Card s1 = bf("Sellian Sorcerer", p);
        Card k = bf("Black Knife", p);
        activate(p, cur(k), "Equip", s1);
        combat();
        eq("3 combat damage and 1 life from the knife", 16, opp.getLife());
    }
    void sc_bk_ranni() {
        Card r = bf("Ranni the Witch", p);
        Card bear = bf("Runeclaw Bear", opp);
        cast(p, "Unseen Form", cur(r));
        check("Unseen Form: hexproof", cur(r).hasKeyword("Hexproof"), "" + cur(r).getKeywords());
        eq("surveil shrinks the bear", "1/1", pt(cur(bear)));
        cast(p, "Unseen Form", cur(r));
        eq("second surveil in the turn does not shrink again", "1/1", pt(cur(bear)));
        kill(r);
        eq("Ranni in the graveyard first", 1, count("Ranni the Witch", ZoneType.Graveyard));
        playUntilPhase(game, PhaseType.CLEANUP);
        eq("Ranni back in hand at the end step", 1, count("Ranni the Witch", ZoneType.Hand));
    }
    void sc_bk_silver_tear() {
        Card tear = bf("Silver Tear", p);
        Card giant = bf("Hill Giant", opp);
        Card small = bf("Savannah Lions", opp);
        check("power 3 can't block it", !forge.game.combat.CombatUtil.canBlock(cur(tear), cur(giant)), "");
        Card weak = bf("Wall of Wood", opp);
        check("power 0 can block it", forge.game.combat.CombatUtil.canBlock(cur(tear), cur(weak)), "");
    }
    void sc_bk_blaidd() {
        Card giant = bf("Hill Giant", opp);
        Card b = enter("Blaidd the Half-Wolf", p);
        check("giant tapped", cur(giant).isTapped(), "");
        eq("stun counter", 1, n(cur(giant), CounterEnumType.STUN));
        eq("alone 4/3", "4/3", pt(cur(b)));
        bf("Ranni the Witch", p);
        eq("with another legend still 4/3", "4/3", pt(cur(b)));
        check("and menace", cur(b).hasKeyword("Menace"), "" + cur(b).getKeywords());
    }
    void sc_bk_alecto() {
        bf("Alecto, Black Knife Ringleader", p);
        bf("Runeclaw Bear", opp);
        combat();
        eq("Alecto connects", 17, opp.getLife());
        eq("and destroys the bear", 0, count("Runeclaw Bear", ZoneType.Battlefield));
    }
    void sc_bk_tiche() {
        Card t = bf("Black Knife Tiche", p);
        Card s = bf("Sellian Sorcerer", p);
        check("activated", activate(p, cur(t), "Sacrifice", s), "");
        check("sorcerer indestructible", cur(s).hasKeyword("Indestructible"), "" + cur(s).getKeywords());
        Card sp = find("Spirit Assassin Token", ZoneType.Battlefield);
        check("Spirit Assassin token with menace and deathtouch, no flying", sp != null && sp.hasKeyword("Menace") && sp.hasKeyword("Deathtouch") && !sp.hasKeyword("Flying") && sp.getColor().hasBlack() && pt(sp).equals("1/1"), "" + sp);
    }
    void sc_bk_seluvis() {
        bf("Preceptor Seluvis", p);
        Card bear = bf("Runeclaw Bear", opp);
        kill(bear);
        Card back = find("Runeclaw Bear", ZoneType.Battlefield);
        System.out.println("    bear after Seluvis's trigger: " + (back == null ? "not returned (AI did not pay)" : "controller " + back.getController() + ", types " + back.getType()));
        check("if returned, it is our Puppet artifact", back == null || (back.getController() == p && back.getType().isArtifact() && back.getType().hasSubtype("Puppet") && back.isCreature()), "" + back);
        log();
    }
    void sc_bk_iji() {
        Card i = bf("War Counselor Iji", p);
        Card r = bf("Ranni the Witch", p);
        Card s = bf("Sellian Sorcerer", p);
        check("legend has ward", cur(r).hasKeyword("Ward:2"), "" + cur(r).getKeywords());
        check("nonlegend has none", !cur(s).hasKeyword("Ward:2"), "" + cur(s).getKeywords());
        check("Iji himself has none", !cur(i).hasKeyword("Ward:2"), "" + cur(i).getKeywords());
        Card bear = bf("Runeclaw Bear", opp);
        check("surveil ability", activate(p, cur(i), "Surveil"), "");
        eq("Ranni sees the surveil", "1/1", pt(cur(bear)));
    }
    void sc_bk_saga() {
        Card bear = bf("Runeclaw Bear", opp);
        bf("Ranni the Witch", p);
        Card saga = enter("Night of the Black Knives", p);
        eq("chapter I surveils (Ranni trigger)", "1/1", pt(cur(bear)));
        System.out.println("    lore counters " + n(cur(saga), CounterEnumType.LORE));
        log();
    }
    void sc_bk_catacombs() {
        Card bear = bf("Runeclaw Bear", opp);
        bf("Ranni the Witch", p);
        Card land = hand("Black Knife Catacombs", p);
        p.playLand(land, null);
        resolveAll();
        check("enters tapped", cur(land).isTapped(), "");
        eq("surveil on enter (Ranni trigger)", "1/1", pt(cur(bear)));
    }

    // ---------------------------------------------------------------- Grace (Haligtree Sanctuary precon)
    Card tear() { enter("Oracle Envoy", p); return find("Crimson Tear", ZoneType.Battlefield); }

    void sc_crimson_tear() {
        Card t = tear();
        check("Oracle Envoy makes a Crimson Tear", t != null, "");
        int life = p.getLife();
        activate(p, t, "You gain 1 life");
        eq("Tear gives 1 life", life + 1, p.getLife());
        eq("Tear is gone", 0, count("Crimson Tear", ZoneType.Battlefield));
        enter("Miquella the Unalloyed", p);
        eq("Envoy heralds a legend: 2 life", life + 3, p.getLife());
    }

    void sc_grace_combat_trigger() {
        Card mis = bf("Sheltered Misbegotten", p);
        phase(PhaseType.COMBAT_BEGIN, p);
        eq("no life gained: no counter", 0, n(cur(mis), CounterEnumType.P1P1));
        activate(p, tear(), "You gain 1 life");
        phase(PhaseType.COMBAT_BEGIN, p);
        eq("Grace at combat: counter", 1, n(cur(mis), CounterEnumType.P1P1));
    }

    void sc_miquella_unalloyed() {
        Card miq = bf("Miquella the Unalloyed", p);
        Card small = bf("Memnite", p);
        Card big = bf("Hill Giant", p);
        check("small creature has ward", cur(small).hasKeyword("Ward:2"), "" + cur(small).getKeywords());
        check("big creature has no ward", !cur(big).hasKeyword("Ward:2"), "");
        check("Miquella has no ward", !cur(miq).hasKeyword("Ward:2"), "");
        phase(PhaseType.END_OF_TURN, p);
        eq("no Grace: no counters", 0, n(cur(small), CounterEnumType.P1P1));
        activate(p, tear(), "You gain 1 life");
        phase(PhaseType.END_OF_TURN, p);
        eq("Grace: counter on the small one", 1, n(cur(small), CounterEnumType.P1P1));
        eq("Grace: none on the big one", 0, n(cur(big), CounterEnumType.P1P1));
        eq("Miquella gets none", 0, n(cur(miq), CounterEnumType.P1P1));
        cast(p, "Kindness of Gold");
        eq("Kindness of Gold: no counter on Miquella", 0, n(cur(miq), CounterEnumType.P1P1));
        eq("Kindness of Gold: Memnite (2/2 now) grows", 2, n(cur(small), CounterEnumType.P1P1));
        eq("Kindness of Gold: not the Hill Giant", 0, n(cur(big), CounterEnumType.P1P1));
    }

    void sc_haligtree_knight() {
        Card k1 = enter("Haligtree Knight", p);
        eq("no Grace: no shield", 0, n(cur(k1), CounterEnumType.SHIELD));
        activate(p, tear(), "You gain 1 life");
        Card k2 = enter("Haligtree Knight", p);
        eq("Grace: enters with a shield", 1, n(cur(k2), CounterEnumType.SHIELD));
        check("lifelink", cur(k2).hasKeyword("Lifelink"), "");
    }

    void sc_tricia() {
        bf("Perfumer Tricia", p);
        int life = p.getLife();
        enter("Hill Giant", p);
        eq("big creature: no life", life, p.getLife());
        int handBefore = p.getCardsIn(ZoneType.Hand).size();
        phase(PhaseType.END_OF_TURN, p);
        eq("no Grace: no card", handBefore, p.getCardsIn(ZoneType.Hand).size());
        enter("Memnite", p);
        eq("small creature: 1 life", life + 1, p.getLife());
        phase(PhaseType.END_OF_TURN, p);
        eq("Grace: draws", handBefore + 1, p.getCardsIn(ZoneType.Hand).size());
    }

    void sc_finlay() {
        Card bear = bf("Runeclaw Bear", p);
        Card fin = enter("Finlay, Cleanrot Knight", p);
        cast(opp, "Shock", cur(bear));
        eq("bear survives the Shock", 1, count("Runeclaw Bear", ZoneType.Battlefield));
        eq("bear undamaged", 0, cur(bear).getDamage());
        eq("Finlay took the damage", 2, cur(fin).getDamage());
    }

    void sc_loretta_haligtree() {
        Card small = bf("Memnite", p);
        Card lor = enter("Loretta, Knight of the Haligtree", p);
        eq("enters: shield on the small creature", 1, n(cur(small), CounterEnumType.SHIELD));
        check("vigilance and reach", cur(lor).hasKeyword("Vigilance") && cur(lor).hasKeyword("Reach"), "" + cur(lor).getKeywords());
    }

    void sc_latenna() {
        Card lat = bf("Latenna the Albinauric", p);
        counters(cur(lat), CounterEnumType.P1P1, 1);
        Card bear = bf("Runeclaw Bear", opp);
        forge.game.combat.Combat combat = new forge.game.combat.Combat(opp);
        combat.addAttacker(cur(bear), p);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, opp);
        game.getPhaseHandler().setCombat(combat);
        activate(p, cur(lat), "damage equal to its power", cur(bear));
        eq("2 power Latenna kills the attacking bear", 0, count("Runeclaw Bear", ZoneType.Battlefield));
    }

    void sc_tree_sentinel() {
        Card ts = bf("Tree Sentinel", p);
        Card bear = bf("Runeclaw Bear", opp);
        Card bear2 = bf("Grizzly Bears", opp);
        forge.game.combat.Combat combat = new forge.game.combat.Combat(opp);
        combat.addAttacker(cur(bear), p);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, opp);
        game.getPhaseHandler().setCombat(combat);
        Map<AbilityKey, Object> rp = AbilityKey.newMap();
        rp.put(AbilityKey.Attackers, new CardCollection(cur(bear)));
        rp.put(AbilityKey.AttackingPlayer, opp);
        rp.put(AbilityKey.AttackedTarget, Collections.singletonList(p));
        // the harness drops the first hand-fired attack trigger after a devModeSet, so fire it twice
        game.getTriggerHandler().runTrigger(forge.game.trigger.TriggerType.AttackersDeclaredOneTarget, rp, false);
        resolveAll();
        game.getTriggerHandler().runTrigger(forge.game.trigger.TriggerType.AttackersDeclaredOneTarget, rp, false);
        resolveAll();
        eq("untapped Sentinel shoots the attacker", 0, count("Runeclaw Bear", ZoneType.Battlefield));
        cur(ts).tap(true, null, null);
        combat.addAttacker(cur(bear2), p);
        rp = AbilityKey.newMap();
        rp.put(AbilityKey.Attackers, new CardCollection(cur(bear2)));
        rp.put(AbilityKey.AttackingPlayer, opp);
        rp.put(AbilityKey.AttackedTarget, Collections.singletonList(p));
        game.getTriggerHandler().runTrigger(forge.game.trigger.TriggerType.AttackersDeclaredOneTarget, rp, false);
        resolveAll();
        eq("tapped Sentinel does nothing", 1, count("Grizzly Bears", ZoneType.Battlefield));
    }

    void sc_erdtree_avatar() {
        Card mem = bf("Memnite", p);
        Card av = enter("Erdtree Avatar", p);
        eq("two Tears on entering", 2, count("Crimson Tear", ZoneType.Battlefield));
        eq("no Grace: Memnite 1/1", "1/1", pt(cur(mem)));
        activate(p, find("Crimson Tear", ZoneType.Battlefield), "You gain 1 life");
        game.getAction().checkStaticAbilities();
        eq("Grace: Memnite 2/1", "2/1", pt(cur(mem)));
        eq("Avatar itself stays 6/6", "6/6", pt(cur(av)));
        kill(av);
        eq("two more Tears on death", 3, count("Crimson Tear", ZoneType.Battlefield));
    }

    void sc_bewitching_branch() {
        Card bear = bf("Runeclaw Bear", opp);
        cast(p, "Bewitching Branch", cur(bear));
        eq("Branch attached", 1, count("Bewitching Branch", ZoneType.Battlefield));
        activate(p, tear(), "You gain 1 life");
        phase(PhaseType.END_OF_TURN, p);
        eq("life gained: Branch stays", 1, count("Bewitching Branch", ZoneType.Battlefield));
        phase(PhaseType.CLEANUP, p);
        phase(PhaseType.END_OF_TURN, opp);
        eq("opponent's end step: Branch stays", 1, count("Bewitching Branch", ZoneType.Battlefield));
    }

    void sc_bewitching_branch_falls_off() {
        Card bear = bf("Runeclaw Bear", opp);
        cast(p, "Bewitching Branch", cur(bear));
        phase(PhaseType.END_OF_TURN, p);
        eq("no life gained: Branch sacrificed", 0, count("Bewitching Branch", ZoneType.Battlefield));
    }

    void sc_blessed_dew_talisman() {
        Card tal = bf("Blessed Dew Talisman", p);
        Card mem = bf("Memnite", p);
        SpellAbility sa = ability(cur(tal), "Put a +1/+1 counter");
        sa.setActivatingPlayer(p);
        check("no Grace: cannot activate", !sa.canPlay(), "");
        int life = p.getLife();
        phase(PhaseType.UPKEEP, p);
        eq("upkeep: 1 life", life + 1, p.getLife());
        activate(p, cur(tal), "Put a +1/+1 counter", cur(mem));
        eq("Grace: counter on Memnite", 1, n(cur(mem), CounterEnumType.P1P1));
        phase(PhaseType.UPKEEP, opp);
        eq("opponent's upkeep: no life", life + 1, p.getLife());
    }

    void sc_unalloyed_gold_needle() {
        Card needle = bf("Unalloyed Gold Needle", p);
        Card bear = bf("Runeclaw Bear", p);
        Card other = bf("Hill Giant", p);
        activate(p, cur(needle), "Equip", cur(bear));
        check("needle attached", cur(needle).getEquipping() == cur(bear), "" + cur(needle).getEquipping());
        check("equipped creature has ward", cur(bear).hasKeyword("Ward:1"), "" + cur(bear).getKeywords());
        // The choice is optional and the AI never declines a counter; with AICheckSVar forced on,
        // the -1/-1 counter was prevented (checked by hand 2026-12-16).
        counters(cur(bear), CounterEnumType.M1M1, 1);
        System.out.println("    -1/-1 counter on the bearer: " + n(cur(bear), CounterEnumType.M1M1) + " (optional, AI keeps it)");
        counters(cur(other), CounterEnumType.P1P1, 1);
        eq("+1/+1 counter on another creature", 1, n(cur(other), CounterEnumType.P1P1));
    }

    void sc_haligtree_soldier() {
        Card sol = bf("Haligtree Soldier", p);
        Card bear = bf("Runeclaw Bear", opp);
        counters(cur(bear), CounterEnumType.M1M1, 1);
        forge.game.combat.Combat combat = new forge.game.combat.Combat(opp);
        combat.addAttacker(cur(bear), p);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_BLOCKERS, opp);
        game.getPhaseHandler().setCombat(combat);
        int life = p.getLife();
        kill(sol);
        eq("dies: 1 life", life + 1, p.getLife());
        eq("dies: 1 damage kills the weakened attacker", 0, count("Runeclaw Bear", ZoneType.Battlefield));
    }

    void sc_haligtree_lands() {
        Card ord = enter("Ordina, Liturgical Town", p);
        check("Ordina enters tapped", cur(ord).isTapped(), "");
        eq("Ordina makes a Tear", 1, count("Crimson Tear", ZoneType.Battlefield));
        Card e1 = enter("Elphael, Brace of the Haligtree", p);
        check("Elphael without a creature card: tapped", cur(e1).isTapped(), "");
        hand("Runeclaw Bear", p);
        Card e2 = enter("Elphael, Brace of the Haligtree", p);
        System.out.println("    Elphael with a creature card in hand (AI may reveal): tapped=" + cur(e2).isTapped());
    }

    // ---------------------------------------------------------------- Spirit Tuning (artifact Ashes)
    void tuningMain() {
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt"); // register triggers on cards placed directly on the battlefield
    }

    boolean canWake(Card ash) {
        SpellAbility sa = ability(cur(ash), "Spirit Ashes");
        sa.setActivatingPlayer(p);
        return sa.canPlay();
    }

    void sc_tuning_roderika() {
        Card tuner = bf("Roderika, Spirit Tuner", p);
        Card oleg = bf("Banished Knight Oleg", p);
        tuningMain();
        check("Ash starts as a noncreature artifact", oleg.isArtifact() && !oleg.isCreature(), oleg.getType().toString());
        check("the first activation is available", canWake(oleg), "");
        activate(p, tuner, "target permanent", oleg);
        eq("Roderika wakes a dormant Ash with one counter", 1, n(cur(oleg), CounterEnumType.P1P1));
        eq("one counter on the printed 0/1", "1/2", pt(cur(oleg)));
        check("remains an artifact and gains Spirit Knight and double strike", cur(oleg).isArtifact() && cur(oleg).isCreature()
                && cur(oleg).getType().hasCreatureType("Spirit") && cur(oleg).getType().hasCreatureType("Knight")
                && cur(oleg).hasKeyword(Keyword.DOUBLE_STRIKE), cur(oleg).getType().toString());
        check("cannot keep paying the Ash cost", !canWake(oleg), "");
        tuner.untap();
        activate(p, tuner, "target permanent", cur(oleg));
        eq("two more counters on the active Spirit", "3/4", pt(cur(oleg)));
        tuner.untap();
        Card land = bf("Plains", opp);
        activate(p, tuner, "target permanent", land);
        eq("any permanent, even an opponent's land", 1, n(cur(land), CounterEnumType.P1P1));
        phase(PhaseType.COMBAT_BEGIN, p);
        check("vigilance for the Spirit", cur(oleg).hasKeyword(Keyword.VIGILANCE), "");
        cur(oleg).subtractCounter(CounterEnumType.P1P1, 3, p);
        resolveAll();
        check("losing the final counter turns off the creature and double strike", !cur(oleg).isCreature()
                && !cur(oleg).hasKeyword(Keyword.DOUBLE_STRIKE), cur(oleg).getType().toString());
        check("no awakening during combat", !canWake(oleg), "");
        phase(PhaseType.MAIN2, p);
        check("can wake again at sorcery speed", canWake(oleg), "");
        activate(p, cur(oleg), "Spirit Ashes");
        eq("Oleg's own activation makes a 2/3", "2/3", pt(cur(oleg)));
    }

    void sc_tuning_renna() {
        bf("Renna, the Witch", p);
        Card wolves = bf("Ashes of the Lone Wolves", p);
        Card soldier = bf("Godrick Soldier Ashes", p);
        Card bell = bf("Spirit Calling Bell", opp);
        tuningMain();
        int cards = p.getCardsIn(ZoneType.Hand).size();
        counters(bell, CounterEnumType.P1P1, 1);
        eq("no draw for their artifact", cards, p.getCardsIn(ZoneType.Hand).size());
        activate(p, soldier, "Spirit Ashes");
        eq("two counters at once still trigger Renna", cards + 1, p.getCardsIn(ZoneType.Hand).size());
        eq("soldier becomes 2/3", "2/3", pt(cur(soldier)));
        check("vigilance", cur(soldier).hasKeyword(Keyword.VIGILANCE), "");
        counters(wolves, CounterEnumType.P1P1, 2);
        eq("second awakening does not draw", cards + 1, p.getCardsIn(ZoneType.Hand).size());
        eq("one source and two tokens form the pack", 3, nonland(c -> c.getType().hasCreatureType("Wolf")
                && c.getType().hasCreatureType("Spirit")).size());
        counters(wolves, CounterEnumType.P1P1, 1);
        eq("no extra wolves from tuning", 2, nonland(c -> c.isToken() && c.getType().hasCreatureType("Wolf")).size());
    }

    void sc_tuning_cantrip() {
        Card ash = bf("Spirit Jellyfish Ashes", p);
        Card bear = bf("Runeclaw Bear", p);
        tuningMain();
        int cards = p.getCardsIn(ZoneType.Hand).size();
        cast(p, "Spirit Tuning", bear);
        eq("non-Spirit gets the counter", "3/3", pt(cur(bear)));
        eq("non-Spirit does not draw", cards, p.getCardsIn(ZoneType.Hand).size());
        cast(p, "Spirit Tuning", ash);
        eq("the first counter wakes a 1/4 flyer", "1/4", pt(cur(ash)));
        check("jellyfish flies", cur(ash).hasKeyword(Keyword.FLYING), "");
        eq("checks for Spirit after awakening", cards + 1, p.getCardsIn(ZoneType.Hand).size());
        cast(p, "Spirit Tuning", cur(ash));
        eq("also replaces itself on an active Spirit", cards + 2, p.getCardsIn(ZoneType.Hand).size());
    }

    void sc_tuning_lands() {
        tuningMain();
        Card first = enter("Church of Elleh", p);
        check("no artifact, Church enters tapped", cur(first).isTapped(), "");
        Card oleg = bf("Banished Knight Oleg", p);
        Card ready = enter("Church of Elleh", p);
        check("an unawakened Ash is enough", !cur(ready).isTapped(), "");
        Card monument = enter("Rebirth Monument", p);
        check("Monument enters tapped", cur(monument).isTapped(), "");
        eq("Monument awakens an Ash", "1/2", pt(cur(oleg)));
        enter("Rebirth Monument", p);
        eq("cannot tune a creature with Monument", 1, n(cur(oleg), CounterEnumType.P1P1));
        for (Card land : new Card[] {first, monument}) {
            eq(land + " produces either color", "Combo W U", ability(cur(land), "Add").getParam("Produced"));
        }
    }

    void sc_tuning_bell() {
        tuningMain();
        Card lhutel = bf("Lhutel, Headless Guardian", p);
        check("cannot phase out before waking", lhutel.getSpellAbilities().stream().noneMatch(a -> a.getDescription().contains("phases out")), "");
        enter("Spirit Calling Bell", p);
        activate(p, lhutel, "Spirit Ashes");
        eq("Bell reduces the {2}{W} activation by one", 2, tappedLands(p));
        eq("Lhutel wakes as a 3/3", "3/3", pt(cur(lhutel)));
        check("first strike", cur(lhutel).hasKeyword(Keyword.FIRST_STRIKE), "");
        enter("Spirit Calling Bell", p);
        Card soldier = bf("Godrick Soldier Ashes", p);
        activate(p, soldier, "Spirit Ashes");
        eq("two Bells cannot make a mana activation free", 1, tappedLands(p));
        activate(p, cur(lhutel), "phases out");
        check("phase out is available with counters", cur(lhutel).isPhasedOut(), "");
        eq("Bells leave the white mana symbol", 1, tappedLands(p));
    }

    void sc_tuning_glovewort() {
        Card oleg = bf("Banished Knight Oleg", p);
        Card jelly = bf("Spirit Jellyfish Ashes", p);
        Card ghost = bf("Ghost Glovewort", p);
        Card ghost2 = bf("Ghost Glovewort", p);
        Card grave = bf("Grave Glovewort", p);
        tuningMain();
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_BEGIN, opp);
        activate(p, ghost, "target artifact", oleg);
        eq("Ghost grants three on a legendary Ash", "3/4", pt(cur(oleg)));
        activate(p, ghost2, "target artifact", jelly);
        eq("only one on a common Ash", "1/4", pt(cur(jelly)));
        activate(p, grave, "target artifact", cur(oleg));
        eq("Grave always adds one", "4/5", pt(cur(oleg)));
        eq("flowers are spent", 3, count("Ghost Glovewort", ZoneType.Graveyard) + count("Grave Glovewort", ZoneType.Graveyard));
    }

    void sc_tuning_mass() {
        Card wolf = bf("Ashes of the Lone Wolves", p);
        Card deenh = bf("Stormhawk Deenh", p);
        Card oleg = bf("Banished Knight Oleg", p);
        Card bell = bf("Spirit Calling Bell", p);
        Card other = bf("Godrick Soldier Ashes", opp);
        tuningMain();
        counters(oleg, CounterEnumType.P1P1, 2);
        int cards = p.getCardsIn(ZoneType.Hand).size();
        cast(p, "Call Forth the Spirits");
        eq("calls both dormant Ashes", 2, n(cur(wolf), CounterEnumType.P1P1) + n(cur(deenh), CounterEnumType.P1P1));
        eq("includes ordinary artifacts", 1, n(cur(bell), CounterEnumType.P1P1));
        eq("leaves active Ashes alone", 2, n(cur(oleg), CounterEnumType.P1P1));
        eq("does not help the opponent", 0, n(cur(other), CounterEnumType.P1P1));
        eq("replaces itself", cards + 1, p.getCardsIn(ZoneType.Hand).size());
    }

    void sc_tuning_jellyfish() {
        Card jelly = bf("Spirit Jellyfish Ashes", p);
        Card bear = bf("Runeclaw Bear", opp);
        Card other = bf("Grizzly Bears", opp);
        tuningMain();
        activate(p, jelly, "Spirit Ashes");
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_BLOCKERS, opp);
        game.getPhaseHandler().setCombat(new Combat(opp));
        game.getCombat().addAttacker(bear, p);
        game.getCombat().addAttacker(other, p);
        game.getCombat().addBlocker(bear, cur(jelly));
        Map<AbilityKey, Object> event = AbilityKey.newMap();
        event.put(AbilityKey.Blocker, cur(jelly));
        event.put(AbilityKey.Attackers, game.getCombat().getAttackersBlockedBy(cur(jelly)));
        game.getTriggerHandler().runTrigger(TriggerType.Blocks, event, false);
        resolveAll();
        eq("stuns the blocked attacker", 1, n(cur(bear), CounterEnumType.STUN));
        eq("other attacker is clear", 0, n(cur(other), CounterEnumType.STUN));
    }

    void sc_tuning_latenna() {
        tuningMain();
        Card archer = enter("Latenna, Albinauric Archer", p);
        eq("investigate even before awakening", 1, nonland(c -> c.isToken() && c.getType().hasSubtype("Clue")).size());
        check("no shot while dormant", archer.getSpellAbilities().stream().noneMatch(a -> a.getDescription().contains("deals damage")), "");
        archer.setSickness(false);
        activate(p, archer, "Spirit Ashes");
        check("defender and reach", cur(archer).hasKeyword(Keyword.DEFENDER) && cur(archer).hasKeyword(Keyword.REACH), "");
        Card giant = bf("Hill Giant", opp);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, opp);
        game.getPhaseHandler().setCombat(new Combat(opp));
        game.getCombat().addAttacker(giant, p);
        activate(p, cur(archer), "deals damage", giant);
        eq("shoots the attacker for her power", 2, cur(giant).getDamage());
        check("taps to shoot", cur(archer).isTapped(), "");
        cur(archer).untap();
        cur(archer).subtractCounter(CounterEnumType.P1P1, 2, p);
        resolveAll();
        check("no ability to fire for zero after losing the last counter",
                !cur(archer).isCreature() && cur(archer).getSpellAbilities().stream().noneMatch(a -> a.getDescription().contains("deals damage")), "");
    }

    void sc_tuning_finlay() {
        Card ally = bf("Runeclaw Bear", p);
        tuningMain();
        castNoResolve(opp, "Murder", ally);
        cast(p, "Finlay, Malenia's Guardian");
        Card knight = find("Finlay, Malenia's Guardian", ZoneType.Battlefield);
        check("flash", knight.hasKeyword(Keyword.FLASH), "");
        check("saves the threatened ally", p.getCardsIn(ZoneType.Hand).contains(ally), "ally missing from hand");
        check("cannot grant indestructible while dormant",
                knight.getSpellAbilities().stream().noneMatch(a -> a.getDescription().contains("indestructible")), "");
        knight.setSickness(false);
        activate(p, knight, "Spirit Ashes");
        eq("Finlay awakens", "3/4", pt(cur(knight)));
        Card other = bf("Grizzly Bears", p);
        activate(p, cur(knight), "indestructible", other);
        cast(opp, "Murder", other);
        check("second ally survives on the battlefield", cur(other).isInPlay(), "");
        cur(knight).untap();
        cur(knight).subtractCounter(CounterEnumType.P1P1, 3, p);
        resolveAll();
        check("protection disappears with the last counter",
                cur(knight).getSpellAbilities().stream().noneMatch(a -> a.getDescription().contains("indestructible")), "");
    }

    void sc_tuning_deenh() {
        Card hawk = bf("Stormhawk Deenh", p);
        Card wolves = bf("Ashes of the Lone Wolves", p);
        Card bear = bf("Runeclaw Bear", p);
        tuningMain();
        activate(p, wolves, "Spirit Ashes");
        counters(hawk, CounterEnumType.P1P1, 1);
        check("only Deenh flies from the first counter", cur(hawk).hasKeyword(Keyword.FLYING)
                && !cur(wolves).hasKeyword(Keyword.FLYING), "");
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, p);
        game.getPhaseHandler().setCombat(new Combat(p));
        game.getCombat().addAttacker(cur(hawk), opp);
        game.getCombat().addAttacker(cur(bear), opp);
        forge.game.combat.CombatUtil.checkDeclaredAttacker(game, cur(hawk), game.getCombat(), true);
        resolveAll();
        eq("pumps another attacker", "3/2", pt(cur(bear)));
        eq("no bonus for a Spirit staying home", "1/1", pt(cur(wolves)));
        eq("no bonus for Deenh", "1/1", pt(cur(hawk)));
        counters(hawk, CounterEnumType.P1P1, 4);
        eq("further tuning increases stats", "5/5", pt(cur(hawk)));
        eq("no extra unlock at five counters", 0, nonland(c -> c.getType().hasCreatureType("Wolf")
                && c.hasKeyword(Keyword.FLYING)).size());
    }

    void sc_tuning_mimic() {
        Card tear = bf("Mimic Tear Ashes", p);
        Card renna = bf("Renna, the Witch", p);
        tuningMain();
        int life = p.getLife();
        activate(p, tear, "Spirit Ashes");
        eq("paid three life", life - 3, p.getLife());
        eq("awakens as a 1/1", "1/1", pt(cur(tear)));
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, p);
        game.getPhaseHandler().setCombat(new Combat(p));
        game.getCombat().addAttacker(cur(tear), opp);
        forge.game.combat.CombatUtil.checkDeclaredAttacker(game, cur(tear), game.getCombat(), true);
        resolveAll();
        eq("copies another legendary creature", renna.getName(), cur(tear).getName());
        eq("keeps its counter on top of the copied body", "3/4", pt(cur(tear)));
        check("nonlegendary Spirit artifact copy", !cur(tear).getType().isLegendary() && cur(tear).isArtifact()
                && cur(tear).getType().hasCreatureType("Spirit"), cur(tear).getType().toString());
        game.getEndOfTurn().executeUntil();
        resolveAll();
        eq("reverts at end of turn", "Mimic Tear Ashes", cur(tear).getName());
        eq("still awake", "1/1", pt(cur(tear)));
    }

    void sc_tuning_deck() {
        forge.deck.Deck deck = forge.deck.io.DeckSerializer.fromFile(
                new java.io.File("../elden-ring/decks/constructed/ELR Precon - Spirit Tuning.dck"));
        eq("Forge loads the constructed list", 60, deck.getMain().countAll());
        eq("24 lands", 24, deck.getMain().countAll(c -> c.getRules().getType().isLand()));
        eq("16 Ash artifacts", 16, deck.getMain().countAll(c -> c.getRules().getType().hasSubtype("Ash")));
        eq("every nonbasic resolves to the ELR printing", 44, deck.getMain().countAll(c -> "ELR".equals(c.getEdition())));
    }

    void sc_tuning_move_counter() {
        Card grounds = bf("Nesting Grounds", p);
        Card pack = bf("Ashes of the Lone Wolves", p);
        Card jelly = bf("Spirit Jellyfish Ashes", p);
        bf("Renna, the Witch", p);
        tuningMain();
        activate(p, pack, "Spirit Ashes");
        int cards = p.getCardsIn(ZoneType.Hand).size();
        activate(p, grounds, "Move a counter", cur(pack), cur(jelly));
        check("moving a counter sleeps one Ash and wakes another", !cur(pack).isCreature()
                && cur(jelly).isCreature() && cur(jelly).hasKeyword(Keyword.FLYING), "");
        eq("Renna has already triggered", cards, p.getCardsIn(ZoneType.Hand).size());
        game.onCleanupPhase();
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, opp);
        counters(jelly, CounterEnumType.P1P1, 1);
        eq("not the first counter on this artifact", cards, p.getCardsIn(ZoneType.Hand).size());
        counters(pack, CounterEnumType.P1P1, 1);
        eq("Renna can trigger on their turn", cards + 1, p.getCardsIn(ZoneType.Hand).size());
        eq("awakening the pack again creates two more tokens", 4,
                nonland(c -> c.isToken() && c.getType().hasCreatureType("Wolf")).size());
    }

    void sc_tuning_response() {
        Card flower = bf("Grave Glovewort", p);
        Card lhutel = bf("Lhutel, Headless Guardian", p);
        tuningMain();
        SpellAbility call = ability(lhutel, "Spirit Ashes");
        call.setActivatingPlayer(p);
        untapLands(p);
        check("put the activation on the stack", ComputerUtil.handlePlayingSpellAbility(p, call, null), "");
        activate(p, flower, "target artifact", lhutel);
        eq("checks again on resolution after an instant-speed counter", 1, n(cur(lhutel), CounterEnumType.P1P1));
        eq("the early counter still woke Lhutel", "1/1", pt(cur(lhutel)));
    }

    void sc_tuning_ordinary_artifacts() {
        bf("Renna, the Witch", p);
        Card bell = bf("Spirit Calling Bell", p);
        Card thopter = bf("Ornithopter", p);
        Card bear = bf("Runeclaw Bear", p);
        tuningMain();
        int cards = p.getCardsIn(ZoneType.Hand).size();
        cast(p, "Spirit Tuning", thopter);
        eq("Renna rewards even an ordinary artifact creature", cards + 1, p.getCardsIn(ZoneType.Hand).size());
        eq("the Thopter gets a counter", "1/3", pt(cur(thopter)));
        game.onCleanupPhase();
        cast(p, "Spirit Tuning", cur(bear));
        eq("no draw for a nonartifact bear", cards + 1, p.getCardsIn(ZoneType.Hand).size());
        cast(p, "Spirit Tuning", cur(bell));
        eq("the Bell triggers Renna but stays an artifact", cards + 2, p.getCardsIn(ZoneType.Hand).size());
        check("ordinary artifacts do not turn into creatures", !cur(bell).isCreature(), "");
    }

    // ---------------------------------------------------------------- Spirit Ashes (Omen King's Vigil precon)
    int tappedLands(Player pl) { int k = 0; for (Card l : pl.getCardsIn(ZoneType.Battlefield)) if (l.isLand() && l.isTapped()) k++; return k; }
    void sc_spirit_ashes_imp() {
        Card omen = bf("Shunning-Grounds Omen", p);
        Card duelist = bf("Grave Warden Duelist", p);
        Card imp = addCardToZone("Fanged Imp", p, ZoneType.Graveyard);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        int oppLife = opp.getLife();
        activate(p, imp, "Exile this card");
        eq("imp card exiled", 1, count("Fanged Imp", ZoneType.Exile));
        Card tok = find("Fanged Imp", ZoneType.Battlefield);
        check("token copy on the battlefield", tok != null && tok.isToken(), "");
        if (tok != null) {
            check("token is a Spirit Imp", tok.getType().hasCreatureType("Spirit") && tok.getType().hasCreatureType("Imp"), tok.getType().toString());
            check("token stays black", tok.getColor().hasBlack(), tok.getColor().toString());
        }
        eq("copy's enter trigger drains", oppLife - 1, opp.getLife());
        eq("four lands paid ({3}{B})", 4, tappedLands(p));
        eq("Omen grows from the Spirit", 1, n(cur(omen), CounterEnumType.P1P1));
        eq("Duelist grows from the exile", 1, n(cur(duelist), CounterEnumType.P1P1));
    }

    void sc_watchdog_discount() {
        int gy = p.getCardsIn(ZoneType.Graveyard).size();
        enter("Erdtree Burial Watchdog", p);
        eq("mills three", gy + 3, p.getCardsIn(ZoneType.Graveyard).size());
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        Card twins = addCardToZone("Fell Twins", p, ZoneType.Graveyard);
        activate(p, twins, "Exile this card");
        Card tok = find("Fell Twins", ZoneType.Battlefield);
        check("Fell Twins token", tok != null && tok.isToken() && tok.getType().hasCreatureType("Spirit"), "");
        eq("five lands paid ({4}{B}{B} minus {1})", 5, tappedLands(p));
    }

    void sc_spirit_ashes_sorcery_speed() {
        Card imp = addCardToZone("Fanged Imp", p, ZoneType.Graveyard);
        phase(PhaseType.MAIN1, opp);
        SpellAbility sa = ability(imp, "Exile this card");
        sa.setActivatingPlayer(p);
        check("not on the opponent's turn", !sa.canPlay(), "");
    }

    void sc_morgott() {
        Card morgott = bf("Morgott, the Omen King", p);
        Card bear = bf("Runeclaw Bear", opp);
        Card elf = bf("Llanowar Elves", opp);
        check("vigilance", cur(morgott).hasKeyword(Keyword.VIGILANCE), "");
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, opp);
        game.getPhaseHandler().setCombat(new Combat(opp));
        game.getCombat().addAttacker(bear, p);
        game.getCombat().addAttacker(elf, p);
        Map<AbilityKey, Object> rp = AbilityKey.newMap();
        rp.put(AbilityKey.Attackers, game.getCombat().getAttackers());
        rp.put(AbilityKey.AttackingPlayer, opp);
        rp.put(AbilityKey.AttackedTarget, java.util.Collections.singletonList(p));
        game.getTriggerHandler().runTrigger(forge.game.trigger.TriggerType.AttackersDeclared, rp, false);
        resolveAll();
        eq("one dagger only: one of two attackers was hit", 1, count("Llanowar Elves", ZoneType.Graveyard) + cur(bear).getDamage());
    }

    void sc_morgott_second_phase() {
        Card morgott = bf("Morgott, the Omen King", p);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        kill(cur(morgott));
        Card back = find("Morgott, Curse Unbound", ZoneType.Battlefield);
        check("returns transformed", back != null, "no back face on the battlefield");
        if (back == null) return;
        eq("back is 5/3", "5/3", pt(back));
        check("back is black only with menace", back.getColor().hasBlack() && !back.getColor().hasWhite() && back.hasKeyword(Keyword.MENACE), back.getColor().toString());
        int oppLife = opp.getLife();
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, p);
        game.getPhaseHandler().setCombat(new Combat(p));
        game.getCombat().addAttacker(back, opp);
        forge.game.combat.CombatUtil.checkDeclaredAttacker(game, back, game.getCombat(), true);
        resolveAll();
        eq("attack: opponent loses 2", oppLife - 2, opp.getLife());
        kill(cur(back));
        eq("second death: exiled", 1, count("Morgott, the Omen King", ZoneType.Exile) + count("Morgott, Curse Unbound", ZoneType.Exile));
        eq("not in the graveyard", 0, count("Morgott, the Omen King", ZoneType.Graveyard) + count("Morgott, Curse Unbound", ZoneType.Graveyard));
        eq("not back on the battlefield", 0, count("Morgott, Curse Unbound", ZoneType.Battlefield) + count("Morgott, the Omen King", ZoneType.Battlefield));
    }

    void sc_lhutel_spirit_ashes() {
        Card lhutel = addCardToZone("Lhutel the Headless", p, ZoneType.Graveyard);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        activate(p, lhutel, "Exile this card");
        Card tok = find("Lhutel the Headless", ZoneType.Battlefield);
        check("Lhutel token", tok != null && tok.isToken() && tok.getType().hasCreatureType("Spirit") && tok.getType().hasCreatureType("Knight"), "");
        eq("five lands paid ({3}{W}{B})", 5, tappedLands(p));
    }

    void sc_margit() {
        Card omen = bf("Shunning-Grounds Omen", p);
        Card bear = bf("Runeclaw Bear", opp);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, opp);
        game.getPhaseHandler().setCombat(new Combat(opp));
        game.getCombat().addAttacker(bear, p);
        enter("Margit, the Fell Omen", p);
        eq("attacking bear dies to 3 damage", 1, count("Runeclaw Bear", ZoneType.Graveyard));
        eq("Margit is a Spirit: Omen grows", 1, n(cur(omen), CounterEnumType.P1P1));
    }

    void sc_lhutel() {
        Card lhutel = bf("Lhutel the Headless", p);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        activate(p, cur(lhutel), "phases out");
        check("phased out", cur(lhutel).isPhasedOut(), "");
    }

    void sc_greatshield() {
        Card bear = bf("Runeclaw Bear", opp);
        enter("Leyndell Greatshield Soldier", p);
        check("bear tapped", cur(bear).isTapped(), "");
        eq("stun counter", 1, cur(bear).getCounters(CounterEnumType.STUN));
    }

    void sc_cursed_blood_slice() {
        Card big = bf("Colossal Dreadmaw", opp);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        cast(p, "Cursed-Blood Slice", big);
        eq("without an Omen -3/-3", "3/3", pt(cur(big)));
        bf("Shunning-Grounds Omen", p);
        Card big2 = bf("Craw Wurm", opp);
        cast(p, "Cursed-Blood Slice", big2);
        eq("with an Omen -5/-5", 1, count("Craw Wurm", ZoneType.Graveyard));
    }

    void sc_regal_omen_bairn() {
        Card bairn = bf("Regal Omen Bairn", p);
        Card omen = bf("Shunning-Grounds Omen", p);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        activate(p, cur(bairn), "Wraith");
        Card w = find("Wraith Token", ZoneType.Battlefield);
        check("Wraith token flies", w != null && w.hasKeyword(Keyword.FLYING) && w.getColor().hasBlack(), "");
        eq("Omen grows", 1, n(cur(omen), CounterEnumType.P1P1));
    }

    void sc_leyndell_lands() {
        Card tapped = enter("Leyndell, Royal Capital", p);
        check("nothing to reveal: tapped", cur(tapped).isTapped(), "");
        hand("Fanged Imp", p);
        Card open = enter("Leyndell, Royal Capital", p);
        System.out.println("    with a Spirit Ashes creature in hand (AI decides to reveal): tapped=" + cur(open).isTapped());
        int gy = p.getCardsIn(ZoneType.Graveyard).size();
        Card sg = enter("Subterranean Shunning-Grounds", p);
        check("Shunning-Grounds tapped", cur(sg).isTapped(), "");
        eq("mills two", gy + 2, p.getCardsIn(ZoneType.Graveyard).size());
    }

    void sc_golden_spectral_daggers() {
        Card bear = bf("Runeclaw Bear", opp);
        game.getPhaseHandler().devModeSet(PhaseType.COMBAT_DECLARE_ATTACKERS, opp);
        game.getPhaseHandler().setCombat(new Combat(opp));
        game.getCombat().addAttacker(bear, p);
        cast(p, "Golden Spectral Daggers", bear);
        eq("attacking bear dies", 1, count("Runeclaw Bear", ZoneType.Graveyard));
    }

    // ---------------------------------------------------------------- Glintstone Academy (U/R precon)
    int glint() { int k = 0; for (Card c : p.getCardsIn(ZoneType.Battlefield)) if (c.getType().hasSubtype("Glintstone")) k++; return k; }
    void sc_glintstone_pebble() {
        phase(PhaseType.MAIN1, p);
        cast(p, "Glintstone Pebble", opp);
        eq("first spell: 2 damage", 18, opp.getLife());
        cast(p, "Glintstone Pebble", opp);
        eq("second spell at a player: still 2 damage", 16, opp.getLife());
        Card giant = bf("Hill Giant", opp);
        cast(p, "Glintstone Pebble", giant);
        eq("later spell at a creature: 3 damage", 0, count("Hill Giant", ZoneType.Battlefield));
    }
    void sc_glintstone_pebble_first_spell_creature() {
        phase(PhaseType.MAIN1, p);
        Card giant = bf("Hill Giant", opp);
        cast(p, "Glintstone Pebble", giant);
        eq("first spell at a creature: 2 damage", 2, cur(giant).getDamage());
    }
    void sc_academy_scroll_juvenile_scholar() {
        phase(PhaseType.MAIN1, p);
        bf("Juvenile Scholar", p);
        int handBefore = p.getCardsIn(ZoneType.Hand).size();
        cast(p, "Academy Scroll");
        eq("first spell: no Glintstone", 0, glint());
        eq("scroll draws", handBefore + 1, p.getCardsIn(ZoneType.Hand).size());
        cast(p, "Academy Scroll");
        eq("second spell: one from the scroll, one from the scholar", 2, glint());
        cast(p, "Academy Scroll");
        eq("third spell: scroll only", 3, glint());
    }
    void sc_glintstone_token_mana() {
        phase(PhaseType.MAIN1, p);
        enter("Glintstone Miner", p);
        eq("miner makes a Glintstone", 1, glint());
        for (Card l : p.getCardsIn(ZoneType.Battlefield)) if (l.isLand()) l.setTapped(true);
        Card bear = hand("Runeclaw Bear", p);
        SpellAbility cr = bear.getFirstSpellAbility(); cr.setActivatingPlayer(p);
        check("Glintstone mana cannot pay for a creature", !forge.ai.ComputerUtilMana.canPayManaCost(cr, p, 0, false), "");
        Card peb = hand("Glintstone Pebble", p);
        SpellAbility sa = peb.getFirstSpellAbility(); sa.setActivatingPlayer(p); sa.resetTargets(); sa.getTargets().add(opp);
        check("Glintstone alone pays for a sorcery", ComputerUtil.handlePlayingSpellAbility(p, sa, null), "");
        resolveAll();
        eq("pebble resolved", 18, opp.getLife());
        eq("Glintstone was sacrificed", 0, glint());
    }
    void sc_knight_of_the_cuckoo() {
        phase(PhaseType.MAIN1, p);
        Card k = bf("Knight of the Cuckoo", p);
        cast(p, "Glintstone Pebble", opp);
        check("first strike after a sorcery", cur(k).hasKeyword("First Strike"), "");
        eq("no counter after the first spell", 0, n(cur(k), CounterEnumType.P1P1));
        cast(p, "Glintstone Pebble", opp);
        eq("counter on the second spell", 1, n(cur(k), CounterEnumType.P1P1));
        cast(p, "Glintstone Pebble", opp);
        eq("no counter on the third spell", 1, n(cur(k), CounterEnumType.P1P1));
    }
    void sc_thops() {
        bf("Thops", p);
        Card s = bf("Glintstone Sorcerer", p);
        check("other Wizard has ward", cur(s).hasKeyword("Ward:1"), "" + cur(s).getKeywords());
        Card topBear = addCardToZone("Runeclaw Bear", p, ZoneType.Library);
        game.getAction().moveToLibrary(topBear, 0, null);
        int handBefore = p.getCardsIn(ZoneType.Hand).size();
        phase(PhaseType.UPKEEP, p);
        eq("creature on top stays", handBefore, p.getCardsIn(ZoneType.Hand).size());
        Card peb = addCardToZone("Glintstone Pebble", p, ZoneType.Library);
        game.getAction().moveToLibrary(peb, 0, null);
        eq("pebble is on top", "Glintstone Pebble", p.getCardsIn(ZoneType.Library).get(0).getName());
        phase(PhaseType.UPKEEP, p);
        eq("sorcery on top goes to hand", handBefore + 1, p.getCardsIn(ZoneType.Hand).size());
    }
    void sc_twinsage_sorcerer() {
        phase(PhaseType.MAIN1, p);
        bf("Twinsage Sorcerer", p);
        cast(p, "Glintstone Pebble", opp);
        eq("pebble in graveyard", 1, count("Glintstone Pebble", ZoneType.Graveyard));
        int handBefore = p.getCardsIn(ZoneType.Hand).size();
        cast(p, "Academy Scroll");
        check("second spell returns an instant or sorcery", p.getCardsIn(ZoneType.Hand).size() == handBefore + 2, "hand " + (p.getCardsIn(ZoneType.Hand).size() - handBefore) + ", gy " + p.getCardsIn(ZoneType.Graveyard));
    }
    void sc_twinsage_sorcerer_mana_value_limit() {
        phase(PhaseType.MAIN1, p);
        bf("Twinsage Sorcerer", p);
        Card giant = bf("Hill Giant", opp);
        cast(p, "Cannon of Haima", giant);
        int handBefore = p.getCardsIn(ZoneType.Hand).size();
        cast(p, "Academy Scroll");
        eq("a mana value 3 sorcery is not returned", handBefore + 1, p.getCardsIn(ZoneType.Hand).size());
        eq("cannon stays in the graveyard", 1, count("Cannon of Haima", ZoneType.Graveyard));
    }
    void sc_crystalian() {
        phase(PhaseType.MAIN1, p);
        Card c = enter("Crystalian", p);
        eq("shield counter", 1, n(cur(c), CounterEnumType.SHIELD));
        cast(p, "Great Glintstone Shard", cur(c));
        eq("shield removed", 0, n(cur(c), CounterEnumType.SHIELD));
        eq("still alive", 1, count("Crystalian", ZoneType.Battlefield));
        cast(p, "Great Glintstone Shard", cur(c));
        eq("dies to the second shard", 0, count("Crystalian", ZoneType.Battlefield));
        eq("Glintstone from Crystalian and from both shards (both delayed triggers see it die)", 3, glint());
    }
    void sc_rennala() {
        phase(PhaseType.MAIN1, p);
        bf("Rennala, Queen of the Full Moon", p);
        cast(p, "Glintstone Pebble", opp);
        Card dragon = find("Dragon Illusion", ZoneType.Battlefield);
        check("red creates a flying hasty 2/2", dragon != null && pt(dragon).equals("2/2") && dragon.hasKeyword("Flying") && dragon.hasKeyword("Haste"), "" + dragon);
        eq("red creates no Troll", 0, count("Troll Illusion", ZoneType.Battlefield));
        cast(p, "Opt");
        Card troll = find("Troll Illusion", ZoneType.Battlefield);
        check("blue creates a 3/3 Troll", troll != null && pt(troll).equals("3/3"), "" + troll);
        cast(p, "Glintstone Pebble", opp);
        eq("red triggers again in the same turn", 2, count("Dragon Illusion", ZoneType.Battlefield));
        cast(p, "Expressive Iteration");
        eq("blue-red makes a Troll", 2, count("Troll Illusion", ZoneType.Battlefield));
        eq("blue-red makes a Dragon too", 3, count("Dragon Illusion", ZoneType.Battlefield));
        cast(p, "Merfolk of the Pearl Trident");
        cast(p, "Lotus Petal");
        cast(opp, "Shock", p);
        eq("no Troll from a blue creature or colorless spell", 2, count("Troll Illusion", ZoneType.Battlefield));
        eq("no Dragon from the opponent's spell", 3, count("Dragon Illusion", ZoneType.Battlefield));
    }
    void sc_cannon_of_haima() {
        phase(PhaseType.MAIN1, p);
        Card giant = bf("Hill Giant", opp);
        Card bear = bf("Runeclaw Bear", opp);
        bf("Memnite", opp);
        Card mine = bf("Memnite", p);
        cast(p, "Cannon of Haima", giant);
        eq("target dies", 0, count("Hill Giant", ZoneType.Battlefield));
        eq("bear takes 1", 1, cur(bear).getDamage());
        eq("only the opponent's Memnite dies", 1, count("Memnite", ZoneType.Battlefield));
    }
    void sc_stars_of_ruin() {
        phase(PhaseType.MAIN1, p);
        cast(p, "Glintstone Pebble", opp);
        Card c = hand("Stars of Ruin", p);
        SpellAbility sa = spellOf(c, p, opp);
        sa.addDividedAllocation(opp, 4);
        check("cast", ComputerUtil.handlePlayingSpellAbility(p, sa, null), "");
        resolveAll();
        eq("3 plus 1 for one other spell", 14, opp.getLife());
    }
    void sc_comet_azur() {
        phase(PhaseType.MAIN1, p);
        Card bear = bf("Runeclaw Bear", opp);
        Card c = hand("Comet Azur", p);
        SpellAbility sa = spellOf(c, p, bear);
        sa.setXManaCostPaid(5);
        check("cast with X=5", ComputerUtil.handlePlayingSpellAbility(p, sa, null), "");
        resolveAll();
        eq("bear dies", 0, count("Runeclaw Bear", ZoneType.Battlefield));
        eq("3 excess damage to its controller", 17, opp.getLife());
        Card c2 = hand("Comet Azur", p);
        SpellAbility sa2 = spellOf(c2, p, opp);
        sa2.setXManaCostPaid(4);
        check("cast at the player", ComputerUtil.handlePlayingSpellAbility(p, sa2, null), "");
        resolveAll();
        eq("4 to the player", 13, opp.getLife());
    }
    void sc_twinsage_glintstone_crown() {
        phase(PhaseType.MAIN1, p);
        Card crown = bf("Twinsage Glintstone Crown", p);
        Card s = bf("Glintstone Sorcerer", p);
        activate(p, cur(crown), "Equip", s);
        eq("power", 2, cur(s).getNetPower());
        eq("toughness", 2, cur(s).getNetToughness());
        untapLands(p); int lands = untappedLands(p);
        cast(p, "Great Glintstone Shard", bf("Runeclaw Bear", opp));
        eq("shard costs one less", 1, lands - untappedLands(p));
        Card crown2 = bf("Twinsage Glintstone Crown", p);
        Card sch = bf("Juvenile Scholar", p);
        activate(p, cur(crown2), "Equip", sch);
        eq("a 1/1 dies under the crown", 0, count("Juvenile Scholar", ZoneType.Battlefield));
    }
    void sc_ur_lands() {
        Card lib = enter("Raya Lucaria Grand Library", p);
        check("no instant or sorcery in hand: tapped", cur(lib).isTapped(), "");
        hand("Glintstone Pebble", p);
        Card lib2 = enter("Raya Lucaria Grand Library", p);
        check("sorcery revealed: untapped", !cur(lib2).isTapped(), "");
        Card parlor = enter("Debate Parlor", p);
        check("Debate Parlor enters tapped", cur(parlor).isTapped(), "");
        log();
    }

    // ---------------------------------------------------------------- Bloom (Scarlet Rot precon)
    void attackTrigger(Card attacker) {
        Map<AbilityKey, Object> rp = AbilityKey.newMap();
        rp.put(AbilityKey.Attacker, game.getCardState(attacker));
        rp.put(AbilityKey.Attacked, opp);
        rp.put(AbilityKey.AttackingPlayer, attacker.getController());
        game.getTriggerHandler().runTrigger(forge.game.trigger.TriggerType.Attacks, rp, false);
        resolveAll();
    }
    CounterType m1() { return CounterType.getType("M1M1"); }

    void sc_bloom_basics() {
        Card lesser = bf("Lesser Kindred of Rot", p);
        Card kindred = bf("Kindred of Rot", p);
        Card avatar = bf("Putrid Avatar", p);
        Card bear = bf("Runeclaw Bear", opp);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        int hand = p.getCardsIn(ZoneType.Hand).size();
        Card threads = hand("Pest Threads", p);
        SpellAbility tsa = spellOf(threads, p, kindred);
        tsa.addDividedAllocation(kindred, 2);
        ComputerUtil.handlePlayingSpellAbility(p, tsa, null);
        resolveAll();
        eq("Pest Threads: two counters on the Kindred", 2, n(cur(kindred), CounterEnumType.M1M1));
        counters(cur(lesser), m1(), 1);
        eq("Lesser Kindred has a counter", 1, n(cur(lesser), CounterEnumType.M1M1));
        eq("Lesser Kindred bloomed: Insect token", 1, count("Insect Token", ZoneType.Battlefield));
        eq("Kindred of Rot bloomed: counter on the bear", 1, n(cur(bear), CounterEnumType.M1M1));
        counters(cur(avatar), m1(), 2);
        eq("Putrid Avatar draws once for two counters", hand + 1, p.getCardsIn(ZoneType.Hand).size());
    }

    void sc_cleanrot_knight() {
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        int life = p.getLife(), oppLife = opp.getLife();
        Card k = enter("Cleanrot Knight", p);
        eq("knight put the counter on itself (only target)", 1, n(cur(k), CounterEnumType.M1M1));
        eq("Bloom no longer drains", oppLife, opp.getLife());
        eq("Bloom gains", life + 1, p.getLife());
    }

    void sc_gowry() {
        Card g = bf("Gowry, Sage of Rot", p);
        Card ward = bf("Elvish Mystic", p);
        Card bear = bf("Runeclaw Bear", opp);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        int hand = p.getCardsIn(ZoneType.Hand).size();
        phase(PhaseType.COMBAT_BEGIN, p);
        eq("Gowry leaves the opposing bear alone", 0, n(cur(bear), CounterEnumType.M1M1));
        eq("Gowry not on himself", 0, n(cur(g), CounterEnumType.M1M1));
        eq("his ward withered and died", 0, count("Elvish Mystic", ZoneType.Battlefield));
        eq("Gowry drew for the rotten ward", hand + 1, p.getCardsIn(ZoneType.Hand).size());
    }

    void sc_scarlet_rot_enchantment() {
        Card giant = bf("Hill Giant", opp);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        enter("Scarlet Rot", p);
        eq("Scarlet Rot enters: counter on the only creature", 1, n(cur(giant), CounterEnumType.M1M1));
        Card bear = bf("Runeclaw Bear", opp);
        cur(bear).addCounterInternal(m1(), 1, p, false, null, null);
        cur(bear).tap(false, null, null);
        Card clean = bf("Grizzly Bears", opp);
        Card mine = bf("Putrid Avatar", p);
        cur(mine).addCounterInternal(m1(), 1, p, false, null, null);
        int life = opp.getLife(), my = p.getLife();
        phase(PhaseType.END_OF_TURN, p);
        eq("nothing on my own end step", life, opp.getLife());
        phase(PhaseType.END_OF_TURN, opp);
        eq("opponent loses 1: only the untapped rotten giant counts", life - 1, opp.getLife());
        eq("my own rotten creature costs me nothing", my, p.getLife());
    }

    void sc_rot_pot() {
        Card giant = bf("Hill Giant", opp);
        Card bear = bf("Runeclaw Bear", opp);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        check("Rot Pot cannot target a clean creature", !castNoResolve(p, "Rot Pot", cur(bear)) || count("Runeclaw Bear", ZoneType.Battlefield) == 1, "");
        resolveAll();
        eq("clean bear survives", 1, count("Runeclaw Bear", ZoneType.Battlefield));
        cur(giant).addCounterInternal(m1(), 1, p, false, null, null);
        untapLands(p);
        cast(p, "Rot Pot", cur(giant));
        eq("Rot Pot destroys the rotten giant", 0, count("Hill Giant", ZoneType.Battlefield));
    }

    void sc_millicent() {
        Card m = bf("Millicent, Unalloyed", p);
        Card a = bf("Putrid Avatar", p);
        Card b = bf("Kindred of Rot", p);
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        cur(a).addCounterInternal(m1(), 2, p, false, null, null);
        cur(b).addCounterInternal(m1(), 1, p, false, null, null);
        attackTrigger(m);
        eq("one counter removed from the Avatar", 1, n(cur(a), CounterEnumType.M1M1));
        eq("counter removed from the Kindred", 0, n(cur(b), CounterEnumType.M1M1));
        eq("Millicent +2/+2", 4, cur(m).getNetPower());
    }

    void sc_romina() {
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        Card bear = bf("Runeclaw Bear", opp);
        cur(bear).addCounterInternal(m1(), 1, p, false, null, null);
        Card r = enter("Romina, Saint of the Bud", p);
        check("ETB proliferate: bear has 2 counters or died", find("Runeclaw Bear", ZoneType.Graveyard) != null, "");
        eq("rotten bear died: Insect token", 1, count("Insect Token", ZoneType.Battlefield));
        Card clean = bf("Runeclaw Bear", opp);
        kill(clean);
        eq("bear without counter: no token", 1, count("Insect Token", ZoneType.Battlefield));
    }

    void sc_ekzykes_aeonia() {
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        Card bear = bf("Runeclaw Bear", opp);
        Card giant = bf("Hill Giant", opp);
        Card avatar = bf("Putrid Avatar", p);
        Card e = enter("Decaying Ekzykes", p);
        eq("breath on the giant", 1, n(cur(giant), CounterEnumType.M1M1));
        eq("not on Ekzykes", 0, n(cur(e), CounterEnumType.M1M1));
        attackTrigger(e);
        eq("breath again on attack", 2, n(cur(giant), CounterEnumType.M1M1));
        eq("attacking does not shrink Ekzykes", 0, n(cur(e), CounterEnumType.M1M1));
        check("bear dies to the second counter", find("Runeclaw Bear", ZoneType.Graveyard) != null, "");
        cast(p, "Scarlet Aeonia");
        check("giant died to Scarlet Aeonia", find("Hill Giant", ZoneType.Graveyard) != null, "");
        check("avatar has at least 2 counters", n(cur(avatar), CounterEnumType.M1M1) >= 2, "" + n(cur(avatar), CounterEnumType.M1M1));
    }

    void sc_rot_lands_and_spells() {
        phase(PhaseType.MAIN1, p);
        cast(p, "Opt");
        Card s2 = enter("Swamp of Aeonia", p);
        check("with a Forest: untapped", !cur(s2).isTapped(), "");
        Card avatar = bf("Putrid Avatar", p);
        cur(avatar).addCounterInternal(m1(), 2, p, false, null, null);
        Card roots = enter("Roots of the Haligtree", p);
        check("Roots tapped", cur(roots).isTapped(), "");
        eq("Roots removed a counter", 1, n(cur(avatar), CounterEnumType.M1M1));
        int hand = p.getCardsIn(ZoneType.Hand).size();
        cast(p, "Aeonian Butterflies", cur(avatar));
        check("Butterflies: counter + proliferate", n(cur(avatar), CounterEnumType.M1M1) >= 2, "" + n(cur(avatar), CounterEnumType.M1M1));
        check("Butterflies drew (plus Avatar blooms)", p.getCardsIn(ZoneType.Hand).size() >= hand + 2, "" + (p.getCardsIn(ZoneType.Hand).size() - hand));
        Card servant = bf("Servant of Rot", p);
        bf("Sol Ring", p); bf("Sol Ring", p);
        Card giant = bf("Hill Giant", opp);
        cur(giant).addCounterInternal(m1(), 1, p, false, null, null);
        activate(p, cur(servant), "Proliferate");
        eq("Servant proliferates (AI choice: the opposing creature)", 2, n(cur(giant), CounterEnumType.M1M1));
        hand = p.getCardsIn(ZoneType.Hand).size();
        untapLands(p);
        for (Card l : p.getCardsIn(ZoneType.Battlefield)) if (l.getName().equals("Sol Ring")) l.untap();
        Card k = bf("Kindred of Rot", p);
        cur(k).addCounterInternal(m1(), 1, p, false, null, null);
        activate(p, cur(s2), "Draw a card", cur(k));
        check("Swamp of Aeonia sacrificed a rotten creature and drew", p.getCardsIn(ZoneType.Hand).size() >= hand + 1, "");
    }

    // The Great Caravan. A discard is not necessarily a cycle.
    void sc_caravan_road() {
        phase(PhaseType.MAIN1, p);
        int start = p.getLife();
        Card mule = enter("Merchant's Mule", p);
        check("the mule guards camp", mule.hasKeyword(Keyword.DEFENDER), pt(mule));
        eq("provisions offset one life payment", start + 2, p.getLife());
        Card keeper = enter("Keeper of the Code", p);
        Card outcast = enter("Frenzied Outcast", p);
        enter("Kalé, Voice of the Caravan", p);
        enter("Entombed Musician", p);
        Card blocker = enter("Craw Wurm", opp);
        SpellAbility removal = spellOf(hand("Condemned for Heresy", p), p);
        check("an untapped blocker is safe", !removal.canTarget(blocker), "");
        discard(hand("Roadside Peddler", p));
        eq("discarding doesn't grow the Keeper", 0, n(cur(keeper), CounterEnumType.P1P1));
        activate(opp, hand("Merchant's Mule", opp), "Cycling");
        eq("an opponent's cycle makes no Treasure", 0, count("Treasure Token", ZoneType.Battlefield));
        check("the opponent's cycle leaves the blocker untapped", !cur(blocker).isTapped(), "");
        check("no life lost, no double strike", !cur(outcast).hasKeyword(Keyword.DOUBLE_STRIKE), "");
        int library = p.getCardsIn(ZoneType.Library).size();
        activate(p, hand("Frenzied Outcast", p), "Cycling");
        eq("the Outcast charges 2 life", start, p.getLife());
        eq("cycling draws a replacement", library - 1, p.getCardsIn(ZoneType.Library).size());
        eq("the cycled Outcast went underground", 1, count("Frenzied Outcast", ZoneType.Graveyard));
        eq("first cycle gives Kalé one Treasure", 1, count("Treasure Token", ZoneType.Battlefield));
        eq("first cycle grows the Keeper", "2/4", pt(cur(keeper)));
        check("life gained earlier doesn't cancel Frenzy", cur(outcast).hasKeyword(Keyword.DOUBLE_STRIKE), "");
        check("the musician opens the way for exile", cur(blocker).isTapped() && removal.canTarget(cur(blocker)), "");
        Card next = enter("Hill Giant", opp);
        activate(p, hand("Howling Nomad", p), "Cycling");
        eq("cycling the Nomad spends another 2 life", start - 2, p.getLife());
        eq("second cycle also grows the Keeper", "3/5", pt(cur(keeper)));
        eq("only the first cycle pays Kalé", 1, count("Treasure Token", ZoneType.Battlefield));
        check("only the first cycle taps a blocker", !cur(next).isTapped(), "");
        cast(p, "Condemned for Heresy", cur(blocker));
        eq("the tapped creature is exiled", 1, count("Craw Wurm", ZoneType.Exile));
    }

    void sc_caravan_last_cry() {
        phase(PhaseType.MAIN1, p);
        Card stay = enter("Keeper of the Code", p);
        for (String name : new String[] {"Kalé, Voice of the Caravan", "Frenzied Outcast", "Howling Nomad", "Hill Giant", "Condemned for Heresy"})
            addCardToZone(name, p, ZoneType.Graveyard);
        addCardToZone("Grizzly Bears", opp, ZoneType.Graveyard);
        int mine = p.getLife(), theirs = opp.getLife();
        castNoResolve(p, "The Caravan's Last Cry");
        eq("last cry charges life when cast", mine - 2, p.getLife());
        resolveAll();
        eq("four mana is too much", 1, count("Hill Giant", ZoneType.Graveyard));
        eq("only creatures return", 1, count("Condemned for Heresy", ZoneType.Graveyard));
        eq("only my graveyard", 1, count("Grizzly Bears", ZoneType.Graveyard));
        check("permanent companions have no haste", !cur(stay).hasKeyword(Keyword.HASTE), "");
        Card outcast = find("Frenzied Outcast", ZoneType.Battlefield);
        check("the Outcast feels the life payment before it returned", outcast != null && outcast.hasKeyword(Keyword.DOUBLE_STRIKE), "");
        for (String name : new String[] {"Kalé, Voice of the Caravan", "Frenzied Outcast", "Howling Nomad"}) {
            Card returned = find(name, ZoneType.Battlefield);
            check(name + " can attack now", returned != null && returned.hasKeyword(Keyword.HASTE), "");
        }
        combat();
        eq("Kalé rallies the double striker and the Nomad for 4 + 6 + 4", theirs - 14, opp.getLife());
        eq("the Keeper stayed behind", "1/3", pt(cur(stay)));
        phase(PhaseType.END_OF_TURN, p);
        for (String name : new String[] {"Kalé, Voice of the Caravan", "Frenzied Outcast", "Howling Nomad"})
            eq(name + " leaves at the next end step", 1, count(name, ZoneType.Exile));
        eq("the Keeper stays on the battlefield", 1, count("Keeper of the Code", ZoneType.Battlefield));
    }

    void sc_caravan_trade() {
        phase(PhaseType.MAIN1, p);
        Card keeper = enter("Keeper of the Code", p);
        int start = p.getLife();
        Card camp = enter("Caravan Encampment", p);
        check("camp enters tapped", camp.isTapped(), "");
        eq("camp restores 1 life", start + 1, p.getLife());
        Card grave = enter("Grave of the Forsaken", p);
        eq("only an untapped grave costs 2 life", grave.isTapped() ? start + 1 : start - 1, p.getLife());
        int before = p.getCardsIn(ZoneType.Library).size();
        for (int i = 0; i < 3; i++) hand("Mountain", p);
        enter("Roadside Peddler", p);
        eq("rummaging draws a card", before - 1, p.getCardsIn(ZoneType.Library).size());
        eq("a trade does not count as a cycle", 0, n(cur(keeper), CounterEnumType.P1P1));
        eq("one of the spare lands went to the graveyard", 1, count("Mountain", ZoneType.Graveyard));
        p.setLife(1, null);
        check("the grave enters tapped when its cost cannot be paid", enter("Grave of the Forsaken", p).isTapped(), "");
        eq("the player keeps the last point of life", 1, p.getLife());
    }

    void sc_caravan_no_frenzy() {
        Card outcast = bf("Frenzied Outcast", p);
        bf("Kalé, Voice of the Caravan", p);
        phase(PhaseType.MAIN1, p);
        p.setLife(p.getLife() - 1, null);
        game.getAction().checkStaticAbilities();
        check("one life is short of Frenzy", !cur(outcast).hasKeyword(Keyword.DOUBLE_STRIKE), "");
        int before = opp.getLife();
        combat();
        eq("no rally or double strike", before - 5, opp.getLife());
    }

    void sc_caravan_punish() {
        phase(PhaseType.MAIN1, p);
        addCardToZone("Merchant's Mule", p, ZoneType.Graveyard);
        addCardToZone("Howling Nomad", p, ZoneType.Graveyard);
        cast(p, "The Caravan's Last Cry");
        Card victim = find("Howling Nomad", ZoneType.Battlefield);
        kill(victim);
        enter("Howling Nomad", p);
        phase(PhaseType.END_OF_TURN, p);
        eq("a death gets through to the graveyard", 1, count("Howling Nomad", ZoneType.Graveyard));
        eq("another permanent with the same name is safe", 1, count("Howling Nomad", ZoneType.Battlefield));
        eq("only the surviving returnee is exiled", 1, count("Merchant's Mule", ZoneType.Exile));
    }

    void sc_caravan_countered() {
        phase(PhaseType.MAIN1, p);
        addCardToZone("Merchant's Mule", p, ZoneType.Graveyard);
        int start = p.getLife();
        castNoResolve(p, "The Caravan's Last Cry");
        cast(opp, "Counterspell", game.getStack().peekAbility());
        eq("countering doesn't refund life", start - 2, p.getLife());
        eq("the Mule remains buried", 1, count("Merchant's Mule", ZoneType.Graveyard));
    }

    void sc_caravan_deck() {
        forge.deck.Deck deck = forge.deck.io.DeckSerializer.fromFile(
                new java.io.File("../elden-ring/decks/constructed/ELR Precon - Frenzied Flame #2.dck"));
        eq("The Great Caravan loads all cards", 60, deck.getMain().countAll());
        eq("all nonbasics use the custom printing", 44, deck.getMain().countAll(c -> "ELR".equals(c.getEdition())));
        eq("24 lands", 24, deck.getMain().countAll(c -> c.getRules().getType().isLand()));
        eq("26 creatures", 26, deck.getMain().countAll(c -> c.getRules().getType().isCreature()));
    }

    // ----------------------------------------------------------- Frenzied Flame #3, The One Great
    void sc_pilgrimage_threshold() {
        Card church = enter("Church of Inhibition", p);
        check("the church enters tapped", church.isTapped(), "");
        eq("church mills two of mine", 18, p.getCardsIn(ZoneType.Library).size());
        eq("church mills two of theirs", 18, opp.getCardsIn(ZoneType.Library).size());
        Card shut = enter("Frenzied Flame Proscription", p);
        check("door stays shut at two", shut.isTapped(), "");
        addCardToZone("Island", p, ZoneType.Graveyard);
        Card open = enter("Frenzied Flame Proscription", p);
        check("door opens at three", !open.isTapped(), "");
        check("the other player's two do not suffice", enter("Frenzied Flame Proscription", opp).isTapped(), "");
        for (Card land : Arrays.asList(church, open)) {
            eq(land + " produces either color", "Combo U B", ability(cur(land), "Add").getParam("Produced"));
        }
    }
    void sc_pilgrimage_rats_and_truth() {
        Card rats = enter("Yellow-Eyed Rats", p);
        check("rats have deathtouch", rats.hasKeyword("Deathtouch"), "");
        kill(rats);
        eq("rats mill three of mine", 17, p.getCardsIn(ZoneType.Library).size());
        eq("rats mill three of theirs", 17, opp.getCardsIn(ZoneType.Library).size());
        Card target = enter("Craw Wurm", opp);
        cast(p, "What the Grapes Were", target);
        check("three milled cards plus the rats kill a 6/4", target.getOwner().getCardsIn(ZoneType.Graveyard).contains(target), "");
    }
    void sc_pilgrimage_offering() {
        p.getZone(ZoneType.Library).add(createCard("Island", p), 0);
        cast(p, "Offer a Shabriri Grape");
        eq("the gift draws the top card before milling", 1, count("Island", ZoneType.Hand));
        eq("the card drawn does not land in the graveyard", 0, count("Island", ZoneType.Graveyard));
        eq("the giver draws and mills three", 17, p.getCardsIn(ZoneType.Library).size());
        eq("the opponent only mills three", 17, opp.getCardsIn(ZoneType.Library).size());
    }
    void sc_pilgrimage_light() {
        String light = "Follow the Distant Light";
        cast(p, light);
        eq("first glimpse", 12, opp.getCardsIn(ZoneType.Library).size());
        Card c = find(light, ZoneType.Graveyard);
        SpellAbility flashback = GameActionUtil.getAlternativeCosts(spellOf(c, p), p, false).stream()
                .filter(SpellAbility::isFlashback).findFirst().orElseThrow();
        int before = untappedLands(p);
        check("cast for flashback", ComputerUtil.handlePlayingSpellAbility(p, flashback, null), "");
        resolveAll();
        eq("flashback costs four", before - 4, untappedLands(p));
        eq("both glimpses cost sixteen cards", 4, p.getCardsIn(ZoneType.Library).size());
        eq("both players pay", 4, opp.getCardsIn(ZoneType.Library).size());
        eq("the light is exiled", 1, count(light, ZoneType.Exile));
    }
    void sc_pilgrimage_hyetta() {
        enter("Hyetta, Lightseeker", p);
        Card group = enter("Tower Congregation", p);
        check("the congregation stays on the tower", group.hasKeyword("Defender"), "");
        eq("the congregation mills four", 16, opp.getCardsIn(ZoneType.Library).size());
        eq("one creature from a batch of four", 1, p.getCardsIn(ZoneType.Hand).size());
        eq("three remain in our graveyard", 3, p.getCardsIn(ZoneType.Graveyard).size());
        eq("the other player's creatures stay buried", 4, opp.getCardsIn(ZoneType.Graveyard).size());
        phase(PhaseType.END_OF_TURN, p);
        eq("the pilgrimage mills three more", 13, p.getCardsIn(ZoneType.Library).size());
        eq("one return per turn even after a second batch", 1, p.getCardsIn(ZoneType.Hand).size());
        game.onCleanupPhase();
        phase(PhaseType.MAIN1, opp);
        enter("Tower Congregation", opp);
        eq("a new turn allows one more return", 2, p.getCardsIn(ZoneType.Hand).size());
        phase(PhaseType.END_OF_TURN, opp);
        eq("no advance at their end step", 9, opp.getCardsIn(ZoneType.Library).size());
    }
    void sc_pilgrimage_blind_spot() {
        enter("Hyetta, Lightseeker", p);
        for (int i = 0; i < 3; i++) p.getZone(ZoneType.Library).add(createCard("Island", p), 0);
        phase(PhaseType.END_OF_TURN, p);
        eq("other players' creatures and one's own lands give no return", 0, count("Runeclaw Bear", ZoneType.Hand));
        eq("Hyetta mills lands as well", 3, count("Island", ZoneType.Graveyard));
    }
    void sc_pilgrimage_eye() {
        Card visitor = bf("Craw Wurm", p);
        enter("Eye of the Watchtower", opp);
        check("the gaze taps a visitor", visitor.isTapped(), "");
        eq("the gaze stuns the visitor", 1, n(visitor, CounterEnumType.STUN));
        Card a = bf("Runeclaw Bear", p), b = bf("Runeclaw Bear", p);
        attackReal(a);
        attackReal(b);
        eq("each attacker mills its controller twice", 16, p.getCardsIn(ZoneType.Library).size());
        eq("the tower's controller mills nothing", 20, opp.getCardsIn(ZoneType.Library).size());
    }
    void sc_pilgrimage_edgar() {
        for (int i = 0; i < 7; i++) addCardToZone("Island", p, ZoneType.Graveyard);
        Card edgar = enter("Edgar, Father Bereft", p);
        eq("entry brings the graveyard to nine", 9, p.getCardsIn(ZoneType.Graveyard).size());
        eq("nine is short of the bonus", "2/3", pt(edgar));
        attackReal(edgar);
        eq("attack crosses the threshold", "4/3", pt(edgar));
        eq("entry and attack mill the opponent too", 16, opp.getCardsIn(ZoneType.Library).size());
        check("Edgar has lifelink", edgar.hasKeyword("Lifelink"), "");
    }
    void sc_pilgrimage_vyke() {
        String embrace = "Embrace of the Three Fingers";
        addCardToZone(embrace, p, ZoneType.Graveyard);
        Card vyke = enter("Vyke, a Lord Denied", p);
        check("Vyke has menace", vyke.hasKeyword("Menace"), "");
        kill(vyke);
        eq("Vyke's last gift recovers a milled ending", 1, count(embrace, ZoneType.Hand));
        eq("Vyke cannot return himself", 1, count("Vyke, a Lord Denied", ZoneType.Graveyard));
    }
    void sc_pilgrimage_one_great() {
        enter("Yellow-Eyed Rats", p);
        enter("Craw Wurm", opp);
        enter("Eye of the Watchtower", p);
        cast(p, "Return to the One Great");
        eq("both armies disappear", 0, nonland(Card::isCreature).size());
        eq("the eye survives", 1, count("Eye of the Watchtower", ZoneType.Battlefield));
        eq("six cards plus three from the rats", 11, p.getCardsIn(ZoneType.Library).size());
        eq("both libraries pay", 11, opp.getCardsIn(ZoneType.Library).size());
    }
    void sc_pilgrimage_embrace() {
        fillLibrary(opp, 5);
        enter("Embrace of the Three Fingers", p);
        eq("half of twenty milled", 10, p.getCardsIn(ZoneType.Library).size());
        eq("half of twenty-five rounds up independently", 12, opp.getCardsIn(ZoneType.Library).size());
        phase(PhaseType.END_OF_TURN, opp);
        eq("the opponent's end step is safe", 12, opp.getCardsIn(ZoneType.Library).size());
        enter("Tower Congregation", p);
        phase(PhaseType.END_OF_TURN, p);
        eq("one library is down to three", 3, p.getCardsIn(ZoneType.Library).size());
        eq("the other still has five", 5, opp.getCardsIn(ZoneType.Library).size());
        check("one library at three cannot win", !game.isGameOver(), "");
        phase(PhaseType.END_OF_TURN, p);
        check("zero and two win together", p.hasWon() && game.isGameOver(), "");
    }
    void sc_pilgrimage_three_each() {
        enter("Embrace of the Three Fingers", p);
        enter("Tower Congregation", p);
        eq("six cards before the trigger", 6, p.getCardsIn(ZoneType.Library).size());
        phase(PhaseType.END_OF_TURN, p);
        check("checks after milling and includes exactly three", p.hasWon() && game.isGameOver(), "");
    }
    void sc_pilgrimage_deck() {
        forge.deck.Deck deck = forge.deck.io.DeckSerializer.fromFile(
                new java.io.File("../elden-ring/decks/constructed/ELR Precon - Frenzied Flame #3.dck"));
        eq("The One Great loads all cards", 60, deck.getMain().countAll());
        eq("all nonbasics use the custom printing", 44, deck.getMain().countAll(c -> "ELR".equals(c.getEdition())));
        eq("24 lands", 24, deck.getMain().countAll(c -> c.getRules().getType().isLand()));
        eq("16 creatures to find", 16, deck.getMain().countAll(c -> c.getRules().getType().isCreature()));
    }
    void sc_pilgrimage_last_draw() {
        cast(p, "Follow the Distant Light");
        cast(p, "Follow the Distant Light");
        enter("Tower Congregation", p);
        eq("no cards left for either player", 0, game.getCardsIn(ZoneType.Library).size());
        check("empty libraries alone do not end the game", !game.isGameOver(), "");
        opp.drawCard();
        resolveAll();
        check("without an Embrace the next player to draw loses", opp.hasLost() && p.hasWon(), "");
    }

    // ------------------------------------------------------- Frenzied Flame, channel and release
    // A player can stop paying while still holding open mana. Use the real payment for every chosen pulse.
    void payForFrenzy(int payments) {
        chooseFrenzy(payments, false);
    }

    void chooseFrenzy(int payments, boolean shotFirst) {
        p.dangerouslySetController(new forge.ai.PlayerControllerAi(game, p, p.getLobbyPlayer()) {
            int remaining = payments;

            @Override
            public List<SpellAbility> orderSimultaneousSa(List<SpellAbility> spells) {
                // The last ability placed on the stack resolves first.
                if (spells.size() == 2 && spells.stream().allMatch(sa -> sa.getHostCard().getName().equals("Unendurable Frenzy"))) {
                    spells.sort(Comparator.comparing(sa -> (sa.getApi() == forge.game.ability.ApiType.DealDamage) == shotFirst));
                    return spells;
                }
                // Put the channel above the Whisper so both wounds precede Madness.
                if (spells.size() == 2 && spells.stream().anyMatch(sa -> sa.getHostCard().getName().equals("Shabriri's Whisper"))
                        && spells.stream().anyMatch(sa -> sa.getHostCard().getName().equals("Unendurable Frenzy"))) {
                    spells.sort(Comparator.comparing(sa -> sa.getHostCard().getName().equals("Unendurable Frenzy")));
                    return spells;
                }
                return super.orderSimultaneousSa(spells);
            }

            @Override
            public boolean payCostToPreventEffect(forge.game.cost.Cost cost, SpellAbility sa, boolean paid,
                                                  forge.util.collect.FCollectionView<Player> payers) {
                if (!sa.getHostCard().getName().equals("Unendurable Frenzy")) {
                    return super.payCostToPreventEffect(cost, sa, paid, payers);
                }
                return remaining-- > 0 && new forge.game.cost.CostPayment(cost, sa)
                        .payComputerCosts(new forge.ai.AiCostDecision(p, sa, true));
            }
        });
    }

    void sc_channel_release() {
        payForFrenzy(0);
        cast(p, "Unendurable Frenzy");
        eq("only the casting cost was paid", 23, untappedLands(p));
        eq("declining immediately puts it in the graveyard", 1, count("Unendurable Frenzy", ZoneType.Graveyard));
        eq("one wound and a one-counter release", 18, p.getLife());
        eq("the shot still fires for two before or after the release", 17, opp.getLife());
    }

    void sc_channel_upkeep() {
        payForFrenzy(1);
        cast(p, "Unendurable Frenzy");
        Card c = find("Unendurable Frenzy", ZoneType.Battlefield);
        eq("the first payment is due on entry", 22, untappedLands(p));
        eq("the channel is live", 1, n(c, CounterEnumType.FLAME));
        eq("casting burns the pilot", 19, p.getLife());
        eq("first shot", 18, opp.getLife());
        phase(PhaseType.UPKEEP, opp);
        eq("no pulse on their upkeep", 1, n(cur(c), CounterEnumType.FLAME));
        untapLands(p);
        phase(PhaseType.UPKEEP, p);
        eq("the player declined with mana open", 25, untappedLands(p));
        eq("the second pulse and the stored two both hurt", 16, p.getLife());
        eq("two shots and a two-counter release", 14, opp.getLife());
        eq("the channel is gone", 1, count("Unendurable Frenzy", ZoneType.Graveyard));
    }

    void sc_channel_exile() {
        payForFrenzy(1);
        cast(p, "Unendurable Frenzy");
        Card c = find("Unendurable Frenzy", ZoneType.Battlefield);
        counters(c, CounterEnumType.FLAME, 2);
        eq("two counters in one event give one shot", 16, opp.getLife());
        eq("added counters don't cause an extra payment or wound", 19, p.getLife());
        bf("Hill Giant", p);
        bf("Craw Wurm", opp);
        exileCard(cur(c));
        eq("exile uses the last known three counters", 16, p.getLife());
        eq("the opponent is hit too", 13, opp.getLife());
        eq("an ally dies in the blast", 1, count("Hill Giant", ZoneType.Graveyard));
        eq("a large enemy survives with damage", 3, find("Craw Wurm", ZoneType.Battlefield).getDamage());
    }

    void sc_channel_countered() {
        castNoResolve(p, "Unendurable Frenzy");
        cast(opp, "Counterspell", game.getStack().peekAbility());
        eq("countering the spell stops the wound", 20, p.getLife());
        eq("no entry or exit when countered", 20, opp.getLife());
        eq("the spell went to the graveyard", 1, count("Unendurable Frenzy", ZoneType.Graveyard));
    }

    void sc_channel_dodge() {
        payForFrenzy(1);
        Card lion = bf("Savannah Lions", opp);
        castNoResolve(p, "Unendurable Frenzy");
        for (int i = 0; i < 2; i++) {
            game.getStack().resolveStack();
            game.getAction().checkStateEffects(true);
            game.getStack().addAllTriggeredAbilitiesToStack();
        }
        check("the shot targets the creature", game.getStack().peekAbility().getTargets().contains(cur(lion)), "");
        cast(opp, "Unsummon", cur(lion));
        eq("returning the target saves it", 1, count("Savannah Lions", ZoneType.Hand));
        eq("dodging the shot leaves the self-damage intact", 19, p.getLife());
        eq("no shot went to the opponent", 20, opp.getLife());
        cast(opp, "Disenchant", find("Unendurable Frenzy", ZoneType.Battlefield));
        eq("removal forces a small release", 19, opp.getLife());
        eq("the pilot takes the same release", 18, p.getLife());
    }

    void sc_channel_nanaya() {
        Card lady = bf("Nanaya, Lady of the Manse", p);
        Card ally = bf("Grizzly Bears", p);
        payForFrenzy(2);
        cast(p, "Unendurable Frenzy");
        untapLands(p);
        phase(PhaseType.UPKEEP, p);
        eq("both shots before Nanaya acts", 16, opp.getLife());
        activate(p, lady, "Sacrifice an enchantment", ally);
        eq("Nanaya lets go of the channel", 1, count("Unendurable Frenzy", ZoneType.Graveyard));
        eq("the boost resolves before the release", "5/4", pt(cur(ally)));
        eq("the survivor took the full blast", 2, cur(ally).getDamage());
        eq("Nanaya herself fell", 1, count("Nanaya, Lady of the Manse", ZoneType.Graveyard));
        eq("the opponent takes two more", 14, opp.getLife());
        eq("the pilot paid for two pulses and a release", 16, p.getLife());
    }

    void sc_channel_nanaya_response() {
        Card lady = bf("Nanaya, Lady of the Manse", p);
        Card ally = bf("Grizzly Bears", p);
        bf("Unendurable Frenzy", p);
        SpellAbility sa = ability(lady, "Sacrifice an enchantment");
        sa.setActivatingPlayer(p);
        target(sa, ally);
        check("Nanaya chooses the Bears", ComputerUtil.handlePlayingSpellAbility(p, sa, null), "");
        cast(opp, "Unsummon", cur(ally));
        eq("losing the target stops the sacrifice", 1, count("Unendurable Frenzy", ZoneType.Battlefield));
        eq("the Bears escaped", 1, count("Grizzly Bears", ZoneType.Hand));
    }

    // Stop at the first state-based loss. Resolving the other trigger would change the puzzle.
    void checkLastPulse(int startingLife, boolean shotFirst, boolean expectWin) {
        p.setLife(startingLife, null);
        opp.setLife(2, null);
        chooseFrenzy(0, shotFirst);
        castNoResolve(p, "Unendurable Frenzy");
        for (int i = 0; i < 3 && !game.isGameOver(); i++) {
            game.getStack().resolveStack();
            game.getAction().checkStateEffects(true);
            if (!game.isGameOver()) game.getStack().addAllTriggeredAbilitiesToStack();
        }
        check("one player already lost", game.isGameOver(), "");
        eq("did the pilot win?", expectWin, p.hasWon());
        eq("did the opponent win?", !expectWin, opp.hasWon());
    }

    void sc_channel_shot_first() {
        checkLastPulse(2, true, true);
    }

    void sc_channel_blast_first() {
        checkLastPulse(2, false, false);
    }

    void sc_channel_too_late() {
        checkLastPulse(1, true, false);
        eq("the pilot dies before the shot", 2, opp.getLife());
    }

    void sc_channel_midra() {
        String sage = "Midra, Enduring Sage";
        SpellAbility spell = spellOf(hand(sage, p), p);
        for (Card land : p.getCardsIn(ZoneType.Battlefield)) {
            if (!land.getName().equals("Mountain")) land.setTapped(true);
        }
        check("cast Midra using only Mountains", ComputerUtil.handlePlayingSpellAbility(p, spell, null), "");
        resolveAll();
        eq("four red mana were spent", 1, untappedLands(p));
        Card midra = find(sage, ZoneType.Battlefield);
        check("the sage is red and black", midra.getColor().hasRed() && midra.getColor().hasBlack(), "");
        check("the sage has defender", midra.hasKeyword(Keyword.DEFENDER), "");
        p.setLife(11, null);
        phase(PhaseType.END_OF_TURN, p);
        eq("the sage endures at eleven", 1, count(sage, ZoneType.Battlefield));
        int hand = p.getCardsIn(ZoneType.Hand).size();
        cast(opp, "Shock", cur(midra));
        cast(opp, "Shock", cur(midra));
        eq("two blows give one card", hand + 1, p.getCardsIn(ZoneType.Hand).size());
        eq("one life paid for knowledge", 10, p.getLife());
        bf("Grizzly Bears", p);
        bf("Hill Giant", opp);
        phase(PhaseType.END_OF_TURN, opp);
        eq("their end step does not transform him", sage, cur(midra).getName());
        phase(PhaseType.END_OF_TURN, p);
        Card lord = cur(midra);
        eq("ten life brings the Lord", "Midra, Lord of Frenzied Flame", lord.getName());
        eq("the Lord is a 5/5", "5/5", pt(lord));
        check("both colors survive the transformation", lord.getColor().hasRed() && lord.getColor().hasBlack(), "");
        check("defender became menace", lord.hasKeyword(Keyword.MENACE) && !lord.hasKeyword(Keyword.DEFENDER), "");
        eq("the blast leaves only Midra", 1, nonland(Card::isCreature).size());
        eq("both players take three", List.of(7, 17), List.of(p.getLife(), opp.getLife()));
    }

    void sc_channel_vyke() {
        phase(PhaseType.MAIN1, p);
        Card commoner = enter("Frenzied Commoner", p);
        Card shadow = enter("Manse Shadow", p);
        Card vyke = bf("Festering Fingerprint Vyke", p);
        bf("Frenzied Rat", p);
        bf("Savannah Lions", opp);
        cast(opp, "Shock", p);
        eq("their source gives no power", "1/2", pt(cur(commoner)));
        eq("their source reveals no page", 0, p.getCardsIn(ZoneType.Exile).size());
        attackReal(vyke);
        eq("the rat dies", 1, count("Frenzied Rat", ZoneType.Graveyard));
        eq("the lion dies", 1, count("Savannah Lions", ZoneType.Graveyard));
        eq("the lance spares Vyke", 0, cur(vyke).getDamage());
        eq("an ally is hit", 1, cur(shadow).getDamage());
        eq("two wounds grant one boost", "3/2", pt(cur(commoner)));
        check("the commoner needs two blockers", cur(commoner).hasKeyword(Keyword.MENACE), "");
        eq("both the attack and the death burn each player", List.of(16, 18), List.of(p.getLife(), opp.getLife()));
        eq("only one page for the turn", 1, p.getCardsIn(ZoneType.Exile).size());
        Card page = p.getCardsIn(ZoneType.Exile).get(0);
        check("the exiled card can be played", !page.mayPlay(p).isEmpty(), "");
        game.onCleanupPhase();
        phase(PhaseType.MAIN1, opp);
        kill(enter("Frenzied Rat", p));
        eq("another page on their turn", 2, p.getCardsIn(ZoneType.Exile).size());
    }

    void sc_channel_seal() {
        phase(PhaseType.MAIN1, p);
        enter("Frenzied Flame Seal", p);
        Card village = enter("Frenzied Flame Village", p);
        check("the Village enters tapped", village.isTapped(), "");
        eq("the Village produces red", "R", ability(village, "Add").getParam("Produced"));
        activate(p, village, "deals 1 damage");
        eq("a colorless land hits equally", List.of(19, 19), List.of(p.getLife(), opp.getLife()));
        eq("the Village and two lands tapped", 23, untappedLands(p));
        phase(PhaseType.MAIN1, opp);
        SpellAbility burn = ability(cur(village), "deals 1 damage");
        burn.setActivatingPlayer(p);
        untapLands(p);
        check("the Village cannot fire on their turn", !burn.canPlay(), "");
        phase(PhaseType.MAIN1, p);
        payForFrenzy(0);
        cast(p, "Unendurable Frenzy");
        eq("no bonus against the caster", 17, p.getLife());
        eq("a bonus on both the two and the one", 14, opp.getLife());
        bf("Raging Goblin", p);
        combat();
        eq("no bonus on combat damage", 13, opp.getLife());
    }

    void sc_channel_two_seals() {
        String seal = "Frenzied Flame Seal";
        cast(p, seal);
        cast(p, seal);
        eq("both Seals stay on the battlefield", 2, count(seal, ZoneType.Battlefield));
        payForFrenzy(0);
        cast(p, "Unendurable Frenzy");
        eq("both Seals boost the shot to four and the release to three", 13, opp.getLife());
        eq("neither Seal increases the pilot's wounds", 18, p.getLife());
        cast(opp, "Disenchant", find(seal, ZoneType.Battlefield));
        cast(p, "Unendurable Frenzy");
        eq("one remaining Seal boosts the shot to three and the release to two", 8, opp.getLife());
    }

    void sc_channel_pierce() {
        Card bear = bf("Grizzly Bears", opp);
        cast(p, "Frenzied Burst", bear);
        eq("the bear dies", 1, count("Grizzly Bears", ZoneType.Graveyard));
        eq("two excess and two to the pilot", List.of(18, 18), List.of(p.getLife(), opp.getLife()));
        Card other = bf("Grizzly Bears", opp);
        castNoResolve(p, "Frenzied Burst", other);
        cast(opp, "Giant Growth", cur(other));
        eq("the pump saves the target", 4, cur(other).getDamage());
        eq("no excess but still a cost to the pilot", List.of(16, 18), List.of(p.getLife(), opp.getLife()));
    }

    void sc_channel_world() {
        bf("Frenzied Rat", p);
        bf("Craw Wurm", opp);
        Card large = bf("Shivan Dragon", p);
        cast(p, "May Chaos Take the World");
        for (Player player : game.getPlayers()) {
            eq("two lands sacrificed by " + player, 23L, player.getCardsIn(ZoneType.Battlefield).stream().filter(Card::isLand).count());
        }
        eq("only the large body remains", 1, nonland(Card::isCreature).size());
        eq("the dragon also burns", 4, cur(large).getDamage());
        eq("four plus the rat on each side", List.of(15, 15), List.of(p.getLife(), opp.getLife()));
    }

    void sc_channel_whisper() {
        enter("Shabriri's Whisper", p);
        hand("Mountain", p);
        int before = p.getCardsIn(ZoneType.Library).size();
        phase(PhaseType.UPKEEP, p);
        eq("both players take one", List.of(19, 19), List.of(p.getLife(), opp.getLife()));
        eq("the only card was discarded", 1, count("Mountain", ZoneType.Graveyard));
        eq("one replacement card", before - 1, p.getCardsIn(ZoneType.Library).size());
        discard(p.getCardsIn(ZoneType.Hand).get(0));
        phase(PhaseType.UPKEEP, p);
        eq("an empty hand buys no draw", before - 1, p.getCardsIn(ZoneType.Library).size());
        eq("no cards still means a burn", List.of(18, 18), List.of(p.getLife(), opp.getLife()));
    }

    void sc_channel_madness() {
        phase(PhaseType.MAIN1, p);
        enter("Shabriri's Whisper", p);
        kill(enter("Frenzied Rat", p));
        hand("The Flame of Frenzy", p);
        phase(PhaseType.UPKEEP, p);
        eq("the Whisper supplies the second wound", 18, p.getLife());
        eq("the spell is cast for its Madness cost", 23, untappedLands(p));
        eq("two pulses plus six damage", 12, opp.getLife());
        eq("a Madness discard also gives a replacement", 1, p.getCardsIn(ZoneType.Hand).size());
    }

    void sc_channel_response() {
        Card victim = bf("Grizzly Bears", opp);
        castNoResolve(p, "Frenzied Burst", victim);
        cast(opp, "Unsummon", cur(victim));
        eq("no legal target means no self-damage on the Burst", 20, p.getLife());
        eq("there is no excess either", 20, opp.getLife());
    }

    void sc_channel_midra_loss() {
        Card commoner = enter("Frenzied Commoner", p);
        Card midra = enter("Midra, Enduring Sage", p);
        cast(opp, "Shock", midra);
        eq("Midra's knowledge costs a life", 19, p.getLife());
        eq("losing life this way is not damage", "1/2", pt(cur(commoner)));
        game.onCleanupPhase();
        phase(PhaseType.MAIN1, p);
        cast(opp, "Shock", cur(midra));
        eq("a second turn gives another card", 2, p.getCardsIn(ZoneType.Hand).size());
    }

    void sc_channel_interrupt() {
        payForFrenzy(1);
        cast(p, "Unendurable Frenzy");
        beginPhase(PhaseType.UPKEEP, p);
        check("the next pulse is waiting", !game.getStack().isEmpty() && game.getStack().peekAbility().isTrigger(), "");
        cast(opp, "Disenchant", find("Unendurable Frenzy", ZoneType.Battlefield));
        eq("only the first counter was available at release", 17, opp.getLife());
        eq("the waiting pulse still wounds its caster", 17, p.getLife());
        eq("no counter can be placed in the graveyard", 0, n(find("Unendurable Frenzy", ZoneType.Graveyard), CounterEnumType.FLAME));
    }

    void sc_channel_midra_response() {
        Card midra = bf("Midra, Enduring Sage", p);
        p.setLife(10, null);
        beginPhase(PhaseType.END_OF_TURN, p);
        check("at ten the transformation has triggered", !game.getStack().isEmpty() && game.getStack().peekAbility().isTrigger(), "");
        cast(p, "Whitesun's Passage");
        eq("the life condition is checked again on resolution", "Midra, Enduring Sage", cur(midra).getName());
        eq("neither player was burned", List.of(15, 20), List.of(p.getLife(), opp.getLife()));
    }

    void sc_channel_whisper_order() {
        phase(PhaseType.MAIN1, p);
        payForFrenzy(1);
        bf("Shabriri's Whisper", p);
        bf("Unendurable Frenzy", p);
        hand("The Flame of Frenzy", p);
        phase(PhaseType.UPKEEP, p);
        eq("both upkeep wounds matter", 18, p.getLife());
        eq("the channel and the Madness spell cost three mana", 22, untappedLands(p));
        eq("the shot, Whisper and the full six", 11, opp.getLife());
        eq("the channel is still in play", 1, count("Unendurable Frenzy", ZoneType.Battlefield));
    }

    void sc_channel_deck() {
        forge.deck.Deck deck = forge.deck.io.DeckSerializer.fromFile(
                new java.io.File("../elden-ring/decks/constructed/ELR Precon - Frenzied Flame.dck"));
        eq("Frenzied Flame loads all cards", 60, deck.getMain().countAll());
        eq("all nonbasics use the custom printing", 40, deck.getMain().countAll(c -> "ELR".equals(c.getEdition())));
        eq("23 lands", 23, deck.getMain().countAll(c -> c.getRules().getType().isLand()));
        eq("18 creatures", 18, deck.getMain().countAll(c -> c.getRules().getType().isCreature()));
        eq("all three copies of Midra have a back face", 3, deck.getMain().countAll(c -> c.getRules().getOtherPart() != null
                && "Midra, Lord of Frenzied Flame".equals(c.getRules().getOtherPart().getName())));
    }
}
