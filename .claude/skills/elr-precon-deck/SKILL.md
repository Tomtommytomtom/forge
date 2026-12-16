---
name: elr-precon-deck
description: Design, build, playtest and refine a whole 60-card Elden Ring precon deck together with Tom, from the first theme idea to a balanced deck he can play in Forge. Use it whenever Tom wants a new Elden Ring deck or precon ("lass uns ein Deck zu Caelid machen", "neues Precon", "build a deck around Malenia"), and also when he wants to rework, rebalance, playtest or sim an existing ELR precon, read its game logs, or asks why a precon wins or loses too much. For a single card without a deck around it, use elr-new-card.
---

# Elden Ring precon deck

The goal is a deck that tells its Elden Ring story, plays well against the other precons, and that Tom likes. Tom decides, you prepare: research, propose, build, measure, and come back with something concrete to react to. Reply to Tom in German. Everything you write into the tools or the repo is English; leave existing German entries as they are.

## Where things live

| Place | Connector or path | Holds |
|---|---|---|
| **Design library** | connector "Elden Ring MTG Set" (tools like `get_design_context`, `search_cards`, `create_card`) | Source of truth for lore subjects, design concepts, custom mechanics and every card's text, cost and art |
| **Cube tool** | connector "cube" (`list_cubes`, `change_list`, `update_primer`) | The deck list as Tom sees and edits it, plus the deck's primer |
| **Forge** | repo `Tomtommytomtom/forge`, folder `elden-ring/` (read its `README.md`) | Card scripts, `decks/constructed/*.dck`, playtests |

Most ideas, characters and design work already exist in the design library, so read it before inventing anything. It is also where new thinking goes: if a decision stays only in the chat, the next session will propose the rejected version again.

When places disagree, the design library wins for what a card says and the cube tool wins for the list. Tom edits both directly in their UIs, so re-read them at the start of each round instead of trusting what you remember.

**New deck:** go through the steps in order. **Existing deck** ("wins too much", "look at the logs", "make it better"): start at step 6, then 7.

## 1. Read first

1. **The deck's blueprint.** `search_subjects` with `type:deck_plan`, and again with `precon`, because some are typed differently. A blueprint collects the planned cast, open decisions and notes for a deck; Tom has several that are not built yet. Read it with `get_design_context` (`format: "markdown"`). Other unbuilt blueprints also count when you check that decks do not overlap.
2. **The theme.** `get_design_context` for its main subject, then follow the relationships from there. Free-text searches for short words return a hundred kilobytes ("rot" also matches "brother"), so use tags and a `limit`.
3. **Ideas and cards.** `search_design_concepts` for everything that is not `handed_off`, including `rejected` ones for their reasons. `search_cards` for finished cards. Take cost, colours and text from the card, never from its concept, as they can differ. For a possible face card also read `card_history` and check that the planned colours can cast it.
4. **Mechanics.** `search_mechanics`; `examples` and `openQuestions` often already hold half the deck. If two mechanics compete for the same job, that is a question for Tom.
5. **Rules of the set.** `search_guidelines`, then `get_guideline` for those that touch the theme or colours (for example, only white makes Glintblades). Use the colour pie cheat sheet when you write the card table.
6. **The other precons.** The `.dck` files in `elden-ring/decks/constructed/` on the newest Elden Ring branch (see step 5); their `Description` gives colours, plan and face card. The new deck should play differently from them.

If a connector is missing, say so before starting. Do not rebuild its content from memory.

## 2. Brainstorm with Tom

Start with directions, not a finished list: two or three, each with its fantasy, colours, how it wins, face card and what makes it different from the existing precons. Say which one you would pick and why. Before you pitch a mechanic, check quickly whether Forge can do it (a similar script in `forge-gui/res/cardsfolder/`, the counter type, no new game rule) and whether its AI could play it, because the playtests depend on both. Name the risk in the pitch.

Keep this first message short enough for a phone, with at most three questions, then wait for his answer.

Once he picks one, propose the whole deck as a table (copies, card, cost, text, role; mark each card as existing, changed or new). He judges a deck by how its cards work together, so single cards in isolation are hard for him to rate. A list that works usually has:

