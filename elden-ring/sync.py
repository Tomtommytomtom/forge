#!/usr/bin/env python3
"""Sync Elden Ring cards from the design tool into Forge custom content.

The design tool is the source of truth for what a card says. This script keeps
a manifest (sync-manifest.json) that maps playable cards and tokens to their
Forge scripts and tracks the images of rules helpers separately.

Commands:
  status            Compare the tool with the manifest. Changes nothing.
  pull [slug ...]   Bring cards up to date (all known cards if no slug given):
                    refresh images, rewrite the mechanical script lines (Name,
                    ManaCost, Types, PT, Loyalty, Oracle), regenerate the
                    edition file. Cards whose rules changed are flagged
                    "needs script" until their abilities are reviewed.
  add slug [...]    Start tracking cards that have no Forge script yet. Writes
                    a script skeleton; keyword-only cards are complete at once.
                    Tokens of the set are tracked the same way: their scripts go
                    to custom/tokens/elr/<slug>.txt and are used by cards through
                    "TokenScript$ <slug>". Helpers only download the reference images.
  done slug [...]   Mark the abilities of a card as reviewed for its pulled revision.
  show slug         Print what changed in the tool since the script was reviewed.
  skip slug reason  Record that a card is deliberately not implemented for now.
                    It is listed as "skipped" instead of "not in Forge".
  unskip slug       Remove that mark, so the card can be added.

Only the Python standard library is used.
"""
import datetime
import hashlib
import json
import os
import re
import sys
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
API = os.environ.get("ELDEN_API", "https://elden.tomtommytom.com/api")
SET_CODE = "elr"
POOL_CODE = "elden"  # cards of the design pool that are in no set yet
POOL_FIRST_NUMBER = int(os.environ.get("ELR_POOL_FIRST", "901"))
FORGE_CODE = "ELR"
MANIFEST = os.path.join(HERE, "sync-manifest.json")
CARDS_DIR = os.path.join(HERE, "custom", "cards", SET_CODE)
PICS_DIR = os.path.join(HERE, "custom", "pics", FORGE_CODE)
TOKENS_DIR = os.path.join(HERE, "custom", "tokens", SET_CODE)
TOKEN_PICS_DIR = os.path.join(HERE, "custom", "tokenpics", FORGE_CODE)
EDITION_FILE = os.path.join(HERE, "custom", "editions", "Elden Ring Set.txt")
TYPE_LISTS = os.path.join(ROOT, "forge-gui", "res", "lists", "TypeLists.txt")

RARITY = {"common": "C", "uncommon": "U", "rare": "R", "mythic": "M", "special": "S", "basic": "L"}
HEADER_KEYS = ("Name", "ManaCost", "Types", "PT", "Loyalty", "Oracle")
TOKEN_HEADER_KEYS = HEADER_KEYS + ("Colors",)
COLOR_NAMES = {"W": "white", "U": "blue", "B": "black", "R": "red", "G": "green"}
# Words of a type line that are never subtypes.
MAIN_TYPES = {"Token", "Legendary", "Basic", "Snow", "World", "Artifact", "Battle", "Creature", "Enchantment",
              "Instant", "Kindred", "Land", "Planeswalker", "Sorcery"}
# Keywords that Forge understands as a plain "K:" line with no parameters.
SIMPLE_KEYWORDS = {
    "flying", "first strike", "double strike", "deathtouch", "defender", "flash", "haste",
    "hexproof", "indestructible", "lifelink", "menace", "reach", "trample", "vigilance",
}
# The fields that decide whether a script must be looked at again.
RULES_FIELDS = ("name", "mana_cost", "type_line", "oracle_text", "power", "toughness", "loyalty")


# ---------------------------------------------------------------- tool side

def fetch_json(url):
    req = urllib.request.Request(url, headers={"User-Agent": "forge-elden-sync"})
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.load(resp)


def is_token(card):
    return card.get("layout") == "token"


