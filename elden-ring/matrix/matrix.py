#!/usr/bin/env python3
"""Round-robin matchup matrix of the ELR precons (AI vs AI), in small runs that can be resumed.

  matrix.py build                      compile Forge for the sims (once per checkout, nothing is installed to ~/.m2)
  matrix.py run --id 2026-12-16        every deck against every other, 100 games per pairing in runs of 25
  matrix.py run --id X --jobs 3 --push   3 sims at a time, commit + push the results after every run
  matrix.py report --id X              rebuild summary.json and RESULTS.md from the game records
  matrix.py reparse --id X             rebuild the game records from the raw logs (after a parser change)
  matrix.py cards --id X               per-card usage numbers and automatic flags (cards.json, CARDS.md)
  matrix.py fragments --id X --card "Altar of Eiglay" [--kind activated] [-n 8]
                                       random log excerpts around one card, to judge how the AI plays it

A pairing is unordered (A vs B is the same as B vs A); the seats swap from run to run. Everything
is written to elden-ring/matrix/runs/<id>/: games/<pairing>.r<k>.jsonl.gz (one JSON record
per game and line), raw/<pairing>.r<k>.log.gz (the complete Forge log), summary.json, RESULTS.md and
decks/ (the tested lists); work/ is the private Forge profile of the sims and is not committed.
`run` skips runs whose game records exist, so it can be stopped and started again at any time.
Only the standard library is used. Details: README.md next to this file.
"""
import argparse
import collections
import concurrent.futures
import datetime
import gzip
import itertools
import json
import math
import os
import random
import re
import shutil
import subprocess
import sys
import threading

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
DESKTOP = os.path.join(ROOT, "forge-gui-desktop")
DECK_DIR = os.path.join(ROOT, "elden-ring", "decks", "constructed")
CP_FILE = os.path.join(DESKTOP, "target", "matrix-classpath.txt")
PREFIX = "ELR Precon - "
MODULES = ("forge-gui-desktop", "forge-gui", "forge-ai", "forge-game", "forge-core")
OPENS = ["java.base/java.util", "java.base/java.lang", "java.base/java.lang.reflect", "java.base/java.text",
         "java.base/java.nio", "java.base/java.math", "java.base/java.util.concurrent", "java.base/java.net",
         "java.base/jdk.internal.misc", "java.base/sun.nio.ch"]
PHASES = [("Untap step", "UT"), ("Upkeep step", "UP"), ("Draw step", "DR"), ("Main phase, precombat", "M1"),
          ("Beginning of Combat Step", "BC"), ("Declare Attackers Step", "DA"), ("Declare Blockers Step", "DB"),
          ("First Strike Damage Step", "FS"), ("Combat Damage Step", "CD"), ("End of Combat Step", "EC"),
          ("Main phase, postcombat", "M2"), ("End step", "ET"), ("Cleanup step", "CL")]
PROBLEM = re.compile(r"exception|stackoverflow|could not load deck|unsupported card|^\s+at forge\.|Illegal parameter", re.I)
RESULT = re.compile(r"^Game Result: Game (\d+) ended in (?:a Draw!|(\d+) ms\. (.*) has won!)")
SEAT = re.compile(r"Ai\((\d)\)-")


# ---------------------------------------------------------------------------------------------- setup

def java_home():
    if os.environ.get("JAVA_HOME"):
        return os.environ["JAVA_HOME"]
    if sys.platform == "darwin":
        for version in ("21", "17"):
            found = subprocess.run(["/usr/libexec/java_home", "-v", version], capture_output=True, text=True)
            if found.returncode == 0:
                return found.stdout.strip()
    return ""


def java_bin():
    home = java_home()
    return os.path.join(home, "bin", "java") if home else "java"


def build(_args=None):
    """Compile inside the reactor and note the classpath. No `install`: ~/.m2 keeps the jars of other checkouts."""
    env = dict(os.environ)
    if java_home():
        env["JAVA_HOME"] = java_home()
    env.pop("JAVA_TOOL_OPTIONS", None) if sys.platform == "darwin" else None
    raw = CP_FILE + ".raw"
    if os.path.exists(raw):
        os.remove(raw)
    subprocess.check_call(["mvn", "-B", "-q", "-DskipTests", "-Dcheckstyle.skip", "test-compile",
                           "dependency:build-classpath", "-Dmdep.outputFile=" + raw, "-Dmdep.appendOutput=true",
                           "-pl", "forge-gui-desktop", "-am"], cwd=ROOT, env=env)
    entries = [os.path.join(ROOT, m, "target", "classes") for m in MODULES]
    with open(raw, encoding="utf-8") as handle:
        for entry in re.split(r"[\n%s]" % os.pathsep, handle.read()):
            if entry.strip() and entry not in entries:
                entries.append(entry.strip())
    with open(CP_FILE, "w", encoding="utf-8") as handle:
        handle.write(os.pathsep.join(entries))
    os.remove(raw)
    print("built, classpath in " + CP_FILE)


def classpath():
    if not os.path.exists(CP_FILE):
        sys.exit("no build found: run `matrix.py build` first")
    with open(CP_FILE, encoding="utf-8") as handle:
        return handle.read().strip()


