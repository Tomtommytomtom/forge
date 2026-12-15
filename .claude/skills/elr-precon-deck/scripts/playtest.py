#!/usr/bin/env python3
"""Play one ELR precon against the other precons (AI vs AI) and summarise the logs.

Run it anywhere inside a Forge checkout that has elden-ring/run-forge.sh:

  playtest.py "Astel Starfall"                  30 games against every other ELR precon
  playtest.py "Astel Starfall" -n 60            more games per opponent
  playtest.py "Astel Starfall" --vs "Volcano"   only opponents whose name contains this
  playtest.py "Astel Starfall" --vs self        mirror match
  playtest.py --report <folder>                 summarise an earlier run again

Writes one condensed log per game (games/), named after result and length, the complete logs
(raw/), the tested lists (decks/) and summary.md into <out>/<deck>-<time>/. Only the standard library is used.
"""
import argparse
import collections
import datetime
import math
import os
import re
import shutil
import subprocess
import sys

RESULT = re.compile(r"^Game Result: Game (\d+) ended in (?:a Draw!|\d+ ms\. (.*) has won!)")
PLAYER = r"Ai\(%d\)-.*?"
PROBLEM = re.compile(r"exception|stackoverflow|could not load deck|unsupported card|^\s+at forge\.|Illegal parameter", re.I)


def repo_root():
    here = os.getcwd()
    while here != os.path.dirname(here):
        if os.path.exists(os.path.join(here, "elden-ring", "run-forge.sh")):
            return here
        here = os.path.dirname(here)
    sys.exit("not inside a Forge checkout with elden-ring/run-forge.sh")


def find_deck(decks, name):
    hits = [d for d in decks if d == name] or [d for d in decks if name.lower() in d.lower()]
    if len(hits) != 1:
        sys.exit("deck %r matches %s; available: %s" % (name, hits or "nothing", ", ".join(decks)))
    return hits[0]


def main_deck(path):
    """Card name -> copies in the main deck."""
    cards, section = collections.OrderedDict(), ""
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            line = line.strip()
            if line.startswith("["):
                section = line.lower()
            elif section == "[main]":
                match = re.match(r"(\d+)\s+([^|]+)", line)
                if match:
                    name = match.group(2).strip()
                    cards[name] = cards.get(name, 0) + int(match.group(1))
    return cards


def split_games(lines):
    """The log of one sim run as a list of (winner name or None, lines)."""
    games, current, started = [], [], False
    for line in lines:
        if line.startswith("Ai(1)-") and " vs Ai(2)-" in line:
            started = True
            continue
        if not started:
            continue
        current.append(line)
        match = RESULT.match(line)
        if match:
            games.append((match.group(2), current))
            current = []
    return games, current


def read_side(lines, seat):
    """What one player did in a game."""
    me, them = re.compile(PLAYER % seat), "Ai(%d)-" % (3 - seat)
    side = {"cast": collections.Counter(), "activated": collections.Counter(), "triggered": collections.Counter(),
            "damage": collections.Counter(), "lands_t5": 0, "own_turns": 0, "mulligans": 0}
    for line in lines:
        if line.startswith("Turn: Turn "):
            side["own_turns"] += bool(me.match(re.match(r"Turn: Turn \d+ \((.*)\)", line).group(1)))
        elif line.startswith("Land: ") and me.match(line[6:]) and " played " in line:
            side["lands_t5"] += side["own_turns"] <= 5
            side["cast"][re.sub(r" \(\d+\)$", "", line.split(" played ", 1)[1])] += 1
        elif line.startswith("Add To Stack: ") and me.match(line[14:]):
            match = re.search(r" (cast|activated|triggered) (.+?)(?: targeting .*)?$", line)
            if match:
                side[match.group(1)][re.sub(r" \(\d+\)$", "", match.group(2))] += 1
        elif line.startswith("Damage: "):
            match = re.match(r"Damage: (.+) \(\d+\) deals (\d+) (?:[\w-]+ )?damage to (.*)", line)
            if match and match.group(3).startswith(them):
                side["damage"][match.group(1)] += int(match.group(2))
        elif line.startswith("Mulligan: ") and me.match(line[10:]) and "mulliganed" in line:
            side["mulligans"] += 1
    return side


def read_game(lines, winner, seat):
    turns = [int(m.group(1)) for m in (re.match(r"Turn: Turn (\d+) ", line) for line in lines) if m]
    return {"me": read_side(lines, seat), "opp": read_side(lines, 3 - seat),
            "rounds": (max(turns, default=0) + 1) // 2,  # the log counts the turns of both players
            "timeout": any(line.startswith("Stopping slow match") for line in lines),
            "problems": [line.strip() for line in lines if PROBLEM.search(line)],
            "result": "draw" if winner is None else "win" if winner.startswith("Ai(%d)-" % seat) else "loss"}