- 60 cards, about 24 lands, at most 4 copies; the face card as a 2- or 3-of.
- A mechanic with enough enablers and payoffs, and some cards that are both. Payoffs alone do nothing.
- Plays on turns 2 and 3, some interaction, and a clear way to end the game.
- For two colours, two different duals as 4-ofs. With only one, the Astel deck won 23% of the games in which it did not draw it.
- Mostly ELR cards. Real Magic cards are fine where they do a plain job, such as Blood Crypt in Mohgwyn Dynasty.

Watch for effects that repeat for free every turn (bounce, fight, removal, card draw). "Triggers only once each turn" and a body that risks something in the fight were both needed in the Astel deck.

Go back and forth until he agrees. Ask about open decisions with options and a recommendation, a few at a time. Create nothing before he has agreed to the cards; agreement to a direction is not agreement to card texts.

## 3. Write it into the design library

1. Keep the blueprint current: direction, cast, plan, Tom's decisions, and directions he turned down with his reason, as decision notes (`add_research_note`). If the deck has none, create it as a subject of type `deck_plan` once he has picked a direction.
2. `upsert_subject` for things that are missing, with sources. Add findings as research notes rather than overwriting descriptions.
3. `upsert_custom_mechanic` for a new mechanic: rules concept, intent, examples, open questions.
4. `upsert_design_concept` for each new card idea (what it represents, thesis, colours; no costs or rules text at this stage).
5. The cards: follow the `elr-new-card` skill for each (card, art, Forge script). Pass `concepts` to `create_card`, so the concept becomes `handed_off`. In the `reason`, name the deck, the card's role and that Tom approved it, with the date.
6. Rejected ideas: `set_concept_status` `rejected` with the reason.

Before changing an existing card, read `card_history` and check which other precons play it (`grep -l "<Card Name>" elden-ring/decks/constructed/*.dck`). An oddity is often deliberate, and a nerf for one deck hits all of them.

Final card pictures are rendered in Tom's browser. `render_status` lists the stale ones; ask him to re-render them in the tool, then `sync.py pull` fetches them.

## 4. Save the list in the cube tool

The list is a `constructed` list with 60 cards in the folder "ELden Ring Forge Decks" (spelled like that). Names can differ from Forge: Astel Starfall was first saved as "Simic Precon". `list_cubes` returns all of Tom's decks, so pick by kind and cards. Look in the connector's current tools for one that creates lists or precons, because Tom is extending the tool. If there is none, ask him to create an empty constructed list and continue with Forge meanwhile.

- Once Tom has approved the list, enter it with `change_list`, with a short role note on every card. For ideas he has not decided on, use `propose_changes`.
- Fill the primer with `update_primer`: plan, how it wins, key cards, agreements with Tom, playtest results. It replaces the whole document, so read it first. New lists only contain a template.
- Check `get_list_stats` for size, curve and whether the mana sources match the costs.

## 5. Build it in Forge

1. Work on the session's own branch, started from the newest branch with Elden Ring work (`git fetch`, then compare the latest commits that touch `elden-ring/`). Older branches lack some precons, so a wrong start loses decks.
2. Write `elden-ring/decks/constructed/ELR Precon - <Name>.dck`. Copy the format of an existing one: `Name`, `Description` with plan and face card, and `|ELR` after every ELR card.
3. `./sync.py status` should show every card of the deck as in sync. After a change in the design library: `./sync.py pull <slug>`, adapt the ability lines, `./sync.py done <slug>`.
4. Add scenarios to `scenarios/ElrScenarios.java` for new mechanics and anything tricky, and run `./scenarios/run.sh`. An AI game does not tell you that a trigger silently did nothing.
5. If a card cannot be scripted exactly, tell Tom what differs and let him choose between an approximation, a new wording and an engine change.

Compare the `.dck` with `export_list` before playtesting and again at the end. Two lists that drifted apart mean that you tested a deck Tom does not have.

## 6. Playtest

`scripts/playtest.py` is in this skill's folder. Run it from inside the Forge checkout:

    <skill folder>/scripts/playtest.py "Astel Starfall"          # 30 games against each other precon
    <skill folder>/scripts/playtest.py "Astel Starfall" -n 60 --vs "Volcano Manor"

