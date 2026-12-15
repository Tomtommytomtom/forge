import { useEffect, useRef, useState } from 'preact/hooks';
import { TYPES } from '../deck/catalogue';
import { TradePage, pickOf, type Pick, type TradeWords } from '../campaign/trade';
import { balance } from '../campaign/campaign';
import { packPicture } from '../boosterprint';
import { isPortrait } from '../form';
import { Select } from '../select';
import { store, stored } from '../storage';
import type { Actions } from '../actions';
import type { Model } from '../model';
import type { Product } from '../protocol';
import { formatNumber, t, type TextKey } from '../text';
import { CREDITS, Price } from './credits';

/** The token that marks where a sentence shows the credits coin. */
const COIN = '{CR}';

/** A product's picture. One the server has not downloaded is Forge's own printed wrapper with the product's name, as a draft's opening uses. */
function ProductPic({ product }: { product: Product }) {
  const [src, setSrc] = useState<string | null>(null);
  useEffect(() => {
    let here = true;
    void packPicture({ booster: product.image, title: product.name }).then(picture => { if (here) setSrc(picture); });
    return () => { here = false; };
  }, [product.image, product.name]);
  return <span class="qu-product-pic">{src && <img alt="" src={src} />}</span>;
}

/** The case's width, which the player sets by dragging its edge. */
const CASE_WIDTH_KEY = 'forge.shopCaseWidth';
const CASE_WIDTH = { least: 300, most: 720, start: 440 };
const CASE_SORTS: [string, TextKey][] = [['price', 'lblPrice'], ['name', 'lblName']];
/** The width each product takes on a shelf, gap included. */
const SLOT = 96;

/** The packs, boxes and decks that match the search, on a shelf for each kind. The player resizes the case by dragging its edge or with the arrow keys. */
function Case({ products, picked, toggle, have, text }: {
  products: Product[]; picked: Map<string, Pick>; toggle: (pick: Pick) => void; have: number; text: string;
}) {
  const [width, setWidth] = useState(() => {
    const kept = Number(stored(CASE_WIDTH_KEY));
    return kept ? Math.min(Math.max(kept, CASE_WIDTH.least), CASE_WIDTH.most) : CASE_WIDTH.start;
  });
  const [order, setOrder] = useState('price');
  const drag = useRef<{ x: number; width: number } | null>(null);
  const resize = (to: number) => {
    const next = Math.min(Math.max(Math.round(to), CASE_WIDTH.least), CASE_WIDTH.most);
    setWidth(next);
    store(CASE_WIDTH_KEY, String(next));
  };
  const words = text.trim().toLowerCase();
  const shown = (words ? products.filter(p => p.name.toLowerCase().includes(words)) : products)
    .slice().sort((a, b) => (order === 'price' ? a.price - b.price : 0) || a.name.localeCompare(b.name));
  if (!products.length) return null;
  const shelves = new Map<string, Product[]>();
  shown.forEach(p => shelves.set(p.kind, [...shelves.get(p.kind) ?? [], p]));
  // 34 is the case's padding, so a shelf row holds as many products as fit
  const perRow = Math.max(2, Math.floor((width - 34) / SLOT));
  return (
    <>
      <div class="qu-case-edge">
        <button aria-label={t('lblWebQuestResizeCase')} title={t('lblWebQuestResizeCase')}
          onPointerDown={e => { e.currentTarget.setPointerCapture(e.pointerId); drag.current = { x: e.clientX, width }; }}
          onPointerMove={e => { if (drag.current) resize(drag.current.width - (e.clientX - drag.current.x)); }}
          onPointerUp={() => { drag.current = null; }} onPointerCancel={() => { drag.current = null; }}
          onKeyDown={e => {
            if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
              e.preventDefault();
              resize(width + (e.key === 'ArrowLeft' ? SLOT : -SLOT));
            }
          }} />
      </div>
      <aside class="qu-case" style={{ width: `${width}px` }} aria-label={t('lblWebQuestProducts')}>
        <div class="qu-case-head">
          <h2>{t('lblWebQuestProducts')} <span>{formatNumber(shown.length)}</span></h2>
          <Select cls="sort-by" label={t('lblSort')} value={order} change={setOrder}
            choices={CASE_SORTS.map(([id, name]) => ({ value: id, label: t('lblWebSortBy', t(name)) }))} />
        </div>
        <div class="qu-case-shelves">
          {[...shelves].map(([kind, items]) => (
            <section key={kind} class="qu-shelf">
              <h3>{kind} <span>{formatNumber(items.length)}</span></h3>
              {Array.from({ length: Math.ceil(items.length / perRow) }, (_, row) => (
                <div key={row} class="qu-shelf-row" style={{ gridTemplateColumns: `repeat(${perRow}, minmax(0, 1fr))` }}>
                  {items.slice(row * perRow, (row + 1) * perRow).map(p => {
                    const on = picked.has(p.key);
                    const dear = !on && p.price > have;
                    return (
                      <button key={p.key} class={dear ? 'qu-product dear' : 'qu-product'} data-pick={p.key} aria-pressed={on} aria-disabled={dear}
                        onClick={() => { if (!dear) toggle({ key: p.key, name: p.name, value: p.price, count: 1, most: 1 }); }}>
                        <ProductPic product={p} />
                        <span class="qu-product-name">{p.name}</span>
                        <Price n={p.price} />
                      </button>
                    );
                  })}
                </div>
              ))}
            </section>
          ))}
        </div>
      </aside>
    </>
  );
}