def fetch_remote():
    """All cards and tokens of the set, keyed by slug."""
    cards = {}
    # the pool first, so that a card which is also in the set is taken from the set
    for code in (POOL_CODE, SET_CODE):
        url = API + "/cards/search?q=" + urllib.parse.quote("set:" + code)
        while url:
            page = fetch_json(url)
            for card in page["data"]:
                cards[card["custom"]["slug"]] = card
            url = page.get("next_page") if page.get("has_more") else None
    return cards


def faces_of(card):
    """One dict per face with the rules fields and the image link."""
    faces = card.get("card_faces") or [card]
    result = []
    for face in faces:
        entry = {key: (face.get(key) or "") for key in RULES_FIELDS}
        entry["oracle_text"] = normalize_text(entry["oracle_text"])
        entry["image"] = (face.get("image_uris") or card.get("image_uris") or {}).get("png", "")
        entry["colors"] = face.get("colors") or card.get("colors") or []
        entry["indicator"] = face.get("color_indicator") or []
        result.append(entry)
    return result


def normalize_text(text):
    lines = [re.sub(r"[ \t]+", " ", line).strip() for line in text.replace("\r", "").split("\n")]
    return "\n".join(line for line in lines if line)


def rules_snapshot(card):
    return [{key: face[key] for key in RULES_FIELDS} for face in faces_of(card)]


def rules_hash(snapshot):
    return hashlib.sha256(json.dumps(snapshot, sort_keys=True).encode("utf-8")).hexdigest()[:16]


def image_version(url):
    return urllib.parse.parse_qs(urllib.parse.urlparse(url).query).get("v", [""])[0]


# --------------------------------------------------------------- forge side

def forge_mana(cost):
    symbols = re.findall(r"\{([^}]+)\}", cost or "")
    if not symbols:
        return "no cost"
    return " ".join(symbol.replace("/", "") for symbol in symbols)


def forge_types(type_line):
    return " ".join(type_line.replace("—", " ").replace("//", " ").split())


def forge_oracle(text):
    return text.replace("\n", "\\n")


def header_lines(face, token=False):
    lines = {
        "Name": face["name"],
        "ManaCost": forge_mana(face["mana_cost"]),
        "Types": forge_types(face["type_line"]),
    }
    if token:
        lines["Types"] = " ".join(word for word in lines["Types"].split() if word != "Token")
        if face.get("colors"):
            lines["Colors"] = ",".join(COLOR_NAMES[color] for color in face["colors"])
    elif face.get("indicator"):
        # a face without a mana cost (the back of a transforming card) gets its color from the indicator
        lines["Colors"] = ",".join(COLOR_NAMES[color] for color in face["indicator"])
    if face["power"] != "" and face["toughness"] != "":
        lines["PT"] = face["power"] + "/" + face["toughness"]
    if face["loyalty"] != "":
        lines["Loyalty"] = face["loyalty"]
    lines["Oracle"] = forge_oracle(face["oracle_text"])
    return lines


def keyword_lines(face):
    """K: lines if the whole text is plain keywords, else None."""
    keywords = []
    for line in face["oracle_text"].split("\n"):
        for part in line.split(","):
            part = part.strip()
            if part.lower() not in SIMPLE_KEYWORDS:
                return None
            keywords.append("K:" + part.title())
    return keywords


def script_name(slug):
    return slug.replace("-", "_")


def script_path(slug, token=False):
    return os.path.join(TOKENS_DIR if token else CARDS_DIR, script_name(slug) + ".txt")


def split_script(text):
    """Split a script into one block of lines per face."""
    blocks = [[]]
    for line in text.splitlines():
        if line.strip() == "ALTERNATE":
            blocks.append([])
        else:
            blocks[-1].append(line)
    return blocks


def apply_headers(block, face, token=False):
    """Rewrite the mechanical lines of one face, keep every other line as it is."""
    wanted = header_lines(face, token)
    keys = TOKEN_HEADER_KEYS
    body = [line for line in block if line.split(":", 1)[0] not in keys and line.strip()]
    out = [key + ":" + wanted[key] for key in ("Name", "ManaCost", "Colors", "Types", "PT", "Loyalty") if key in wanted]
    out += body
    out.append("Oracle:" + wanted["Oracle"])
    return out


