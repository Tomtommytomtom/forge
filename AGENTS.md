# Elden Ring playtesting

## Working in this fork

- Use the local checkout of `Tomtommytomtom/forge` on `master`. Check the working tree, fetch
  `origin` and fast-forward from `origin/master` when possible. Preserve other work in progress.
- Keep each change small. Test it, commit the relevant files, push to this fork's `master` and
  verify the remote commit. If the remote advanced, integrate its changes and retest. Never force
  push or open a pull request against Card-Forge.
- The set-design app has its own repository and uses `main`. Pushing there starts its deployment
  workflow. Card edits happen in the live design tool and have their own revision history.

## Cards and decks

- Read [the sync and testing guide](elden-ring/README.md) before editing. The Elden Ring MTG
  Set Design tool owns the designs. Read `get_card` and `card_history` before changing a card.
  For a sync, use the existing design as written. For a requested design change, update the tool
  first, give the reason and verify the resulting revision.
- Sync the affected slugs into Forge. Check the actual abilities and tests before marking scripts
  reviewed. A matching revision alone cannot prove that the abilities work.
- MTG Cube Editor owns the approved precon lists. Check card identities and quantities before
  playtesting. See [the precon workflow](.claude/skills/elr-precon-deck/SKILL.md) for deck work.
- Report the pushed commit and any outstanding differences between the live tools and Forge.
  A Git push cannot restore the live database or the local image cache.