/** The shop's packs, boxes and decks that match the search, in a row above the cards on a phone. Each one is picked whole, the same way as a card. */
function Products({ products, picked, toggle, have, text }: {
  products: Product[]; picked: Map<string, Pick>; toggle: (pick: Pick) => void; have: number; text: string;
}) {
  const words = text.trim().toLowerCase();
  const shown = words ? products.filter(p => p.name.toLowerCase().includes(words)) : products;
  if (!shown.length) return null;
  return (
    <div class="qu-products">
      <span class="qu-products-head">{t('lblWebQuestProducts')}</span>
      {shown.map(p => {
        const dear = !picked.has(p.key) && p.price > have;
        return (
          <button key={p.key} class={dear ? 'qu-product dear' : 'qu-product'} data-pick={p.key} aria-pressed={picked.has(p.key)} aria-disabled={dear}
            onClick={() => { if (!dear) toggle({ key: p.key, name: p.name, value: p.price, count: 1, most: 1 }); }}>
            <ProductPic product={p} />
            <span class="qu-product-kind">{p.kind}</span>
            <b>{p.name}</b>
            <Price n={p.price} />
          </button>
        );
      })}
    </div>
  );
}

/** The cards and products for sale. A purchase goes to the Collection tab. */
export function Shop({ model, actions }: { model: Model; actions: Actions }) {
  const words: Record<string, TradeWords> = {
    shop: {
      label: t('lblCardsForSale'),
      verb: n => t('lblWebQuestBuyN', n),
      title: n => t('lblWebQuestBuyTitle', n),
      // Desktop's shop lists the cards not owned first, then the dearest
      sorts: [['owned', 'lblWebTradeSortNotOwned'], ['price', 'lblPrice'], ['name', 'lblName'], ['mv', 'lblCMC']],
      row: price => `${COIN} ${price}`,
      confirm: (_, total) => t('lblWebQuestBuyConfirm', COIN, total),
      count: n => t('lblWebCatalogueLeft', n),
      short: n => t('lblWebQuestCreditsShort', formatNumber(n)),
    },
  };
  const products = (picked: Map<string, Pick>, toggle: (pick: Pick) => void, text: string) =>
    ({ products: model.trading?.products ?? [], picked, toggle, have: balance(model.campaignBar, CREDITS), text });
  return <TradePage model={model} actions={actions} icon={CREDITS} iconLabel={t('lblCredits')} token={COIN} words={words}
    types={TYPES} blocked="" rarities groupLabel={t('lblWebTradeAllSets')} goesTo="collection"
    side={(_, picked, toggle, text) => !isPortrait() && <Case {...products(picked, toggle, text)} />}
    top={(_, picked, toggle, __, text) => isPortrait() && <Products {...products(picked, toggle, text)} />} />;
}

/** The player's cards, where they are sold, as Conquest's Collection is where its cards are exiled. */
export function Collection({ model, actions }: { model: Model; actions: Actions }) {
  const words: Record<string, TradeWords> = {
    inventory: {
      label: t('lblYourCards'),
      verb: n => t('lblWebQuestSellN', n),
      title: n => t('lblWebQuestSellTitle', n),
      sorts: [['new', 'lblWebTradeSortNew'], ['price', 'lblPrice'], ['name', 'lblName'], ['mv', 'lblCMC']],
      row: price => `${COIN} ${price}`,
      confirm: (_, total) => t('lblWebQuestSellConfirm', COIN, total),
      pays: true,
      count: n => `×${n}`,
    },
  };
  const extras = model.trading?.extras ?? [];
  const extraCopies = extras.reduce((sum, row) => sum + (row.count ?? 1), 0);
  return <TradePage model={model} actions={actions} icon={CREDITS} iconLabel={t('lblCredits')} token={COIN} words={words}
    types={TYPES} blocked="" rarities groupLabel={t('lblWebTradeAllSets')}
    top={(_, __, ___, askAbout) => (
      <div class="qu-products qu-extras">
        <button disabled={!extras.length} title={t('lblWebQuestExtrasHint')} onClick={() => askAbout(extras.map(row => pickOf(row, row.count ?? 1)))}>
          {extraCopies ? t('lblWebQuestSellAllExtrasN', formatNumber(extraCopies)) : t('lblSellAllExtras')}
        </button>
      </div>
    )} />;
}