def write_script(slug, card, create):
    """Create or refresh a script. Returns True if its abilities are complete."""
    token = is_token(card)
    path = script_path(slug, token)
    faces = faces_of(card)
    complete = False
    if os.path.exists(path):
        with open(path, encoding="utf-8") as handle:
            blocks = split_script(handle.read())
        while len(blocks) < len(faces):
            blocks.append([])
    elif create:
        blocks = []
        complete = True
        for face in faces:
            keywords = keyword_lines(face) if face["oracle_text"] else []
            if keywords is None:
                complete = False
                keywords = []
            blocks.append(list(keywords))
        if len(faces) > 1:
            blocks[0].append("AlternateMode:DoubleFaced")
    else:
        return False
    rendered = []
    for block, face in zip(blocks, faces):
        rendered.append("\n".join(apply_headers(block, face, token)))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as handle:
        handle.write("\n\nALTERNATE\n\n".join(rendered) + "\n")
    return complete


def matches_render(data, version):
    # While a render is pending the PNG URL can serve an SVG placeholder.
    if not data.startswith(b"\x89PNG\r\n\x1a\n") or not data.endswith(b"IEND\xae\x42\x60\x82"):
        return False
    # The catalog appends the first eight SHA-256 digits of the stored PNG to its revision.
    fingerprint = re.fullmatch(r"\d+-([0-9a-f]{8})", version)
    return not fingerprint or hashlib.sha256(data).hexdigest().startswith(fingerprint.group(1))


def pending_images(slug, card, entry):
    token = is_token(card)
    versions = entry.get("images", {})
    for index, face in enumerate(faces_of(card)):
        if not face["image"]:
            continue
        key = face["name"]
        if entry.get("helper"):
            # A reference may reuse a card's name, or the same title on both sides.
            key = "back" if index else "front"
            target = os.path.join(PICS_DIR, "helpers", slug, key + ".png")
        elif token:
            # Forge looks token pictures up as <collector number>_<token script>
            number = entry.get("forge_number") if entry.get("pool") else card["collector_number"]
            target = os.path.join(TOKEN_PICS_DIR, number + "_" + script_name(slug) + ".png")
        else:
            target = os.path.join(PICS_DIR, face["name"] + ".fullborder.png")
        version = image_version(face["image"])
        if versions.get(key) == version and os.path.isfile(target):
            with open(target, "rb") as handle:
                if matches_render(handle.read(), version):
                    continue
        yield face, target, version, key


def sync_images(slug, card, entry):
    for face, target, version, key in pending_images(slug, card, entry):
        req = urllib.request.Request(face["image"], headers={"User-Agent": "forge-elden-sync"})
        with urllib.request.urlopen(req, timeout=120) as resp:
            data = resp.read()
        if not matches_render(data, version):
            print("  PNG pending for %s. Retry ./sync.py pull %s after rendering." % (face["name"], slug))
            continue
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(target, "wb") as handle:
            handle.write(data)
        entry.setdefault("images", {})[key] = version
        print("  image  " + face["name"])


def known_subtypes():
    known = set()
    with open(TYPE_LISTS, encoding="utf-8") as handle:
        for line in handle:
            line = line.strip()
            if line and not line.startswith("["):
                known.add(line.split(":")[0])
    return known


def type_section(type_line):
    main = type_line.split("—")[0]
    for word, section in (("Creature", "CreatureTypes"), ("Planeswalker", "WalkerTypes"),
                          ("Land", "LandTypes"), ("Artifact", "ArtifactTypes"),
                          ("Enchantment", "EnchantmentTypes"), ("Instant", "SpellTypes"),
                          ("Sorcery", "SpellTypes")):
        if word in main:
            return section
    return "CreatureTypes"


