import { useEffect, useState } from 'preact/hooks';
import { Pick, StepForm, anyOf, useRoll, type Step, type Ticket } from '../stepform';
import { ColourToggles, toggled } from '../symbols';
import type { Actions } from '../actions';
import type { Model } from '../model';
import type { QuestOptions } from '../protocol';
import { ICONS, Icon } from '../icons';
import { GeneratedBadge, generated } from './duels';
import type { ComponentChildren } from 'preact';
import { artUrl } from '../images';
import { t, formatNumber, type TextKey } from '../text';

/** How the starting pool's cards are chosen, matching mobile's four buttons. */
interface Distribution { poolType: string; colors: string; artifacts: boolean; completeSet: boolean; duplicates: boolean; boosters: number }

interface NewValue {
  difficulty?: number;
  fantasy?: boolean;
  commander?: boolean;
  world?: string;
  pool?: string;
  /** The pool's own choice: a format, a precon or a saved deck, by name. */
  choice?: string;
  distribution?: Distribution;
  /** "same" to match the starting pool, otherwise a pool type. */
  prizes?: string;
  prizeFormat?: string;
  allowUnlocks?: boolean;
}

/** Mobile's pool types, without its custom set chooser. */
const POOLS: [string, TextKey][] = [['Complete', 'lblUnrestricted'], ['Sanctioned', 'lblSanctionedFormat'], ['Casual', 'lblCasualOrArchivedFormat'],
  ['Precon', 'lblEventOrStartDeck'], ['SealedDeck', 'lblMySealedDeck'], ['DraftDeck', 'lblMyDraftDeck'], ['Cube', 'lblPredefinedCube']];
const PRIZES: [string, TextKey][] = [['same', 'lblSameAsStartingPool'], ['Complete', 'lblUnrestricted'], ['Sanctioned', 'lblSanctionedFormat'],
  ['Casual', 'lblCasualOrArchivedFormat']];
const DISTRIBUTIONS: [string, TextKey][] = [['BALANCED', 'lblBalanced'], ['RANDOM', 'lblTrueRandom'], ['RANDOM_BALANCED', 'lblSurpriseMe'],
  ['BOOSTERS', 'lblBoosters']];
const DISTRIBUTION_LINES: Record<string, TextKey> = { BALANCED: 'lblradBalanced', RANDOM: 'lblradRandom', RANDOM_BALANCED: 'lblradSurpriseMe',
  BOOSTERS: 'lblradBoosters' };
const POOL_LINES: Record<string, TextKey> = { Complete: 'lblWebQuestPoolCompleteLine', Sanctioned: 'lblWebQuestPoolSanctionedLine',
  Casual: 'lblWebQuestPoolCasualLine', Precon: 'lblWebQuestPoolPreconLine', SealedDeck: 'lblWebQuestPoolSealedLine', DraftDeck: 'lblWebQuestPoolDraftLine',
  Cube: 'lblWebQuestPoolCubeLine' };
const COMMANDER_WORLD = 'Random Commander';
/** The quest tile's art, also shown on the new quest's ticket. */
export const QUEST_ART = "c:Explorer's Scope|CMM|1";
const nameOf = (list: [string, TextKey][], id?: string) => { const found = list.find(([key]) => key === id); return found ? t(found[1]) : null; };
const DEFAULT_DISTRIBUTION: Distribution = { poolType: 'BALANCED', colors: '', artifacts: true, completeSet: false, duplicates: false, boosters: 10 };

/** Random as the first tile: the shared "?" mark, rolling through the tiles' names before it picks one. */
function RandomTile<T>({ from, name, pick, label = t('lblRandom'), line }: { from: T[]; name: (face: T) => string; pick: (face: T) => void; label?: string; line?: string }) {
  const { face, roll } = useRoll(from, pick);
  return (
    <button class="tile-choice qu-random-tile" onClick={roll}>
      <b class="qu-random"><i class="roll-mark">?</i>{face ? name(face) : label}</b>{line && <span>{line}</span>}
    </button>
  );
}
const tileName = ([, key]: [string, TextKey]) => t(key);

/** The names a pool type chooses from, or null for a pool type with no further choice. */
function choicesFor(options: QuestOptions, pool?: string): string[] | null {
  switch (pool) {
    case 'Sanctioned': return options.sanctioned;
    case 'Casual': return options.casual;
    case 'Precon': return options.precons;
    case 'SealedDeck': return options.sealedDecks;
    case 'DraftDeck': return options.draftDecks;
    case 'Cube': return options.cubes;
    default: return null;
  }
}

/** A starting pool built from a deck is that deck, so it has no distribution to choose. */
const fromDeck = (pool?: string) => pool === 'Precon' || pool === 'SealedDeck' || pool === 'DraftDeck' || pool === 'Cube';

