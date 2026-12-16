# Matchup matrix of the ELR precons

`matrix.py` lets every precon in `elden-ring/decks/constructed/` play against every other one (Forge AI
against itself) and keeps a results page up to date while it runs. A pairing is unordered: Raya Lucaria
vs Volcano Manor is played once, with the seats swapped from run to run. Only Python 3 (standard
library), Java 17+ and Maven are needed.

## How to run it

Use a checkout of its own, so the Forge you play with is not touched (the sims use a private Forge
profile in `runs/<id>/work/` and `build` installs nothing into `~/.m2`):

    cd ~/Projects/Private/forge
    git fetch origin <branch> && git worktree add ../forge-matrix <branch>
    cd ../forge-matrix
    python3 elden-ring/matrix/matrix.py build                       # once, about 5-10 minutes
    caffeinate -i python3 elden-ring/matrix/matrix.py run --id 2026-12-16 --jobs 4 --push

- `--games 100 --run-size 25` (defaults): 100 games per pairing in sim processes ("runs") of 25 games.
  12 decks = 66 pairings = 264 runs = 6,600 games.
- `--jobs N`: sims at the same time. One sim uses one core fully. The default is half the cores; the
  sims run at low priority (`--nice 10`) and take up to 1.5 GB each (`--heap`).
- `--push`: after every run, commit the result files and push them to the current branch, so
  `runs/<id>/RESULTS.md` on GitHub is the live view (also on a phone).
- `--decks Raya Volcano Astel`: only these decks. `--limit 8`: stop after 8 runs (trial).
- The order is round by round: every pairing gets its first 25 games before any gets its second 25,
  so a rough matrix of everything exists after a quarter of the time.
- Stop it with Ctrl-C whenever you like. The same command continues: runs whose records exist are
  skipped, the deck lists of the first start (`runs/<id>/decks/`) are used again.

Time: a run of 25 games takes between 1.5 and 8 minutes on one core, depending on the pairing (board
stalls such as Haligtree vs Starscourge are slow; a game is stopped as a draw after `--clock 120`
seconds). The cloud container (4 cores, `--jobs 4`) needs about 4.5 hours for the 264 runs.

## What it writes

Everything is in `elden-ring/matrix/runs/<id>/`:

| File | Content |
|---|---|
| `RESULTS.md` | the live page: progress, ranking, matrix, lopsided pairings, draws and errors |
| `summary.json` | the same numbers for machines: per deck and per pairing |
| `games/<a>__<b>.r<k>.jsonl.gz` | one JSON record per game of run k: winner, who started, turns, mulligans, final life, cards seen, damage per source and every play (`events`) |
| `raw/<a>__<b>.r<k>.log.gz` | the complete Forge log of the run |
| `decks/` | the tested lists |
| `meta.json` | decks, sizes, Forge commit, problems of single runs |
| `CARDS.md`, `cards.json` | written by `matrix.py cards` |

An event in a game record is `[log line, turn, phase, own turn (1/0), deck (index in "decks"), kind,
card, targets]` with kind `cast`, `activated`, `triggered` or `land` and the phases UT UP DR M1 BC DA DB
FS CD EC M2 ET CL. `seen` lists every card of a deck that left its library, with the zone it was in at
the end (`Card@Hand`); it comes from the `SEEN|` line that `SimulateMatch` prints after each game
(a log-only addition on this branch, the stock log does not show draws).

## Reading the matrix

- A cell is the win rate of the row deck against the column deck. Draws and timeouts are left out.
- With 100 games a single pairing is only exact to about ±10 points. Bold cells are those whose 95 %
  range does not include 50. The overall rate of a deck (1,100 games) is exact to about ±3 points.
- The numbers measure the decks as the Forge AI plays them. Before a card or a deck is called weak,
  check how the AI uses its cards (next section).

## Checking single cards

    python3 elden-ring/matrix/matrix.py cards --id 2026-12-16
    python3 elden-ring/matrix/matrix.py fragments --id 2026-12-16 --card "Altar of Eiglay" --kind activated -n 8

`cards` counts per card how often it was seen, played, activated and triggered, how many copies were
stuck in hand, in whose turn and in which phase it was used and the win rate with and without it, and
flags the suspicious ones (rarely played, stuck in hand, never does anything, activated in the own
upkeep). `fragments` prints random excerpts of the raw logs around the events of one card (mana and
phase lines removed), which is enough to judge whether the AI plays it sensibly. Read fragments for the
flagged cards and for the mechanic cards of every deck; all games cannot be read.

Verdicts worth separating: *plays correctly*; *the AI plays it badly* (its numbers say little, an
`AI:` hint in the script may help); *script suspicious* (the card may be implemented wrongly).

## Other commands

- `matrix.py report --id X`: rebuild `summary.json` and `RESULTS.md` from the game records.
- `matrix.py reparse --id X`: rebuild the game records from the raw logs after a parser change.

## Before a new matrix

1. Bring all deck branches onto one branch (conflicts are usual in `sync-manifest.json`, the edition
   file and `scenarios/ElrScenarios.java`: keep both sides; token lists in the scenario file are single
   lines that need both entries).
2. `./scenarios/run.sh` must pass, then `matrix.py run --id trial --limit 4` as a smoke test (delete
   `runs/trial` afterwards).
3. Start the real run under a new `--id` and note the commit that `RESULTS.md` shows.