def write_edition(manifest):
    """Only scripted cards and tokens belong in the edition."""
    scripted = {slug: entry for slug, entry in manifest["cards"].items() if not entry.get("helper")}
    known = known_subtypes()
    custom_types = {}
    rows = []
    token_rows = []
    # Pool cards have no collector number in the tool; they get a stable one from 901 on.
    taken = {entry.get("forge_number") for entry in scripted.values()}
    for slug in sorted(scripted):
        entry = scripted[slug]
        if entry.get("pool") and not entry.get("forge_number"):
            number = POOL_FIRST_NUMBER
            while str(number) in taken:
                number += 1
            entry["forge_number"] = str(number)
            taken.add(str(number))
    for slug, entry in scripted.items():
        number = entry.get("forge_number") if entry.get("pool") else entry["collector_number"]
        sort_key = (int(re.sub(r"\D", "", number) or 0), number)
        if entry.get("token"):
            token_rows.append((sort_key, "%s %s" % (number, script_name(slug))))
        else:
            rows.append((sort_key, "%s %s %s" % (number, RARITY.get(entry["rarity"], "S"), entry["fields"][0]["name"])))
        for face in entry["fields"]:
            if "—" not in face["type_line"]:
                continue
            for subtype in face["type_line"].split("—", 1)[1].split():
                if subtype not in known:
                    custom_types.setdefault(type_section(face["type_line"]), set()).add(subtype)
    # Token scripts written by hand (tokens the tool has no card for) can bring new subtypes too.
    if os.path.isdir(TOKENS_DIR):
        for name in sorted(os.listdir(TOKENS_DIR)):
            with open(os.path.join(TOKENS_DIR, name), encoding="utf-8") as handle:
                types = [line[6:].split() for line in handle if line.startswith("Types:")]
            for words in types:
                section = type_section(" ".join(word for word in words if word in MAIN_TYPES))
                for word in words:
                    if word not in MAIN_TYPES and word not in known:
                        custom_types.setdefault(section, set()).add(word)
    # Subtypes a script grants with AddType$ (Preceptor Seluvis's Puppets) are declared as creature types.
    for entry in scripted.values():
        path = os.path.join(HERE, entry.get("script", ""))
        if not os.path.isfile(path):
            continue
        with open(path, encoding="utf-8") as handle:
            for granted in re.findall(r"AddType\$ ([^|\n]+)", handle.read()):
                for word in granted.replace("&", " ").split():
                    if word not in MAIN_TYPES and word not in known:
                        custom_types.setdefault("CreatureTypes", set()).add(word)
    lines = ["[metadata]", "Code=" + FORGE_CODE, "Name=Elden Ring Set", "Date=2026-12-11", "Type=Custom", "", "[cards]"]
    lines += [row for _, row in sorted(rows)]
    if token_rows:
        lines += ["", "[tokens]"]
        lines += [row for _, row in sorted(token_rows)]
    for section in sorted(custom_types):
        lines += ["", "[" + section + "]"]
        for name in sorted(custom_types[section]):
            plural = "Ashes" if name == "Ash" else name + "s"
            lines.append(f"{name}:{plural}")
    os.makedirs(os.path.dirname(EDITION_FILE), exist_ok=True)
    with open(EDITION_FILE, "w", encoding="utf-8") as handle:
        handle.write("\n".join(lines) + "\n")


# ----------------------------------------------------------------- manifest

def load_manifest():
    if os.path.exists(MANIFEST):
        with open(MANIFEST, encoding="utf-8") as handle:
            return json.load(handle)
    return {"set": SET_CODE, "cards": {}, "skipped": {}}


def save_manifest(manifest):
    manifest["cards"] = dict(sorted(manifest["cards"].items()))
    manifest["skipped"] = dict(sorted(manifest.get("skipped", {}).items()))
    with open(MANIFEST, "w", encoding="utf-8") as handle:
        json.dump(manifest, handle, indent=2, ensure_ascii=False)
        handle.write("\n")


def classify(entry, card):
    """State of one tracked card compared with the tool."""
    if card is None:
        return "removed"
    if entry.get("helper", False) != (card.get("layout") == "helper"):
        return "layout changed"
    if card["custom"]["rev"] != entry["rev"]:
        if rules_hash(rules_snapshot(card)) != entry["rules_hash"]:
            return "rules changed"
        return "cosmetic change"
    if entry.get("needs_script"):
        return "needs script"
    return "in sync"