def link(source, target):
    os.makedirs(os.path.dirname(target), exist_ok=True)
    if os.path.islink(target):
        os.remove(target)
    os.symlink(source, target)


def prepare_profile(work):
    """A Forge profile of its own, so the sims never touch the user's Forge (decks, preferences, cache).

    Forge looks for ../forge-gui/ relative to its working directory: res and forge.profile.properties.
    """
    custom = os.path.join(ROOT, "elden-ring", "custom")
    user, cache = os.path.join(work, "user"), os.path.join(work, "cache")
    os.makedirs(os.path.join(work, "cwd"), exist_ok=True)
    # Forge creates these at start and aborts ("cannot create profile directory") when two sims race for them
    for folder in (user, cache, os.path.join(cache, "pics", "cards")):
        os.makedirs(folder, exist_ok=True)
    link(os.path.join(ROOT, "forge-gui", "res"), os.path.join(work, "forge-gui", "res"))
    with open(os.path.join(work, "forge-gui", "forge.profile.properties"), "w", encoding="utf-8") as handle:
        handle.write("userDir=%s\ncacheDir=%s\n" % (user, cache))
    link(os.path.join(custom, "cards", "elr"), os.path.join(user, "custom", "cards", "elr"))
    if os.path.isdir(os.path.join(custom, "tokens", "elr")):
        link(os.path.join(custom, "tokens", "elr"), os.path.join(user, "custom", "tokens", "elr"))
    for name in os.listdir(os.path.join(custom, "editions")):
        link(os.path.join(custom, "editions", name), os.path.join(user, "custom", "editions", name))
    return os.path.join(work, "cwd")


def git(*args, check=False):
    done = subprocess.run(["git"] + list(args), cwd=ROOT, capture_output=True, text=True)
    if check and done.returncode:
        raise RuntimeError("git %s: %s" % (" ".join(args), done.stderr.strip()))
    return done


def short(deck):
    return deck[len(PREFIX):] if deck.startswith(PREFIX) else deck


def code(deck, taken=None):
    """Two letters for the matrix columns."""
    words = [w for w in re.split(r"[^A-Za-z]+", short(deck)) if w and w.lower() not in ("of", "the")]
    return (words[0][0] + (words[1][0] if len(words) > 1 else words[0][1])).upper()


def slug(deck):
    return re.sub(r"[^a-z0-9]+", "-", short(deck).lower()).strip("-")


def main_deck(path):
    cards, section = collections.OrderedDict(), ""
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            line = line.strip()
            if line.startswith("["):
                section = line.lower()
            elif section == "[main]":
                match = re.match(r"(\d+)\s+([^|]+)", line)
                if match:
                    cards[match.group(2).strip()] = cards.get(match.group(2).strip(), 0) + int(match.group(1))
    return cards


# ---------------------------------------------------------------------------------------------- one run

def parse_run(lines, decks):
    """The log of one sim process -> one record per game. decks = [seat 1, seat 2]."""
    names = {"1": decks[0], "2": decks[1]}

    def who(text):
        match = SEAT.match(text)
        return names[match.group(1)] if match else None

    games, game, started, notes = [], None, False, []

    def fresh():
        return {"first": None, "turns": 0, "kept": {}, "life": {}, "seen": {d: [] for d in decks},
                "library": {}, "events": [], "damage": {d: {} for d in decks}, "timeout": False, "problems": [],
                "line": 0, "end": None}

    turn, phase, active = 0, "", None
    for number, line in enumerate(lines, 1):
        if not started:
            if line.startswith("Ai(1)-") and " vs Ai(2)-" in line:
                started = True
            elif PROBLEM.search(line):
                notes.append(line.strip()[:300])
            continue
        if game is None:
            game = fresh()
            game["line"] = number
            turn, phase, active = 0, "", None
        if PROBLEM.search(line):
            game["problems"].append(line.strip()[:300])
        head, _, rest = line.partition(": ")
        if head == "Phase":
            for text, short_name in PHASES:
                if rest.endswith(text):
                    phase = short_name
                    break
        elif head == "Turn":
            match = re.match(r"Turn (\d+) \((.*)\)", rest)
            if match:
                turn, active, phase = int(match.group(1)), who(match.group(2)), "UT"
                game["turns"] = turn
                if game["first"] is None:
                    game["first"] = active
        elif head == "Mulligan":
            match = re.search(r"has kept a hand of (\d+)", rest)
            if match and who(rest):
                game["kept"][who(rest)] = int(match.group(1))
        elif head == "Land":
            match = re.match(r".*? played (.+?) \(\d+\)$", rest)
            if match and who(rest):
                game["events"].append([number, turn, phase, int(active == who(rest)), decks.index(who(rest)), "land", match.group(1), ""])
        elif head == "Add To Stack":
            match = re.search(r" (cast|activated|triggered) (.+?)(?: targeting (.*))?$", rest)
            if match and who(rest):
                game["events"].append([number, turn, phase, int(active == who(rest)), decks.index(who(rest)), match.group(1),
                                       re.sub(r" \(\d+\)$", "", match.group(2)), (match.group(3) or "")[:160]])
        elif head == "Damage":
            match = re.match(r"(.+) \(\d+\) deals (\d+) (?:[\w-]+ )?damage to (.*)\.$", rest)
            if match and who(match.group(3)):
                victim = who(match.group(3))
                dealer = decks[1 - decks.index(victim)] if decks[0] != decks[1] else victim
                game["damage"][dealer][match.group(1)] = game["damage"][dealer].get(match.group(1), 0) + int(match.group(2))
        elif line.startswith("SEEN|"):
            parts = line.split("|")
            deck = who(parts[1])
            if deck:
                game["life"][deck] = int(parts[2][5:])
                game["seen"][deck] = [p for p in parts[4:] if "@" in p]
                game["library"][deck] = int(parts[-1].split("=")[1]) if parts[-1].startswith("library=") else None
        elif line.startswith("Stopping slow match"):
            game["timeout"] = True
        match = RESULT.match(line)
        if match:
            # a game stopped by the clock is announced before its log and still names a "winner": it is a draw
            game["winner"] = who(match.group(3)) if match.group(3) and not game["timeout"] else None
            game["ms"] = int(match.group(2) or 0)
            game["end"] = number
            games.append(game)
            game = None
    if game is not None:
        notes += game["problems"]
    return games, notes


