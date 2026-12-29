# Elden Ring custom set for Forge

The Elden Ring MTG Set Design tool is the source of truth for card designs. MTG Cube Editor
holds the approved precon lists. This fork's `master` branch holds the Forge implementations.

- `custom/cards/elr/` card scripts, one file per card
- `custom/editions/Elden Ring Set.txt` the edition (code `ELR`, type Custom)
- `custom/tokens/elr/` token scripts, used by cards through `TokenScript$ <file name>`
- `custom/pics/ELR/` rendered card images, named `<Card Name>.fullborder.png` (downloaded, not committed)
- `custom/pics/ELR/helpers/<slug>/` rules reference images, named `front.png` and optionally `back.png` (downloaded)
- `custom/tokenpics/ELR/` rendered token images, named `<collector number>_<token script>.png` (downloaded)
- `decks/constructed/` holds the 60-card precons (`ELR Precon - <name>.dck`). The decks include Volcano Manor, Raya Lucaria, Mohgwyn Dynasty, Astel Starfall, Night of the Black Knives, Starscourge, Haligtree Sanctuary, Omen King's Vigil, Glintstone Academy, Scarlet Rot, Dragon Cult, Prince of Death, [Spirit Tuning](decks/constructed/ELR%20Precon%20-%20Spirit%20Tuning.dck) and the three Frenzied Flame lists below.
- `decks/commander/` is empty for now (the earlier `ELR Test - ...` decks were removed, see git history)
- `scenarios/` scripted checks of single cards against the real engine