def field_diff(old, new):
    lines = []
    for index in range(max(len(old), len(new))):
        before = old[index] if index < len(old) else {}
        after = new[index] if index < len(new) else {}
        for key in RULES_FIELDS:
            if before.get(key, "") != after.get(key, ""):
                lines.append("  %s (face %d)" % (key, index + 1))
                lines.append("    was: " + before.get(key, "").replace("\n", " / "))
                lines.append("    now: " + after.get(key, "").replace("\n", " / "))
    return lines


def record(entry, card):
    snapshot = rules_snapshot(card)
    if is_token(card):
        entry["token"] = True
    entry["pool"] = card.get("set") == POOL_CODE
    entry.update({
        "id": card["id"],
        "oracle_id": card["oracle_id"],
        "collector_number": card["collector_number"],
        "rarity": card["rarity"],
        "status": card["custom"]["status"],
        "rev": card["custom"]["rev"],
        "rules_hash": rules_hash(snapshot),
        "fields": snapshot,
    })


# ----------------------------------------------------------------- commands

def cmd_status(manifest, remote, _args):
    counts = {}
    skipped = manifest.get("skipped", {})
    for slug in sorted(set(manifest["cards"]) | set(remote) | set(skipped)):
        entry = manifest["cards"].get(slug)
        card = remote.get(slug)
        if entry is None and slug in skipped:
            counts["skipped"] = counts.get("skipped", 0) + 1
            note = skipped[slug]
            if card is None:
                change = "  (no longer in the tool)"
            elif card["custom"]["rev"] != note["rev"]:
                changed = rules_hash(rules_snapshot(card)) != note["rules_hash"]
                change = "  (%s in the tool since, rev %s -> %s)" % (
                    "rules changed" if changed else "cosmetic change", note["rev"], card["custom"]["rev"])
            else:
                change = ""
            print("%-16s %-40s %s%s" % ("skipped", slug, note["reason"], change))
            continue
        state = "not in Forge" if entry is None else classify(entry, card)
        if state == "in sync" and any(pending_images(slug, card, entry)):
            state = "image pending"
        counts[state] = counts.get(state, 0) + 1
        if state in ("in sync", "not in Forge"):
            continue
        revs = "rev %s -> %s" % (entry["rev"], card["custom"]["rev"]) if card else ""
        if state == "image pending":
            revs = "run ./sync.py pull " + slug
        print("%-16s %-40s %s" % (state, slug, revs))
        if state == "rules changed":
            print("\n".join(field_diff(entry["fields"], rules_snapshot(card))))
    untracked = sorted(set(remote) - set(manifest["cards"]) - set(skipped))
    if untracked:
        print("not in Forge yet (%d): %s" % (len(untracked), ", ".join(untracked)))
    print("summary: " + ", ".join("%d %s" % (count, state) for state, count in sorted(counts.items())))


def cmd_pull(manifest, remote, args):
    slugs = args or sorted(manifest["cards"])
    update_edition = False
    for slug in slugs:
        entry = manifest["cards"].get(slug)
        card = remote.get(slug)
        if entry is None:
            sys.exit("%s is not tracked yet, use: sync.py add %s" % (slug, slug))
        state = classify(entry, card)
        if state == "removed":
            print("removed in tool, kept in Forge: " + slug)
            continue
        if state == "layout changed":
            sys.exit("%s changed between a helper and a scripted card. Review the conversion manually." % slug)
        if entry.get("helper"):
            record(entry, card)
            sync_images(slug, card, entry)
            continue
        update_edition = True
        if state == "rules changed":
            entry.setdefault("reviewed_fields", entry["fields"])
            entry["needs_script"] = True
            print("rules changed  " + slug + "  rev %s -> %s" % (entry["rev"], card["custom"]["rev"]))
            print("\n".join(field_diff(entry["fields"], rules_snapshot(card))))
        elif state == "cosmetic change":
            print("cosmetic       " + slug + "  rev %s -> %s" % (entry["rev"], card["custom"]["rev"]))
        record(entry, card)
        write_script(slug, card, create=False)
        sync_images(slug, card, entry)
    if update_edition:
        write_edition(manifest)