def run_one(job, ctx):
    """One sim process: `size` games of one pairing. Returns the records (also written as JSONL)."""
    a, b = job["decks"]
    seats = [a, b] if job["run"] % 2 == 0 else [b, a]
    name = "%s.r%d" % (job["pairing"], job["run"])
    command = [java_bin(), "-Xmx%dm" % ctx["heap"], "-XX:+UseSerialGC", "-Djava.awt.headless=true"]
    for module in OPENS:
        command += ["--add-opens", module + "=ALL-UNNAMED"]
    command += ["-cp", ctx["classpath"], "forge.view.Main", "sim", "-D", os.path.join(ctx["out"], "decks"),
                "-d", seats[0] + ".dck", seats[1] + ".dck", "-n", str(job["size"]), "-c", str(ctx["clock"]),
                "-s", str(job["seed"])]
    env = dict(os.environ)
    env.pop("JAVA_TOOL_OPTIONS", None)
    env.pop("_JAVA_OPTIONS", None)
    started = datetime.datetime.now()
    done = subprocess.run(command, cwd=ctx["cwd"], env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                          preexec_fn=lambda: os.nice(ctx["nice"]))
    text = done.stdout.decode("utf-8", errors="replace")
    with gzip.open(os.path.join(ctx["out"], "raw", name + ".log.gz"), "wt", encoding="utf-8") as handle:
        handle.write(text)
    records, notes = records_of(text, job)
    seconds = (datetime.datetime.now() - started).total_seconds()
    return {"job": job, "name": name, "records": records, "notes": notes, "code": done.returncode, "seconds": seconds}


def records_of(text, job):
    a, b = job["decks"]
    seats = [a, b] if job["run"] % 2 == 0 else [b, a]
    games, notes = parse_run(text.splitlines(), seats)
    records = []
    for index, game in enumerate(games, 1):
        record = {"run": "%s.r%d" % (job["pairing"], job["run"]), "pairing": job["pairing"], "game": index,
                  "seed": job["seed"], "decks": [a, b], "seat1": seats[0]}
        record.update(game)
        if seats != [a, b]:  # actor index of an event = position in "decks", not the seat
            for event in record["events"]:
                event[4] = 1 - event[4]
        records.append(record)
    return records, notes


def reparse(args):
    """Rebuild the game records from the raw logs, after a change to the parser."""
    out = os.path.join(HERE, "runs", args.id)
    with open(os.path.join(out, "meta.json"), encoding="utf-8") as handle:
        meta = json.load(handle)
    by_slug = {slug(d): d for d in meta["decks"]}
    for name in sorted(os.listdir(os.path.join(out, "raw"))):
        match = re.match(r"(.+)__(.+)\.r(\d+)\.log\.gz$", name)
        if not match or not os.path.exists(os.path.join(out, "games", name[:-7] + ".jsonl.gz")):
            continue
        job = {"decks": [by_slug[match.group(1)], by_slug[match.group(2)]], "run": int(match.group(3)),
               "pairing": "%s__%s" % match.group(1, 2), "seed": None}
        with gzip.open(os.path.join(out, "games", name[:-7] + ".jsonl.gz"), "rt", encoding="utf-8") as handle:
            job["seed"] = json.loads(handle.readline())["seed"]
        with gzip.open(os.path.join(out, "raw", name), "rt", encoding="utf-8", errors="replace") as handle:
            records, _ = records_of(handle.read(), job)
        write_records(out, {"name": name[:-7], "records": records})
    summarise(out, meta, load_games(out))
    print("reparsed " + out)


def write_records(out, result):
    """Atomic, so a half-written file never counts as a finished run."""
    path = os.path.join(out, "games", result["name"] + ".jsonl.gz")
    with gzip.open(path + ".tmp", "wt", encoding="utf-8") as handle:
        for record in result["records"]:
            handle.write(json.dumps(record, ensure_ascii=False, separators=(",", ":")) + "\n")
    os.replace(path + ".tmp", path)