/** A list of names that typing filters, for the long lists of formats and decks. An empty list says that nothing is saved. */
function Names({ names, pick, after, randoms = [{ label: t('lblRandom'), from: names }] }: {
  names: string[]; pick: (name: string) => void; after?: (name: string) => ComponentChildren; randoms?: { label: string; from: string[] }[];
}) {
  if (!names.length) return <p class="hint">{t('lblWebQuestNoneSaved')}</p>;
  return (
    <div class="qu-dist">
      <div class="tiles qu-randoms">{randoms.map(r => <RandomTile key={r.label} from={r.from} name={n => n} pick={pick} label={r.label} />)}</div>
      <Pick items={names.map(n => [n, n, after?.(n)])} placeholder={t('lblSearch')} pick={pick} />
    </div>
  );
}

function DistributionStep({ set }: { set: (d: Distribution) => void }) {
  const [d, setD] = useState<Distribution>(DEFAULT_DISTRIBUTION);
  const colours = new Set(d.colors.split('').filter(Boolean));
  return (
    <div class="qu-dist">
      <div class="tiles">
        {DISTRIBUTIONS.map(([id, name]) => (
          <button key={id} class="tile-choice" aria-pressed={d.poolType === id} onClick={() => setD({ ...d, poolType: id })}><b>{t(name)}</b><span>{t(DISTRIBUTION_LINES[id])}</span></button>
        ))}
      </div>
      {d.poolType === 'BALANCED' && (
        <div class="rows">
          <span>{t('lblStartingPoolColors')}</span>
          <ColourToggles label={t('lblStartingPoolColors')} colourless pressed={c => colours.has(c)}
            toggle={c => setD({ ...d, colors: [...toggled(colours, c)].join('') })} />
        </div>
      )}
      {d.poolType === 'BOOSTERS' && (
        <label class="rows">{t('lblBoosters')}
          <input type="number" min={1} max={99} value={d.boosters} onInput={e => setD({ ...d, boosters: Number(e.currentTarget.value) || 1 })} />
        </label>
      )}
      <div class="rows">
        {d.poolType !== 'RANDOM_BALANCED' && (
          <label class="qu-check"><input type="checkbox" checked={d.artifacts} onChange={e => setD({ ...d, artifacts: e.currentTarget.checked })} /> {t('lblIncludeArtifactsStartingPool')}</label>
        )}
        <label class="qu-check"><input type="checkbox" checked={d.completeSet} onChange={e => setD({ ...d, completeSet: e.currentTarget.checked })} /> {t('lblStartWithAllCards')}</label>
        <label class="qu-check"><input type="checkbox" checked={d.duplicates} onChange={e => setD({ ...d, duplicates: e.currentTarget.checked })} /> {t('lblAllowDuplicatesStartingPool')}</label>
      </div>
      <button class="primary" onClick={() => set(d)}>{t('lblContinue')}</button>
    </div>
  );
}

