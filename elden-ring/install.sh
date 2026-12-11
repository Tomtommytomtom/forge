#!/bin/bash
# Links the Elden Ring custom content in this folder into the local Forge user
# and cache directories (macOS paths), so Forge loads it on next start.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
USER_DIR="${FORGE_USER_DIR:-$HOME/Library/Application Support/Forge}"
CACHE_DIR="${FORGE_CACHE_DIR:-$HOME/Library/Caches/Forge}"

link() { # link <source> <target>
  mkdir -p "$(dirname "$2")"
  if [ -e "$2" ] && [ ! -L "$2" ]; then
    echo "skip: $2 exists and is not a symlink" >&2
    return
  fi
  ln -sfn "$1" "$2"
  echo "linked $2"
}

link "$HERE/custom/cards/elr" "$USER_DIR/custom/cards/elr"
[ -d "$HERE/custom/tokens/elr" ] && link "$HERE/custom/tokens/elr" "$USER_DIR/custom/tokens/elr"
for f in "$HERE"/custom/editions/*.txt; do
  link "$f" "$USER_DIR/custom/editions/$(basename "$f")"
done
link "$HERE/custom/pics/ELR" "$CACHE_DIR/pics/cards/ELR"
[ -d "$HERE/custom/tokenpics/ELR" ] && link "$HERE/custom/tokenpics/ELR" "$CACHE_DIR/pics/tokens/ELR"
link "$HERE/decks/constructed" "$USER_DIR/decks/constructed/elden-ring"
link "$HERE/decks/commander" "$USER_DIR/decks/commander/elden-ring"

# Custom cards are only legal in decks when this preference is on.
PREFS="$USER_DIR/preferences/forge.preferences"
if [ -f "$PREFS" ] && grep -q '^ALLOW_CUSTOM_CARDS_IN_DECKS_CONFORMANCE=false' "$PREFS"; then
  sed -i '' 's/^ALLOW_CUSTOM_CARDS_IN_DECKS_CONFORMANCE=false/ALLOW_CUSTOM_CARDS_IN_DECKS_CONFORMANCE=true/' "$PREFS"
  echo "enabled custom cards in deck conformance"
fi
