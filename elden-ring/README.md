# Elden Ring custom set for Forge

Source of truth for the Elden Ring cards (designed in the Elden Ring MTG design tool) as Forge content.

- `custom/cards/elr/` card scripts, one file per card
- `custom/editions/Elden Ring Set.txt` the edition (code `ELR`, type Custom)
- `custom/pics/ELR/` rendered card images, named `<Card Name>.fullborder.png`
- `decks/constructed/`, `decks/commander/` test decks

`./install.sh` symlinks all of this into the local Forge user and cache folders and turns on
"allow custom cards in decks". `./run-forge.sh` builds if needed, installs, and starts the desktop client.
Add `--rebuild` after Java changes. Card script edits only need a Forge restart.

Headless check that a deck loads and plays (AI vs AI):

    ./run-forge.sh sim -d "elden-ring/ELR Test - Skeleton Sacrifice.dck" "elden-ring/ELR Test - Skeleton Sacrifice.dck" -n 1
    ./run-forge.sh sim -d "elden-ring/ELR Test - Ayara Skeletons.dck" "elden-ring/ELR Test - Ayara Skeletons.dck" -f commander -n 1

## Syncing with the design tool

`sync.py` reads the tool's public API and keeps `sync-manifest.json`, which maps each tool card (slug, ids)
to its Forge script and records the tool revision the script was written against.

    ./sync.py status          # what changed in the tool since the last sync
    ./sync.py add <slug>      # start tracking a card: script skeleton, image, edition entry
    ./sync.py pull            # update tracked cards to the tool's current revision
    ./sync.py show <slug>     # text changes a script still has to catch up with
    ./sync.py done <slug>     # abilities reviewed for the pulled revision

A revision that only touches art, notes or credits is a cosmetic change and is applied fully by `pull`.
A revision that changes name, cost, types, text or P/T rewrites those lines of the script and flags the
card as "needs script" until the ability lines (K:, T:, A:, S:, R:, SVar:) are checked and `done` is run.
Cards whose text is only plain keywords are scripted completely by `add`. New subtypes are declared in the
edition file automatically. Images are downloaded into `custom/pics/` and are not committed.

Custom mechanics are scripted as ordinary triggers/abilities with a `Named$` tag
(for example `Named$ LivesInDeath`) so other cards can refer to them without engine changes.