export function NewQuest({ model, actions }: { model: Model; actions: Actions }) {
  const [value, setValue] = useState<NewValue>({});
  // The name is asked last and is typed, not picked. Embark uses it as typed
  const [name, setName] = useState('');
  const [busy, setBusy] = useState(false);
  // An error from before the form opened belongs to the shelf. This form only shows errors after it sends
  const [sent, setSent] = useState(false);
  useEffect(() => { actions.questOptions(); }, []);
  useEffect(() => setBusy(false), [model.error]);
  const options = model.questOptions;
  if (!options) return <p class="muted pools-wait">{t('lblWebQuestReading')}</p>;
  const difficulty = value.difficulty === undefined ? null : options.difficulties[value.difficulty];
  const worldOf = (v: NewValue) => (v.commander ? COMMANDER_WORLD : v.world);
  // A world with its own sets builds the pool from them. Mobile's screen greys out the pool choices in this case
  const ownSets = (v: NewValue) => options.formatWorlds.includes(worldOf(v) ?? '');
  const prizesFrom = (v: NewValue) => (v.prizes === 'Sanctioned' ? options.sanctioned : v.prizes === 'Casual' ? options.casual : null);
  // A random pick never lands on a pool or prize type whose list of formats or decks is empty
  const pools = POOLS.filter(([id]) => choicesFor(options, id)?.length !== 0);
  const prizes = PRIZES.filter(([id]) => prizesFrom({ prizes: id })?.length !== 0);
  // Every step but the name. A difficulty already chosen is kept, since it sets the starting credits and cards
  const randomAll = () => setValue(v => {
    const r: NewValue = { difficulty: v.difficulty ?? Math.floor(Math.random() * options.difficulties.length), fantasy: Math.random() < 0.5,
      commander: v.commander, allowUnlocks: v.allowUnlocks ?? true };
    if (!r.commander) r.world = anyOf(options.worlds);
    if (!ownSets(r)) {
      r.pool = anyOf(pools)[0];
      const choices = choicesFor(options, r.pool);
      if (choices) r.choice = anyOf(choices);
    }
    if (ownSets(r) || !fromDeck(r.pool)) r.distribution = { ...DEFAULT_DISTRIBUTION, poolType: anyOf(DISTRIBUTIONS)[0] };
    r.prizes = anyOf(prizes)[0];
    const formats = prizesFrom(r);
    if (formats) r.prizeFormat = anyOf(formats);
    return r;
  });
  const complete = value.prizes !== undefined && (prizesFrom(value) === null || value.prizeFormat !== undefined);
  const ready = complete && name.trim().length > 0;
  const start = () => {
    if (!ready || busy) return;
    setBusy(true);
    setSent(true);
    const d = value.distribution;
    const pool = ownSets(value) ? 'Complete' : value.pool!;
    actions.questCreate({
      name: name.trim(), difficulty: value.difficulty!, fantasy: !!value.fantasy, commander: !!value.commander,
      world: worldOf(value)!, pool,
      format: pool === 'Sanctioned' || pool === 'Casual' ? value.choice : undefined, precon: pool === 'Precon' ? value.choice : undefined,
      savedDeck: fromDeck(pool) && pool !== 'Precon' ? value.choice : undefined,
      poolType: d?.poolType ?? 'BALANCED', colors: d?.colors ?? '', artifacts: d?.artifacts ?? true, completeSet: d?.completeSet ?? false,
      duplicates: d?.duplicates ?? false, boosters: d?.boosters ?? 0,
      prizes: value.prizes === 'same' ? undefined : value.prizes, prizeFormat: value.prizeFormat, allowUnlocks: value.allowUnlocks ?? true,
    });
  };
  const steps: Step<NewValue>[] = [
    {
      id: 'difficulty', label: t('lblDifficulty'), hint: '', fields: ['difficulty'],
      answer: v => (v.difficulty === undefined ? null : options.difficulties[v.difficulty].name),
      render: (_, set) => (
        <div class="tiles">
          {options.difficulties.map((d, i) => (
            <button key={d.name} class="tile-choice" onClick={() => set({ difficulty: i })}>
              <b>{d.name}</b><span>{t('lblWebQuestDifficultyLine', d.credits, d.commons, d.uncommons, d.rares)}</span>
            </button>
          ))}
        </div>
      ),
    },
    {
      id: 'mode', label: t('lblWebMatchBarMode'), hint: '', fields: ['fantasy', 'commander'],
      answer: v => (v.fantasy === undefined ? null : (v.fantasy ? t('rbFantasyMode') : t('lblClassicMode')) + (v.commander ? ` · ${t('rbCommanderSubformat')}` : '')),
      render: (v, set) => (
        <div class="qu-dist">
          <div class="tiles">
            <button class="tile-choice" onClick={() => set({ fantasy: true, commander: !!v.commander })}>
              <b>{t('rbFantasyMode')}</b><span>{t('lblWebQuestFantasyLine')}</span>
            </button>
            <button class="tile-choice" onClick={() => set({ fantasy: false, commander: !!v.commander })}>
              <b>{t('lblClassicMode')}</b><span>{t('lblWebQuestClassicLine')}</span>
            </button>
          </div>
          <label class="qu-check"><input type="checkbox" checked={!!v.commander} onChange={e => setValue({ ...v, commander: e.currentTarget.checked })} /> {t('rbCommanderSubformat')}</label>
        </div>
      ),
    },
    {
      // A Commander quest starts in the commander decks world, as on mobile
      id: 'world', label: t('lblStartingWorld'), hint: t('lblWebQuestWorldHint'), fields: ['world'], applies: v => !v.commander,
      answer: v => v.world ?? null,
      render: (_, set) => (
        <Names names={options.worlds} after={n => generated(n) && <GeneratedBadge />} pick={world => set({ world })}
          randoms={[{ label: t('lblWebQuestRandomAnyWorld'), from: options.worlds }, { label: t('lblWebQuestRandomHandMadeWorld'), from: options.worlds.filter(n => !generated(n)) }]} />
      ),
    },
    {
      id: 'pool', label: t('lblStartingPool'), hint: t('lblWebQuestPoolHint'), fields: ['pool'], applies: v => !ownSets(v),
      answer: v => nameOf(POOLS, v.pool),
      render: (_, set) => (
        <div class="tiles">
          <RandomTile from={pools} name={tileName} pick={([pool]) => set({ pool })} line={t('lblWebQuestPoolRandomLine')} />
          {POOLS.map(([id, name]) => (
            <button key={id} class="tile-choice" onClick={() => set({ pool: id })}><b>{t(name)}</b><span>{t(POOL_LINES[id])}</span></button>
          ))}
        </div>
      ),
    },
    {
      id: 'choice', label: t('lblWebQuestPoolChoice'), hint: '', fields: ['choice'], applies: v => !ownSets(v) && choicesFor(options, v.pool) !== null,
      answer: v => v.choice ?? null,
      render: (v, set) => <Names names={choicesFor(options, v.pool) ?? []} pick={choice => set({ choice })} />,
    },
    {
      id: 'distribution', label: t('lblStartingPoolDistribution'), short: t('lblDistribution'), hint: t('lblWebQuestDistributionHint'), fields: ['distribution'], applies: v => ownSets(v) || !fromDeck(v.pool),
      answer: v => (v.distribution ? nameOf(DISTRIBUTIONS, v.distribution.poolType) + (v.distribution.colors ? ` · ${v.distribution.colors.split('').join(' ')}` : '') : null),
      render: (_, set) => <DistributionStep set={distribution => set({ distribution })} />,
    },
    {
      id: 'prizes', label: t('lblPrizedCards'), hint: t('lblWebQuestPrizesHint'), fields: ['prizes', 'allowUnlocks'],
      answer: v => nameOf(PRIZES, v.prizes),
      render: (v, set) => (
        <div class="qu-dist">
          <p class="hint">{t('lblWebQuestPrizesExplain')}</p>
          <div class="tiles">
            <RandomTile from={prizes} name={tileName} pick={([id]) => set({ prizes: id, allowUnlocks: v.allowUnlocks ?? true })} />
            {PRIZES.map(([id, name]) => <button key={id} class="tile-choice" onClick={() => set({ prizes: id, allowUnlocks: v.allowUnlocks ?? true })}><b>{t(name)}</b></button>)}
          </div>
          <label class="qu-check"><input type="checkbox" checked={v.allowUnlocks ?? true} onChange={e => setValue({ ...v, allowUnlocks: e.currentTarget.checked })} /> {t('lblAllowUnlockAdEd')}</label>
        </div>
      ),
    },
    {
      id: 'prizeFormat', label: t('lblDefinedFormat'), hint: '', fields: ['prizeFormat'], applies: v => prizesFrom(v) !== null,
      answer: v => v.prizeFormat ?? null,
      render: (v, set) => <Names names={prizesFrom(v) ?? []} pick={prizeFormat => set({ prizeFormat })} />,
    },
    {
      id: 'name', label: t('MsgQuestNewName'), short: t('lblWebQuestName'), hint: t('lblWebQuestNameHint'), fields: [],
      answer: () => null,
      render: () => (
        <form class="rows" onSubmit={e => { e.preventDefault(); start(); }}>
          <input type="text" placeholder={t('lblWebQuestName')} aria-label={t('lblWebQuestName')} maxLength={60} autoFocus value={name} onInput={e => setName(e.currentTarget.value)} />
        </form>
      ),
    },
  ];
  const ticket: Ticket<NewValue> = {
    kicker: t('lblWebQuestNew'),
    title: v => name.trim() || worldOf(v) || t('lblQuestMode'),
    picture: () => <div class="qu-ticket-art" style={{ backgroundImage: `url("${artUrl(QUEST_ART)}")` }} />,
    rows: v => [
      [t('lblDifficulty'), difficulty?.name ?? null],
      [t('lblWebMatchBarMode'), v.fantasy === undefined ? null : (v.fantasy ? t('rbFantasyMode') : t('lblClassicMode')) + (v.commander ? ` · ${t('rbCommanderSubformat')}` : '')],
      [t('lblStartingWorld'), worldOf(v) ?? null, generated(worldOf(v)) && <GeneratedBadge />],
      [t('lblStartingPool'), ownSets(v) ? worldOf(v) ?? null : v.choice ?? nameOf(POOLS, v.pool)],
      [t('lblPrizedCards'), v.prizeFormat ?? nameOf(PRIZES, v.prizes)],
      [t('lblStartingCredits'), difficulty ? formatNumber(difficulty.credits) : null],
      [t('lblWebQuestStartingCards'), difficulty ? t('lblWebQuestStartingCardsLine', difficulty.commons, difficulty.uncommons, difficulty.rares) : null],
    ],
    note: '',
    extra: <button class="ticket-prefs" onClick={randomAll}><Icon d={ICONS.dice} />{t('lblWebQuestRandomAll')}</button>,
  };
  return (
    <div class="setup qu-new-quest">
      <StepForm steps={steps} value={value} onChange={setValue} ticket={ticket} action={t('lblEmbark')} busy={busy} ready={ready}
        problem={sent && model.error ? <span class="sentence taken">{model.error}</span> : null} submit={start} />
    </div>
  );
}