# ---------------------------------------------------------------------------------------------- summary

def load_games(out):
    games = []
    folder = os.path.join(out, "games")
    for name in sorted(os.listdir(folder)):
        if name.endswith(".jsonl.gz"):
            with gzip.open(os.path.join(folder, name), "rt", encoding="utf-8") as handle:
                games += [json.loads(line) for line in handle if line.strip()]
    return games


def wilson(wins, total):
    """95 % interval of a win rate, in percent."""
    if not total:
        return 0.0, 100.0
    z, share = 1.96, wins / total
    mid = (share + z * z / (2 * total)) / (1 + z * z / total)
    half = z * math.sqrt(share * (1 - share) / total + z * z / (4 * total * total)) / (1 + z * z / total)
    return 100 * (mid - half), 100 * (mid + half)


def summarise(out, meta, games):
    decks = meta["decks"]
    pairs = collections.OrderedDict()
    for a, b in itertools.combinations(decks, 2):
        pairs[(a, b)] = {"a": a, "b": b, "games": 0, "wins_a": 0, "wins_b": 0, "draws": 0, "timeouts": 0,
                         "turns": 0, "a_first": 0, "a_first_wins": 0, "b_first": 0, "b_first_wins": 0, "problems": 0}
    per_deck = {d: {"deck": d, "games": 0, "wins": 0, "losses": 0, "draws": 0, "turns_won": 0, "turns_lost": 0,
                    "first": 0, "first_wins": 0, "second": 0, "second_wins": 0, "mulligans": 0} for d in decks}
    for g in games:
        pair = pairs.get(tuple(g["decks"]))
        if pair is None:
            continue
        a, b = g["decks"]
        pair["games"] += 1
        pair["turns"] += g["turns"]
        pair["timeouts"] += bool(g.get("timeout"))
        pair["problems"] += bool(g.get("problems"))
        winner = g.get("winner")
        if winner is None:
            pair["draws"] += 1
        else:
            pair["wins_a" if winner == a else "wins_b"] += 1
            key = "a" if g["first"] == a else "b"
            pair[key + "_first"] += 1
            pair[key + "_first_wins"] += winner == g["first"]
        for deck in (a, b):
            row = per_deck[deck]
            row["games"] += 1
            row["mulligans"] += 7 - g["kept"].get(deck, 7)
            if winner is None:
                row["draws"] += 1
                continue
            won = winner == deck
            row["wins" if won else "losses"] += 1
            row["turns_won" if won else "turns_lost"] += (g["turns"] + 1) // 2
            side = "first" if g["first"] == deck else "second"
            row[side] += 1
            row[side + "_wins"] += won
    for row in per_deck.values():
        decided = row["wins"] + row["losses"]
        row["win_rate"] = round(100 * row["wins"] / decided, 1) if decided else None
        row["interval"] = [round(x, 1) for x in wilson(row["wins"], decided)]
        row["avg_rounds_won"] = round(row["turns_won"] / row["wins"], 1) if row["wins"] else None
        row["avg_rounds_lost"] = round(row["turns_lost"] / row["losses"], 1) if row["losses"] else None
    for pair in pairs.values():
        decided = pair["wins_a"] + pair["wins_b"]
        pair["win_rate_a"] = round(100 * pair["wins_a"] / decided, 1) if decided else None
        pair["interval_a"] = [round(x, 1) for x in wilson(pair["wins_a"], decided)]
        pair["avg_rounds"] = round(pair["turns"] / pair["games"] / 2, 1) if pair["games"] else None
    planned = len(pairs) * meta["games"]
    summary = {"id": meta["id"], "commit": meta["commit"], "started": meta["started"],
               "updated": datetime.datetime.now().astimezone().isoformat(timespec="seconds"),
               "games_per_pairing": meta["games"], "run_size": meta["run_size"],
               "games_done": len(games), "games_planned": planned,
               "runs_done": len({g["run"] for g in games}), "runs_planned": len(pairs) * meta["runs"],
               "decks": sorted(per_deck.values(), key=lambda r: -(r["win_rate"] or 0)),
               "pairings": list(pairs.values()), "run_problems": meta.get("problems", [])}
    with open(os.path.join(out, "summary.json.tmp"), "w", encoding="utf-8") as handle:
        json.dump(summary, handle, indent=1, ensure_ascii=False)
    os.replace(os.path.join(out, "summary.json.tmp"), os.path.join(out, "summary.json"))
    with open(os.path.join(out, "RESULTS.md"), "w", encoding="utf-8") as handle:
        handle.write(results_md(summary))
    return summary