def condense(lines):
    """A log that can be read: no mana and phase lines, but a mark where the second main phase starts."""
    out, main2 = [], False
    for line in lines:
        if line.startswith("Phase: "):
            main2 = "postcombat" in line
        elif line.strip() and not line.startswith(("Mana: ", "Player Control: ")):
            if line.startswith("Turn: "):
                out.append("")
                main2 = False
            elif main2 and line.startswith(("Add To Stack: ", "Land: ")):
                out.append("  -- second main phase --")
                main2 = False
            out.append(line if len(line) <= 200 else line[:200] + " ...")
    return "\n".join(out) + "\n"


def interval(wins, total):
    """95 % Wilson interval in percent: how far off the win rate can be by chance."""
    if not total:
        return 0, 100
    z, share = 1.96, wins / total
    mid = (share + z * z / (2 * total)) / (1 + z * z / total)
    half = z * math.sqrt(share * (1 - share) / total + z * z / (4 * total * total)) / (1 + z * z / total)
    return round(100 * (mid - half)), round(100 * (mid + half))


def rate(games):
    decided = [g for g in games if g["result"] != "draw"]
    wins = sum(g["result"] == "win" for g in decided)
    if not decided:
        return "-"
    return "%d%% (%d of %d, likely %d-%d%%)" % ((round(100 * wins / len(decided)), wins, len(decided)) + interval(wins, len(decided)))


def mean(values):
    values = list(values)
    return sum(values) / len(values) if values else 0


def short_rate(games):
    decided = [g for g in games if g["result"] != "draw"]
    wins = sum(g["result"] == "win" for g in decided)
    return "%d of %d" % (wins, len(decided)) if decided else "-"


def card_table(games, who, cards):
    """Usage of one deck's cards. Wins are always those of the tested deck."""
    out = ["| Card | Copies | Used in games | Cast | Activated | Triggered | Damage to player | Tested deck won, card used | not used |",
           "|---|---|---|---|---|---|---|---|---|"]
    others = sorted({name for g in games for name in g[who]["damage"]} - set(cards))  # mostly tokens
    rows = []
    for card in list(cards) + others:
        used = [g for g in games if g[who]["cast"][card]]
        numbers = tuple(mean(g[who][key][card] for g in games) for key in ("cast", "activated", "triggered", "damage"))
        if card in cards:
            row = (card, cards[card], "%d%%" % round(100 * len(used) / len(games))) + numbers + (
                short_rate(used), short_rate([g for g in games if not g[who]["cast"][card]]))
        else:
            row = (card, "-", "-") + numbers + ("-", "-")
        rows.append((-len(used), "| %s | %s | %s | %.1f | %.1f | %.1f | %.1f | %s | %s |" % row))
    return out + [row for _, row in sorted(rows, key=lambda r: r[0])]


def summarise(deck, decks, by_opponent, notes):
    games = [g for group in by_opponent.values() for g in group]
    out = ["# Playtest: %s" % deck, ""]
    # Forge drops cards it does not know and plays on with a smaller deck, which makes the numbers worthless.
    missing = sorted({m.group(1) for m in (re.search(r'unsupported card was requested: "([^"]+)"', n) for n in notes) if m})
    if missing:
        out += ["**INVALID: Forge does not know these cards and left them out: %s.** Fix this and run again." % ", ".join(missing), ""]
    for name, cards in decks.items():
        if sum(cards.values()) != 60:
            out += ["**The main deck of %s has %d cards, not 60.**" % (name, sum(cards.values())), ""]
    out += ["AI vs AI, %d games. Draws and timeouts do not count in win rates. A round is one turn of each player." % len(games), "",
            "| Opponent | Win rate | Draws | Timeouts | Average rounds |", "|---|---|---|---|---|"]
    for name, group in list(by_opponent.items()) + [("**All**", games)]:
        out.append("| %s | %s | %d | %d | %.1f |" % (name, rate(group), sum(g["result"] == "draw" for g in group),
                                                 sum(g["timeout"] for g in group), mean(g["rounds"] for g in group)))
    out += ["", "The card tables give averages per game. Cards that show up late look good in \"card used\" because long "
            "games reach them. Damage to creatures is not counted. A card that is cast often but never activated, triggered "
            "or dealing damage may be one the AI cannot play: check it in a log."]
    for name, group in by_opponent.items():
        out += ["", "## Against %s: %s" % (name, rate(group)), ""]
        for who, label in (("me", deck), ("opp", name)):
            stuck = [g for g in group if g[who]["own_turns"] >= 5 and g[who]["lands_t5"] <= 3]
            out.append("- %s: at most 3 lands played by its own turn 5 in %d of %d games (lands from the library not counted), "
                       "%.2f mulligans per game" % (label, len(stuck), len(group), mean(g[who]["mulligans"] for g in group)))
        for who, label in (("me", deck), ("opp", name)):
            out += ["", "### Cards of %s" % label, ""] + card_table(group, who, decks.get(label, {}))
    problems = collections.Counter(p for g in games for p in g["problems"]) + collections.Counter(notes)
    out += ["", "## Error messages", ""]
    out += ["- %dx `%s`" % (n, text[:200]) for text, n in problems.most_common(15)] or [
        "None. This does not prove that every card works: a trigger that silently does nothing leaves no message."]
    return "\n".join(out) + "\n"