Every run goes to its own folder under `~/elr-playtests/`: `summary.md` (per opponent: win rate with its range of chance, land problems, and what every card of **both** decks did), `games/` with one condensed log per game, `raw/` with the complete logs, and `decks/` with the lists that were tested. With Forge already built, 90 games took a little over two minutes on Tom's Mac. Stop at once if the summary says INVALID: Forge leaves out cards it does not know and plays on without them.

Look up earlier results first (primer, blueprint, card reasons, `git log -- elden-ring`). If the cards have not changed since, count both runs together. The same Astel list scored 58% and 77% against Volcano Manor in two runs.

**Reading the numbers.** 30 games only separate big differences: 50% can really be 33 or 67%. Use about 60 games per opponent before calling a small change a success. Overall 45-55% is on par with the other precons and 40-60% per matchup is fine; beyond about 65% or below 35%, look for a cause. If the range of chance still reaches into the fine zone, play more games before changing cards. Tom may like a deck that is a bit stronger (he left Astel Starfall at 55%), so report it and let him decide.

**Reading the logs.** The numbers say that something is wrong, the logs say what. Read at least five games of the matchup in question. If the deck loses too much, mostly losses; if it wins too much, mostly wins; and always one or two of the other kind. File names carry result and length. For each game, note the round it was decided and by which card. Look for:

- either deck stuck on lands or colours
- the mechanic: how often did it trigger, and did it matter
- a card that decides games: compare its win rate when used and when not used, in the same matchup
- what one side did that the other had no answer to

Hands and draws are not logged, so a card that never shows up may have been stuck or never drawn. For the exact step of a play, use the raw log. Trust the `Damage:` lines over the text in `Resolve Stack:` lines, which can list effects whose condition was not met.

**What the AI cannot tell you.** Both sides are played by Forge's AI. It plays creatures and simple removal well, but handles optional costs, combos, timing and held-up instants badly. This counts for **both** decks: a lopsided result can simply mean that the AI misplays the opponent. Against Astel, Volcano Manor's AI cast Magma Shot before combat for 2 instead of 3 damage and hardly ever used Altar of Eiglay. So check in the logs whether the AI used a card sensibly before judging it. Sometimes the script can help the AI; look at how real cards with a similar effect are scripted (`AILogic$`, `SVar:PlayMain1`, `AIPreference`). A deck that needs skill will do better in Tom's hands than in the table.

## 7. Iterate with Tom

Report to him in this shape, short enough to read on the phone:

1. Win rate against each precon, with the number of games.
2. The two or three causes you found, each with an example from a log.
3. Proposed changes with the reason, best one first.
4. What you need him to decide.

First ask which side the cause is on: a script or AI problem comes before any deck change, and sometimes the other deck is the one to fix. Then prefer the smallest change that addresses the cause: first copies, then lands, then numbers on a card, then its text, and a new card last. Change one thing (or one connected group) per round, otherwise you cannot tell what helped. Quick experiments with copies in the `.dck` and script fixes that leave the card text alone need no approval if you report them; changed cards and changed final lists do.

After his decision, update every place in the same round:

- design library: `update_card`, with the numbers and his decision in the `reason` ("won 80% against Volcano Manor, Tom: at most 4/4")
- cube tool: `change_list`, and the result with date and number of games in the primer
- Forge: `sync.py pull`, script, `done`, `.dck`, commit

Then playtest again, including the other precons if a shared card changed. Stop when the deck is in range and Tom is happy with how it plays. His own games count more than the AI's: ask how it felt, and take "macht keinen Spaß" as a finding even at 50%.

## 8. Hand it over

A deck is finished when Tom can play it on his Mac, and he wants that for every deck without asking.

- Commit and push to the session branch. Say in the commit what changed and what the playtests showed.
- **On his Mac** (local checkout): fast-forward the branch he plays from, then `./sync.py pull` (pictures are not in git) and `./install.sh`. If the checkout has changes of his or cannot be fast-forwarded, stop and tell him. Then check with one game that the deck loads.
- **In a cloud session** you cannot reach his Mac. Ask the project's assistant or a session on the Mac to do this, and name the branch and commit.
- Forge reads cards only at start, so tell him to restart it. Do not stop a running Forge yourself; he may be in a game.

Finish with a short message: deck name, plan in one sentence, win rates, where it is installed, and what is still open (stand-in art, missing renders, approximated cards, untested changes).