def results_md(s):
    decks = [row["deck"] for row in s["decks"]]
    codes = {d: code(d) for d in decks}
    if len(set(codes.values())) < len(codes):
        codes = {d: "%d" % (i + 1) for i, d in enumerate(decks)}
    pair = {}
    for p in s["pairings"]:
        pair[(p["a"], p["b"])] = (p["wins_a"], p["wins_b"], p["games"])
        pair[(p["b"], p["a"])] = (p["wins_b"], p["wins_a"], p["games"])
    done = 100 * s["games_done"] / max(1, s["games_planned"])
    out = ["# ELR precon matchup matrix: %s" % s["id"], "",
           "**%d of %d games (%d%%), %d of %d runs.** Updated %s. Forge commit `%s`." % (
               s["games_done"], s["games_planned"], done, s["runs_done"], s["runs_planned"],
               s["updated"].replace("T", " ")[:16], s["commit"][:10]), "",
           "Forge AI against itself, %d games per pairing in runs of %d, seats swapped every run. "
           "Draws and timeouts do not count in win rates." % (s["games_per_pairing"], s["run_size"]), "",
           "## Ranking", "",
           "| # | Deck | Code | Win rate | Likely range | W-L | On the play | On the draw | Rounds when winning | when losing |",
           "|---|---|---|---|---|---|---|---|---|---|"]
    for rank, row in enumerate(s["decks"], 1):
        rate = lambda w, n: "%d%%" % round(100 * w / n) if n else "-"
        out.append("| %d | %s | %s | %s | %d-%d%% | %d-%d | %s | %s | %s | %s |" % (
            rank, short(row["deck"]), codes[row["deck"]],
            "**%.1f%%**" % row["win_rate"] if row["win_rate"] is not None else "-",
            row["interval"][0], row["interval"][1], row["wins"], row["losses"],
            rate(row["first_wins"], row["first"]), rate(row["second_wins"], row["second"]),
            row["avg_rounds_won"] or "-", row["avg_rounds_lost"] or "-"))
    out += ["", "## Matrix", "",
            "Win rate in percent of the deck in the row against the deck in the column. **Bold** = the 95 % range "
            "does not include 50, so the matchup is lopsided beyond chance. A number in brackets is the count of "
            "games so far when the pairing is not finished.", "",
            "| | " + " | ".join(codes[d] for d in decks) + " |", "|---|" + "---|" * len(decks)]
    for row in decks:
        cells = []
        for col in decks:
            if row == col:
                cells.append("·")
                continue
            wins, losses, total = pair.get((row, col), (0, 0, 0))
            if not wins + losses:
                cells.append("")
                continue
            low, high = wilson(wins, wins + losses)
            text = "%d" % round(100 * wins / (wins + losses))
            if low > 50 or high < 50:
                text = "**%s**" % text
            if total < s["games_per_pairing"]:
                text += " (%d)" % total
            cells.append(text)
        out.append("| **%s** %s | %s |" % (codes[row], short(row), " | ".join(cells)))
    lopsided = []
    for p in s["pairings"]:
        decided = p["wins_a"] + p["wins_b"]
        if decided and (p["interval_a"][0] > 50 or p["interval_a"][1] < 50):
            first, second, wins = (p["a"], p["b"], p["wins_a"]) if p["wins_a"] >= p["wins_b"] else (p["b"], p["a"], p["wins_b"])
            lopsided.append((-wins / decided, "- %s beats %s %d-%d (%d%%)" % (
                short(first), short(second), wins, decided - wins, round(100 * wins / decided))))
    out += ["", "## Lopsided pairings so far", ""] + ([text for _, text in sorted(lopsided)] or ["None yet."])
    slow = [p for p in s["pairings"] if p["draws"] or p["timeouts"] or p["problems"]]
    out += ["", "## Draws, timeouts, errors", ""]
    out += ["- %s vs %s: %d draws, %d timeouts, %d games with error messages" % (
        short(p["a"]), short(p["b"]), p["draws"], p["timeouts"], p["problems"]) for p in slow] or ["None."]
    out += ["- run problem: " + text for text in s["run_problems"][-20:]]
    return "\n".join(out) + "\n"


# ---------------------------------------------------------------------------------------------- run

def publish(out, message, branch):
    """Commit the result files of this run folder and push them. Never fatal: the next run tries again."""
    rel = os.path.relpath(out, ROOT)
    try:
        git("add", "-A", "--", rel, check=True)
        if git("diff", "--cached", "--quiet", "--", rel).returncode == 0:
            return "nothing to commit"
        git("commit", "-q", "-m", message, "--", rel, check=True)
        for attempt in range(3):
            pushed = git("push", "-q", "origin", "HEAD:" + branch)
            if pushed.returncode == 0:
                return "pushed"
            git("pull", "-q", "--rebase", "--autostash", "origin", branch)
        return "push failed: " + pushed.stderr.strip()[-200:]
    except RuntimeError as error:
        return str(error)


