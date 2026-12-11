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

Custom mechanics are scripted as ordinary triggers/abilities with a `Named$` tag
(for example `Named$ LivesInDeath`) so other cards can refer to them without engine changes.