def cmd_add(manifest, remote, args):
    if not args:
        sys.exit("usage: sync.py add slug [...]")
    for slug in args:
        card = remote.get(slug)
        if card is None:
            sys.exit("no such card in the tool: " + slug)
        if slug in manifest["cards"]:
            print("already tracked: " + slug)
            continue
        if slug in manifest.get("skipped", {}):
            sys.exit("%s is marked as skipped (%s), use: sync.py unskip %s" % (
                slug, manifest["skipped"][slug]["reason"], slug))
        if card.get("layout") == "helper":
            entry = {"helper": True}
            record(entry, card)
            manifest["cards"][slug] = entry
            sync_images(slug, card, entry)
            print("helper         " + slug)
            continue
        path = script_path(slug, is_token(card))
        existed = os.path.exists(path)
        entry = {"script": os.path.relpath(path, HERE)}
        record(entry, card)
        complete = write_script(slug, card, create=True)
        entry["needs_script"] = not (existed or complete)
        if entry["needs_script"]:
            entry["reviewed_fields"] = []
        manifest["cards"][slug] = entry
        write_edition(manifest)  # assigns the pool number a token picture is named after
        sync_images(slug, card, entry)
        print("%-14s %s" % ("needs script" if entry["needs_script"] else "ready", slug))


def cmd_done(manifest, _remote, args):
    for slug in args:
        entry = manifest["cards"].get(slug)
        if entry is None:
            sys.exit("not tracked: " + slug)
        if entry.get("helper"):
            sys.exit("helper has no script to review: " + slug)
        entry["needs_script"] = False
        entry.pop("reviewed_fields", None)
        print("reviewed at rev %s: %s" % (entry["rev"], slug))


def cmd_show(manifest, _remote, args):
    for slug in args:
        entry = manifest["cards"].get(slug)
        if entry is None:
            sys.exit("not tracked: " + slug)
        if entry.get("helper"):
            print(slug + ": reference images only, rev %s" % entry["rev"])
            continue
        if not entry.get("needs_script"):
            print(slug + ": script is reviewed for rev %s" % entry["rev"])
            continue
        print(slug + ": abilities need review, text since the last reviewed script:")
        print("\n".join(field_diff(entry.get("reviewed_fields", []), entry["fields"])))


def cmd_skip(manifest, remote, args):
    if len(args) < 2:
        sys.exit("usage: sync.py skip slug reason")
    slug, reason = args[0], " ".join(args[1:])
    card = remote.get(slug)
    if card is None:
        sys.exit("no such card in the tool: " + slug)
    if slug in manifest["cards"]:
        sys.exit("%s is already implemented; remove its script and manifest entry first" % slug)
    manifest.setdefault("skipped", {})[slug] = {
        "name": card["name"],
        "reason": reason,
        "date": datetime.date.today().isoformat(),
        "rev": card["custom"]["rev"],
        "rules_hash": rules_hash(rules_snapshot(card)),
    }
    print("skipped: %s (%s)" % (slug, reason))


def cmd_unskip(manifest, _remote, args):
    for slug in args:
        if manifest.get("skipped", {}).pop(slug, None) is None:
            sys.exit("not marked as skipped: " + slug)
        print("no longer skipped: " + slug)


COMMANDS = {"skip": cmd_skip, "unskip": cmd_unskip, "status": cmd_status, "pull": cmd_pull, "add": cmd_add, "done": cmd_done, "show": cmd_show}


def main():
    if len(sys.argv) < 2 or sys.argv[1] not in COMMANDS:
        sys.exit(__doc__)
    command = sys.argv[1]
    manifest = load_manifest()
    remote = fetch_remote() if command in ("status", "pull", "add", "skip") else {}
    COMMANDS[command](manifest, remote, sys.argv[2:])
    if command != "status" and command != "show":
        save_manifest(manifest)


if __name__ == "__main__":
    main()