`./install.sh` symlinks all of this into the local Forge user and cache folders and turns on
"allow custom cards in decks". `./run-forge.sh` builds if needed, installs, and starts the desktop client.
`./run-web.sh` does the same for [MostCromulent's browser UI](../forge-gui-web/README.md)
and prints a link for that session. Guests need a network route to the host.
Add `--rebuild` after Java changes. Card script edits only need a Forge restart.

**Spirit Tuning** uses artifact Ashes. The first +1/+1 counter from any source wakes an Ash.
Apply its printed base stats, keep the artifact type and turn on the abilities under 1+.
Removing the last counter reverses the change. The Spirit Ashes activation itself requires
zero +1/+1 counters and sorcery timing. Omen King's Vigil retains its graveyard ability.

The three **Frenzied Flame** prototypes use the same numbering as the Cube Editor. Each is a separate deck.

- [Frenzied Flame](decks/constructed/ELR%20Precon%20-%20Frenzied%20Flame.dck) · **One More Pulse**. Hold [Unendurable Frenzy](https://elden.tomtommytom.com/cards/#card=unendurable-frenzy) for another shot or release the stored damage. Mountains can cast every spell, including Midra.
- [Frenzied Flame #2](decks/constructed/ELR%20Precon%20-%20Frenzied%20Flame%20%232.dck) · **The Great Caravan**. Cycle nomads, spend life to activate Frenzy and bring the buried caravan back for one attack with [Kalé](https://elden.tomtommytom.com/cards/#card=kale-voice-of-the-caravan).
- [Frenzied Flame #3](decks/constructed/ELR%20Precon%20-%20Frenzied%20Flame%20%233.dck) · **The One Great**. Follow [Hyetta](https://elden.tomtommytom.com/cards/#card=hyetta-lightseeker) as both libraries shrink. Choose who draws first or win through Embrace of the Three Fingers.

Headless check that a deck loads and plays (AI vs AI):

    ./run-forge.sh sim -d "elden-ring/ELR Precon - Volcano Manor.dck" "elden-ring/ELR Precon - Raya Lucaria.dck" -n 1

For a whole playtest of one precon against the others (win rates, card usage, one log per game), use
`.claude/skills/elr-precon-deck/scripts/playtest.py "<deck>"`. The skill next to it describes how a precon is made.
For all precons against each other (matchup matrix, live results page, per-card checks) see `matrix/README.md`.

## Syncing with the design tool

`sync.py` reads the tool's public API and keeps `sync-manifest.json`, which records the synced revision
of each card and maps playable cards and tokens to their Forge scripts.

Rules helpers such as Rot Counters and Boss Encounter use the same `add` and `pull` commands.
They sync as reference images only. They never receive a script, an edition entry or a deck slot.

For one card, read its live design and history first. If the design already changed, sync that
revision directly. For a new design change, save it in the tool with a reason before syncing.

Do not use AI-generated card art. Prefer an in-game Elden Ring screenshot when a card needs art.
Keep the source and credit in the design tool and check the cropped image before syncing.

Run the following commands from `elden-ring/` as appropriate.

    ./sync.py status          # what changed in the tool since the last sync
    ./sync.py add <slug>      # start tracking a card: script skeleton, image, edition entry
    ./sync.py pull <slug>     # refresh one tracked card
    ./sync.py pull            # update tracked cards to the tool's current revision
    ./sync.py show <slug>     # text changes a script still has to catch up with
    ./sync.py done <slug>     # abilities reviewed for the pulled revision
    ./sync.py skip <slug> <reason>   # deliberately not implemented for now
    ./sync.py unskip <slug>          # take that mark back

A skipped card is listed as "skipped" with its reason instead of "not in Forge", and `status` says when the
tool card has changed since it was skipped. `add` refuses a skipped card until `unskip`.

A revision that only touches art, notes or credits is a cosmetic change and is applied fully by `pull`.
A revision that changes name, cost, types, text or P/T rewrites those lines of the script and flags the
card as "needs script". Use `show` to see the pending changes, update the ability lines (K:, T:, A:,
S:, R:, SVar:) and check affected decks and scenarios. Run `done` after verification and recheck
`status` against the live tool. Commit the script, manifest, edition and any deck or test changes together.
Cards whose text is only plain keywords are scripted completely by `add`. New subtypes are declared in the
edition file automatically. Images are downloaded into `custom/pics/` and are not committed.

The renderer can update a picture without changing the card revision. After a rerender,
`./sync.py status` reports `image pending` for missing, stale or invalid pictures. Use
`./sync.py pull <slug>` to refresh them. If a render is still pending and the tool returns
an SVG placeholder, Forge keeps the previous PNG and retries on the next pull.
Run `python3 -m unittest test_sync` here to check the image sync offline.

Cards of the design pool that are in no set yet (the tool lists them under `set:elden`) are tracked as well.
They go into the same Forge edition with numbers from 901 on, kept stable in the manifest (`forge_number`).

Tokens that are cards in the tool (Glintblade) are tracked like cards: `./sync.py add glintblade` writes
`custom/tokens/elr/glintblade.txt`, downloads the picture and lists the token in the edition file.
Human Serpent and the X/X Serpent are tracked the same way (`human-serpent-token`, `serpent-token-variable`).
Tokens that only exist as text on a card (Wolf Spirit, Fingercreeper, Serosh) have hand-written scripts in the same
folder (`w_1_1_wolf_spirit.txt`, `c_1_1_fingercreeper_cantblock.txt`, `serosh.txt`); their new subtypes are picked up
for the edition file as well. Blood and Treasure use Forge's own token scripts.

Custom mechanics are scripted as ordinary triggers/abilities with a `Named$` tag
(for example `Named$ LivesInDeath`) so other cards can refer to them without engine changes.
Cards with Lives in Death also carry the marker line `K:Lives in Death`, so other cards can find them
(`Creature.withLives in Death`, used by Tibia Mariner).
Frenzy is an ability word and is scripted per card (`Count$LifeYouLostThisTurn` GE2).
Grace is an ability word too (`Count$LifeYouGainedThisTurn` GE1, triggers tagged `Named$ Grace`); its Crimson Tear token carries `SVar:AITapDown` so the AI sips it at once.

## Engine changes

The cards use Forge's existing scripting. The desktop simulator adds a `SEEN|` log line for
[matchup analysis](matrix/README.md).

## Checking cards

    ./scenarios/run.sh                 # all scenarios, prints "N passed, M failed"
    ./scenarios/run.sh shabriri mohg   # single scenarios, with the game log

`scenarios/ElrScenarios.java` first loads every ELR card and token, then sets up small board states and lets
the engine resolve them (Shabriri's return as a copy, Varré's second life loss, the Sagas, Class levels ...).
Players are AI controlled, so "you may" choices are made by the AI. For whole games use the sim mode above
with the `ELR Precon - ...` decks.

Challenge (the Starscourge keyword, provoke under another name) is scripted as an attack trigger with
`MustBlock` + `Untap` and the tag `Named$ Challenge` instead of `K:Provoke`, so the card shows "Challenge".