def report(folder):
    """Build the summary and the per-game logs from the raw logs of a run."""
    with open(os.path.join(folder, "deck.txt"), encoding="utf-8") as handle:
        deck = handle.read().strip()
    decks = {f[:-4]: main_deck(os.path.join(folder, "decks", f)) for f in sorted(os.listdir(os.path.join(folder, "decks")))}
    by_opponent, notes = collections.OrderedDict(), []
    for name in sorted(os.listdir(os.path.join(folder, "raw"))):
        opponent, seat = re.match(r"(.*)\.seat(\d)\.log$", name).groups()
        with open(os.path.join(folder, "raw", name), encoding="utf-8", errors="replace") as handle:
            lines = handle.read().splitlines()
        games, rest = split_games(lines)
        if not games:
            notes.append("no finished game in raw/" + name)
        before = lines[:next((i for i, line in enumerate(lines) if line.startswith("Ai(1)-")), len(lines))]
        notes += [line.strip() for line in before + rest if PROBLEM.search(line)]
        for number, (winner, log) in enumerate(games, 1):
            info = read_game(log, winner, int(seat))
            by_opponent.setdefault(opponent, []).append(info)
            target = os.path.join(folder, "games", opponent)
            os.makedirs(target, exist_ok=True)
            with open(os.path.join(target, "%s-round%02d-seat%s-game%02d.log" % (
                    info["result"], info["rounds"], seat, number)), "w", encoding="utf-8") as handle:
                handle.write(condense(log))
    text = summarise(deck, decks, by_opponent, notes)
    with open(os.path.join(folder, "summary.md"), "w", encoding="utf-8") as handle:
        handle.write(text)
    print(text)
    print("logs: " + os.path.join(folder, "games"))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("deck", nargs="?", help="deck name or a unique part of it")
    parser.add_argument("-n", "--games", type=int, default=30, help="games per opponent (default 30)")
    parser.add_argument("--vs", action="append", help="only these opponents (part of the name, or 'self'); repeatable")
    parser.add_argument("--out", default=None, help="output folder (default: ~/elr-playtests)")
    parser.add_argument("--clock", type=int, default=120, help="seconds before a game is stopped as a draw (default 120)")
    parser.add_argument("--report", metavar="FOLDER", help="summarise an earlier run again and exit")
    args = parser.parse_args()
    if args.report:
        report(args.report)
        return
    if not args.deck:
        parser.error("name a deck or use --report")
    if args.games < 2:
        parser.error("at least 2 games, one from each seat")

    root = repo_root()
    folder = os.path.join(root, "elden-ring", "decks", "constructed")
    decks = sorted(f[:-4] for f in os.listdir(folder) if f.endswith(".dck"))
    deck = find_deck(decks, args.deck)
    if args.vs:
        opponents = [deck if v == "self" else find_deck(decks, v) for v in args.vs]
    else:
        opponents = [d for d in decks if d != deck]
    if not opponents:
        sys.exit("no opponents found")

    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
    out = os.path.join(args.out or os.path.expanduser("~/elr-playtests"), "%s-%s" % (deck.replace(" ", "_"), stamp))
    os.makedirs(os.path.join(out, "raw"))
    os.makedirs(os.path.join(out, "decks"))
    for name in {deck, *opponents}:  # the lists that were tested, so later runs can be compared
        shutil.copyfile(os.path.join(folder, name + ".dck"), os.path.join(out, "decks", name + ".dck"))
    with open(os.path.join(out, "deck.txt"), "w", encoding="utf-8") as handle:
        handle.write(deck + "\n")
    for opponent in opponents:
        for seat, count in ((1, args.games - args.games // 2), (2, args.games // 2)):
            pair = [deck, opponent] if seat == 1 else [opponent, deck]
            print("%s: %d games from seat %d" % (opponent, count, seat), file=sys.stderr, flush=True)
            # One after the other: run-forge.sh relinks the custom content at every start.
            with open(os.path.join(out, "raw", "%s.seat%d.log" % (opponent, seat)), "w", encoding="utf-8") as log:
                code = subprocess.call([os.path.join(root, "elden-ring", "run-forge.sh"), "sim", "-d"]
                                       + ["elden-ring/%s.dck" % d for d in pair]
                                       + ["-n", str(count), "-c", str(args.clock)], stdout=log, stderr=subprocess.STDOUT)
            if code:
                print("  run-forge.sh ended with code %d, see %s" % (code, log.name), file=sys.stderr)
    report(out)


if __name__ == "__main__":
    main()