def run(args):
    out = os.path.join(HERE, "runs", args.id)
    meta_path = os.path.join(out, "meta.json")
    for sub in ("games", "raw", "decks"):
        os.makedirs(os.path.join(out, sub), exist_ok=True)
    if os.path.exists(meta_path):
        with open(meta_path, encoding="utf-8") as handle:
            meta = json.load(handle)
        print("resuming run %s (commit %s, %d decks)" % (meta["id"], meta["commit"][:10], len(meta["decks"])))
    else:
        decks = sorted(f[:-4] for f in os.listdir(DECK_DIR) if f.endswith(".dck"))
        if args.decks:
            decks = [d for d in decks if any(part.lower() in d.lower() for part in args.decks)]
        if len(decks) < 2:
            sys.exit("need at least two decks, found: %s" % decks)
        if args.games % args.run_size:
            sys.exit("--games must be a multiple of --run-size")
        for deck in decks:  # the lists that were tested, frozen for the whole run
            shutil.copyfile(os.path.join(DECK_DIR, deck + ".dck"), os.path.join(out, "decks", deck + ".dck"))
            count = sum(main_deck(os.path.join(DECK_DIR, deck + ".dck")).values())
            if count != 60:
                print("WARNING: %s has %d cards in the main deck" % (deck, count))
        meta = {"id": args.id, "decks": decks, "games": args.games, "run_size": args.run_size,
                "runs": args.games // args.run_size, "clock": args.clock, "versus": args.versus,
                "commit": git("rev-parse", "HEAD").stdout.strip(),
                "dirty": bool(git("status", "--porcelain", "--", "forge-gui/res", "elden-ring/custom", "elden-ring/decks").stdout.strip()),
                "started": datetime.datetime.now().astimezone().isoformat(timespec="seconds"), "problems": []}
        with open(meta_path, "w", encoding="utf-8") as handle:
            json.dump(meta, handle, indent=1)
    with open(os.path.join(HERE, "runs", ".gitignore"), "w", encoding="utf-8") as handle:
        handle.write("work/\n*.tmp\n")

    pairs = list(itertools.combinations(meta["decks"], 2))
    if meta.get("versus"):  # one deck against all the others instead of the full round robin
        pairs = [pair for pair in pairs if any(meta["versus"].lower() in d.lower() for d in pair)]
    jobs = []
    for number in range(meta["runs"]):  # round by round: a rough matrix of everything exists after the first quarter
        order = list(enumerate(pairs))
        random.Random(number).shuffle(order)
        for index, (a, b) in order:
            pairing = "%s__%s" % (slug(a), slug(b))
            if not os.path.exists(os.path.join(out, "games", "%s.r%d.jsonl.gz" % (pairing, number))):
                jobs.append({"decks": [a, b], "pairing": pairing, "run": number, "size": meta["run_size"],
                             "seed": 1000 * (index + 1) + number})
    total = len(pairs) * meta["runs"]
    workers = args.jobs or max(1, (os.cpu_count() or 2) // 2)
    print("%d decks, %d pairings, %d runs of %d games, %d still to do, %d at a time" % (
        len(meta["decks"]), len(pairs), total, meta["run_size"], len(jobs), workers), flush=True)
    if args.limit:
        jobs = jobs[:args.limit]
    ctx = {"out": out, "cwd": prepare_profile(os.path.join(out, "work")), "classpath": classpath(),
           "heap": args.heap, "clock": meta["clock"], "nice": args.nice}
    branch = git("rev-parse", "--abbrev-ref", "HEAD").stdout.strip()
    lock = threading.Lock()

    def handle(result):
        with lock:
            job = result["job"]
            bad = []
            if len(result["records"]) != job["size"]:
                bad.append("%s: %d of %d games finished (exit code %d)" % (
                    result["name"], len(result["records"]), job["size"], result["code"]))
            missing = sorted({m.group(1) for m in (re.search(r'unsupported card was requested: "([^"]+)"', n)
                                                   for n in result["notes"]) if m})
            if missing:
                bad.append("%s: Forge does not know %s" % (result["name"], ", ".join(missing)))
            if bad:
                meta["problems"] += bad
                with open(meta_path, "w", encoding="utf-8") as handle_:
                    json.dump(meta, handle_, indent=1)
            if result["records"] and not missing and len(result["records"]) == job["size"]:
                write_records(out, result)
            summary = summarise(out, meta, load_games(out))
            a, b = job["decks"]
            wins = sum(r.get("winner") == a for r in result["records"])
            line = "run %d/%d  %s %d-%d %s  (%.0fs)" % (
                summary["runs_done"], total, short(a), wins,
                sum(r.get("winner") == b for r in result["records"]), short(b), result["seconds"])
            if bad:
                line += "  PROBLEM: " + "; ".join(bad)
            if args.push:
                line += "  [" + publish(out, "Matrix %s: run %d/%d, %s vs %s" % (
                    meta["id"], summary["runs_done"], total, short(a), short(b)), branch) + "]"
            print(line, flush=True)

    if jobs and not os.path.isdir(os.path.join(out, "work", "user", "decks", "constructed")):
        # the very first sim creates the folders of the Forge profile; two at once would race and abort
        handle(run_one(jobs.pop(0), ctx))
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
        for future in concurrent.futures.as_completed([pool.submit(run_one, job, ctx) for job in jobs]):
            handle(future.result())
    summary = summarise(out, meta, load_games(out))
    if args.push:
        print(publish(out, "Matrix %s: %d of %d games" % (meta["id"], summary["games_done"], summary["games_planned"]), branch))
    print("done: %s" % os.path.join(out, "RESULTS.md"))


def report(args):
    out = os.path.join(HERE, "runs", args.id)
    with open(os.path.join(out, "meta.json"), encoding="utf-8") as handle:
        meta = json.load(handle)
    summarise(out, meta, load_games(out))
    with open(os.path.join(out, "RESULTS.md"), encoding="utf-8") as handle:
        print(handle.read())


# ---------------------------------------------------------------------------------------------- cards

def cards(args):
    """Usage numbers per card and automatic flags: what to look at in the logs."""
    out = os.path.join(HERE, "runs", args.id)
    games = load_games(out)
    with open(os.path.join(out, "meta.json"), encoding="utf-8") as handle:
        meta = json.load(handle)
    result, lines = {}, ["# Card usage: %s" % args.id, "",
                         "Per deck over all its games. *Seen* = the card left the library (drawn, milled, searched). "
                         "*Stuck* = share of seen copies still in hand at the end. *Own turn* = share of casts or "
                         "activations in the deck's own turn. *Win seen / not seen* = win rate of the deck in games "
                         "with and without the card. Late cards look good because long games reach them.", ""]
    for deck in meta["decks"]:
        mine = [g for g in games if deck in g["decks"]]
        if not mine:
            continue
        with_deck = main_deck(os.path.join(out, "decks", deck + ".dck"))
        stats = collections.OrderedDict((card, collections.Counter()) for card in with_deck)
        phases = collections.defaultdict(collections.Counter)
        for g in mine:
            won = g.get("winner") == deck
            seen = collections.Counter(entry.rsplit("@", 1)[0] for entry in g["seen"].get(deck, []))
            hand = collections.Counter(entry[:-5] for entry in g["seen"].get(deck, []) if entry.endswith("@Hand"))
            used = collections.Counter()
            for _, turn, phase, own, actor, kind, card, _target in g["events"]:
                if g["decks"][actor] != deck:
                    continue
                row = stats.setdefault(card, collections.Counter())
                row[kind] += 1
                if kind in ("cast", "land"):
                    used[card] += 1
                    row["turn_sum"] += (turn + 1) // 2
                if kind in ("cast", "activated"):
                    row[kind + "_own"] += bool(own)
                    phases[card][kind[0] + ":" + ("" if own else "opp ") + phase] += 1
            for card, row in stats.items():
                row["games"] += 1
                row["wins"] += won
                if seen[card]:
                    row["seen_games"] += 1
                    row["seen_wins"] += won
                    row["seen_copies"] += seen[card]
                    row["stuck"] += hand[card]
                    row["played_games"] += bool(used[card])
            for card, amount in g["damage"].get(deck, {}).items():
                stats.setdefault(card, collections.Counter())["damage"] += amount
        rows, flags = [], []
        for card, row in stats.items():
            in_deck = card in with_deck
            plays = row["cast"] + row["land"]
            not_seen, not_seen_wins = row["games"] - row["seen_games"], row["wins"] - row["seen_wins"]
            entry = {"card": card, "copies": with_deck.get(card, 0), "seen_games": row["seen_games"],
                     "played_games": row["played_games"], "plays": plays, "activated": row["activated"],
                     "triggered": row["triggered"], "damage_to_player": row["damage"],
                     "stuck_share": round(row["stuck"] / row["seen_copies"], 2) if row["seen_copies"] else None,
                     "avg_round_played": round(row["turn_sum"] / plays, 1) if plays else None,
                     "cast_own_turn": round(row["cast_own"] / row["cast"], 2) if row["cast"] else None,
                     "activated_own_turn": round(row["activated_own"] / row["activated"], 2) if row["activated"] else None,
                     "win_seen": round(100 * row["seen_wins"] / row["seen_games"]) if row["seen_games"] else None,
                     "win_not_seen": round(100 * not_seen_wins / not_seen) if not_seen else None,
                     "phases": dict(phases[card].most_common(6)), "flags": []}
            if in_deck and row["seen_games"] >= 20:
                if row["played_games"] / row["seen_games"] < 0.4:
                    entry["flags"].append("rarely played (%d%% of games where seen)" % round(100 * row["played_games"] / row["seen_games"]))
                if entry["stuck_share"] is not None and entry["stuck_share"] > 0.5:
                    entry["flags"].append("stuck in hand (%d%% of copies)" % round(100 * entry["stuck_share"]))
            basic = card in ("Plains", "Island", "Swamp", "Mountain", "Forest")
            if in_deck and not basic and plays >= 20 and not row["activated"] and not row["triggered"] and not row["damage"]:
                entry["flags"].append("played but never activates, triggers or damages a player (may be fine for a spell or land)")
            top = phases[card].most_common(1)
            if row["activated"] >= 20 and top and top[0][0] in ("a:UP", "a:DR") and top[0][1] / row["activated"] > 0.4:
                entry["flags"].append("mostly activated in its own upkeep/draw step")
            rows.append(entry)
            if entry["flags"]:
                flags.append(entry)
        result[deck] = rows
        lines += ["## %s (%d games)" % (short(deck), len(mine)), "",
                  "| Card | Copies | Seen in | Played in | Plays | Act. | Trig. | Dmg | Stuck | Round | Own turn (cast/act) | Win seen | not seen | Flags |",
                  "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
        pct = lambda x: "-" if x is None else "%d%%" % round(100 * x)
        for e in rows:
            lines.append("| %s | %s | %d | %d | %d | %d | %d | %d | %s | %s | %s / %s | %s | %s | %s |" % (
                e["card"], e["copies"] or "-", e["seen_games"], e["played_games"], e["plays"], e["activated"],
                e["triggered"], e["damage_to_player"], pct(e["stuck_share"]), e["avg_round_played"] or "-",
                pct(e["cast_own_turn"]), pct(e["activated_own_turn"]),
                "-" if e["win_seen"] is None else "%d%%" % e["win_seen"],
                "-" if e["win_not_seen"] is None else "%d%%" % e["win_not_seen"], "; ".join(e["flags"])))
        lines.append("")
    with open(os.path.join(out, "cards.json"), "w", encoding="utf-8") as handle:
        json.dump(result, handle, indent=1, ensure_ascii=False)
    with open(os.path.join(out, "CARDS.md"), "w", encoding="utf-8") as handle:
        handle.write("\n".join(lines) + "\n")
    flagged = sum(bool(e["flags"]) for rows in result.values() for e in rows)
    print("%d cards flagged, see %s" % (flagged, os.path.join(out, "CARDS.md")))


def fragments(args):
    """Random excerpts of the raw logs around events of one card."""
    out = os.path.join(HERE, "runs", args.id)
    hits = []
    for g in load_games(out):
        for event in g["events"]:
            number, turn, phase, own, actor, kind, card, target = event
            if card.lower() == args.card.lower() and (not args.kind or kind == args.kind):
                hits.append((g, event))
    if not hits:
        sys.exit("no %s event of %r in the game records" % (args.kind or "any", args.card))
    kinds = collections.Counter(event[5] for _, event in hits)
    print("%d events of %s: %s" % (len(hits), args.card, dict(kinds)))
    random.Random(args.seed).shuffle(hits)
    cache = {}
    for g, (number, turn, phase, own, actor, kind, card, target) in hits[:args.n]:
        path = os.path.join(out, "raw", g["run"] + ".log.gz")
        if path not in cache:
            if not os.path.exists(path):
                print("(raw log %s is not here)" % path)
                continue
            with gzip.open(path, "rt", encoding="utf-8", errors="replace") as handle:
                cache[path] = handle.read().splitlines()
        log = cache[path]
        print("\n=== %s game %d, round %d, %s%s, %s %s (winner: %s) ===" % (
            g["run"], g["game"], (turn + 1) // 2, "" if own else "opponent's ", phase, short(g["decks"][actor]), kind,
            short(g["winner"]) if g.get("winner") else "draw"))
        low = max(g["line"] - 1, number - 1 - args.before)
        shown = 0
        for index in range(low, min(len(log), g["end"] or len(log))):
            line = log[index]
            if line.startswith(("Mana: ", "Player Control: ")) or (line.startswith("Phase: ") and index != number - 1):
                continue
            if index > number - 1:
                shown += 1
                if shown > args.after:
                    break
            line = re.sub(r"Ai\(\d\)-ELR Precon - ", "", line)
            print(("> " if index == number - 1 else "  ") + (line if len(line) <= 240 else line[:240] + " ..."))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("build").set_defaults(func=build)
    p = sub.add_parser("run")
    p.add_argument("--id", required=True, help="name of the run folder, e.g. the date")
    p.add_argument("--games", type=int, default=100, help="games per pairing (default 100)")
    p.add_argument("--run-size", type=int, default=25, help="games per sim process (default 25)")
    p.add_argument("--jobs", type=int, default=0, help="sims at the same time (default: half the cores)")
    p.add_argument("--decks", nargs="*", help="only decks whose name contains one of these")
    p.add_argument("--versus", help="only the pairings of the deck whose name contains this (one deck against the rest)")
    p.add_argument("--clock", type=int, default=120, help="seconds before a game is stopped as a draw")
    p.add_argument("--heap", type=int, default=1536, help="MB of memory per sim process")
    p.add_argument("--nice", type=int, default=10, help="lower priority of the sims (0-19)")
    p.add_argument("--limit", type=int, default=0, help="stop after this many runs (for a trial)")
    p.add_argument("--push", action="store_true", help="git commit and push the results after every run")
    p.set_defaults(func=run)
    p = sub.add_parser("report")
    p.add_argument("--id", required=True)
    p.set_defaults(func=report)
    p = sub.add_parser("reparse")
    p.add_argument("--id", required=True)
    p.set_defaults(func=reparse)
    p = sub.add_parser("cards")
    p.add_argument("--id", required=True)
    p.set_defaults(func=cards)
    p = sub.add_parser("fragments")
    p.add_argument("--id", required=True)
    p.add_argument("--card", required=True)
    p.add_argument("--kind", choices=["cast", "activated", "triggered", "land"])
    p.add_argument("-n", type=int, default=6)
    p.add_argument("--before", type=int, default=25, help="log lines before the event")
    p.add_argument("--after", type=int, default=12, help="shown lines after the event")
    p.add_argument("--seed", type=int, default=1)
    p.set_defaults(func=fragments)
    args = parser.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
