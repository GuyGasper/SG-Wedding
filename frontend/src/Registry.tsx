import { useCallback, useEffect, useRef, useState } from 'react';

const registryUrl = 'https://www.myregistry.com/wedding-registry/guy-gasper-and-sarah-eisenman-wauwatosa-wi/5848991';

type Gift = {
  id: string; title: string; store: string; imageUrl: string | null; price: number | null; currency: string;
  desired: number | null; received: number | null; favorite: boolean;
  status: 'AVAILABLE' | 'PARTIALLY_PURCHASED' | 'PURCHASED' | 'UNAVAILABLE' | 'UNKNOWN'; purchaseUrl: string;
};
type CashGift = { id: string; title: string; purchasedAmount: number | null; amountLimit: number | null; currency: string; contributeUrl: string };
type GiftList = { gifts: Gift[]; cashGifts: CashGift[]; linkedRegistryCount: number; checkedAt: string; stale: boolean };

function money(value: number, currency: string) {
  try { return new Intl.NumberFormat('en-US', { style: 'currency', currency, maximumFractionDigits: 2 }).format(value); }
  catch { return `${value.toFixed(2)} ${currency}`; }
}

function GiftIcon() {
  return <svg viewBox="0 0 48 48" fill="none" stroke="currentColor" strokeWidth="1.4" aria-hidden="true">
    <path d="M8 22h32v20H8zM5 15h38v7H5zM24 15v27M24 15c-16 0-17-13-9-11 5 1 9 11 9 11Zm0 0c16 0 17-13 9-11-5 1-9 11-9 11Z" />
  </svg>;
}

function GiftImage({ src, title }: { src: string | null; title: string }) {
  const [failed, setFailed] = useState(false);
  useEffect(() => setFailed(false), [src]);
  return <div className="registry-product-art">
    {src && !failed ? <img src={src} alt={title} width="400" height="400" loading="lazy" decoding="async" referrerPolicy="no-referrer" onError={() => setFailed(true)} /> : <GiftIcon />}
  </div>;
}

function GiftCard({ gift }: { gift: Gift }) {
  const status = { AVAILABLE: 'Available', PARTIALLY_PURCHASED: 'Partially purchased', PURCHASED: 'Purchased', UNAVAILABLE: 'Currently unavailable', UNKNOWN: 'Check availability' }[gift.status];
  const closed = gift.status === 'PURCHASED' || gift.status === 'UNAVAILABLE';
  const showCounts = gift.desired !== null && gift.received !== null
    && !(gift.status === 'PURCHASED' && gift.received < gift.desired);
  return <article className="registry-product" aria-label={gift.title}>
    <GiftImage src={gift.imageUrl} title={gift.title} />
    <div className="registry-product-store">{gift.store || 'From our gift list'}{gift.favorite && <span className="registry-favorite" aria-label="A favorite gift"> ♡</span>}</div>
    <h3>{gift.title}</h3>
    <p className="registry-product-price">{gift.price !== null ? money(gift.price, gift.currency) : 'See price on MyRegistry'}</p>
    <div className="registry-product-progress">
      <span className={`registry-gift-status registry-gift-status--${gift.status.toLowerCase()}`}>{status}</span>
      {showCounts && <span className="registry-quantity">{gift.received} of {gift.desired} purchased</span>}
    </div>
    {closed ? <button className="registry-gift-button" disabled>{status}</button>
      : <a className="registry-gift-button" href={gift.purchaseUrl} target="_blank" rel="noopener noreferrer"
          aria-label={`View ${gift.title} on MyRegistry (opens in a new tab)`}>View gift <span aria-hidden="true">↗</span></a>}
  </article>;
}

export function Registry() {
  const [data, setData] = useState<GiftList | null>(null);
  const [error, setError] = useState(false);
  const [refreshing, setRefreshing] = useState(true);
  const [query, setQuery] = useState('');
  const [availableOnly, setAvailableOnly] = useState(false);
  const request = useRef<AbortController | null>(null);
  const busy = useRef(false);
  const lastRequest = useRef(0);
  const load = useCallback(async () => {
    if (busy.current) return;
    busy.current = true;
    lastRequest.current = Date.now();
    const controller = new AbortController();
    request.current = controller;
    setRefreshing(true);
    try {
      const response = await fetch('/api/registry/gifts', { signal: controller.signal, cache: 'no-store' });
      if (!response.ok) throw new Error('Registry unavailable');
      const list = await response.json() as GiftList;
      if (!Array.isArray(list.gifts) || !Array.isArray(list.cashGifts) || !Number.isFinite(Date.parse(list.checkedAt))) throw new Error('Invalid gift list');
      if (!controller.signal.aborted) { setData(list); setError(false); }
    } catch {
      if (!controller.signal.aborted) setError(true);
    } finally {
      busy.current = false;
      if (!controller.signal.aborted) setRefreshing(false);
    }
  }, []);
  useEffect(() => {
    void load();
    const refreshVisible = () => { if (document.visibilityState === 'visible' && Date.now() - lastRequest.current >= 15_000) void load(); };
    const timer = window.setInterval(refreshVisible, 60_000);
    window.addEventListener('focus', refreshVisible);
    document.addEventListener('visibilitychange', refreshVisible);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener('focus', refreshVisible);
      document.removeEventListener('visibilitychange', refreshVisible);
      request.current?.abort();
    };
  }, [load]);
  const matches = (title: string, store = '') => `${title} ${store}`.toLowerCase().includes(query.trim().toLowerCase());
  const gifts = data?.gifts.filter(gift => matches(gift.title, gift.store)
    && (!availableOnly || gift.status === 'AVAILABLE' || gift.status === 'PARTIALLY_PURCHASED')) ?? [];
  const cash = data?.cashGifts.filter(gift => matches(gift.title)) ?? [];
  const empty = data && data.gifts.length === 0 && data.cashGifts.length === 0;
  const stale = error || data?.stale;
  return (
    <main id="content" className="registry-page" aria-label="Gift registry">
      <p className="registry-script">a little something for our next chapter</p>
      <h1>Registry</h1>
      <div className="registry-divider" aria-hidden="true" />
      <p className="registry-intro">
        Celebrating with you is the greatest gift. If you would like to give something more,
        we’ve gathered a few favorites for our home together.
      </p>
      <section className="registry-provider" aria-label="Gift list" aria-busy={refreshing}>
        <header className="registry-provider-header">
          <a className="registry-provider-brand" href={registryUrl} target="_blank" rel="noopener noreferrer" aria-label="View registry (opens in a new tab)">
            Gift list via MyRegistry.com <span aria-hidden="true">↗</span>
          </a>
        </header>
        <div className="registry-tools">
          <label className="registry-search"><span className="registry-link-note">Find a gift</span>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true"><circle cx="10" cy="10" r="6.5" /><path d="m15 15 6 6" /></svg>
            <input type="search" placeholder="Find a gift" value={query} onChange={event => setQuery(event.target.value)} />
          </label>
          <label className="registry-filter"><input type="checkbox" checked={availableOnly} onChange={event => setAvailableOnly(event.target.checked)} />Show available gifts</label>
        </div>
        <div className="registry-feedback" role="status" aria-live="polite">
          {!data && !error && <p>Gathering our favorites…</p>}
          {stale && <p className="registry-notice">{data ? 'We couldn’t check for updates. These details may have changed.' : 'Our gift list is temporarily unavailable here.'} <a href={registryUrl} target="_blank" rel="noopener noreferrer">Check the latest on MyRegistry ↗</a></p>}
          {empty && !stale && <p className="registry-empty">Our gift list is coming together. Please check back soon.</p>}
          {data && !empty && !gifts.length && !cash.length && <p className="registry-empty">No matching gifts. Try another search or show all gifts.</p>}
        </div>
        <div className="registry-products">
          {gifts.map(gift => <GiftCard key={gift.id} gift={gift} />)}
          {cash.map(gift => <article className="registry-product" key={gift.id} aria-label={gift.title}>
            <GiftImage src={null} title={gift.title} />
            <div className="registry-product-store">A little toward something special</div>
            <h3>{gift.title}</h3>
            <p className="registry-product-price">Cash gift</p>
            <div className="registry-product-progress"><span className="registry-gift-status">Contributions welcome</span>
              {gift.purchasedAmount !== null && <span className="registry-quantity">{money(gift.purchasedAmount, gift.currency)}{gift.amountLimit !== null && gift.amountLimit > 0 ? ` of ${money(gift.amountLimit, gift.currency)}` : ''} contributed</span>}
            </div>
            <a className="registry-gift-button" href={gift.contributeUrl} target="_blank" rel="noopener noreferrer" aria-label={`Contribute to ${gift.title} on MyRegistry (opens in a new tab)`}>Contribute <span aria-hidden="true">↗</span></a>
          </article>)}
        </div>
        {(data?.linkedRegistryCount ?? 0) > 0 && <p className="registry-linked">More store registries are available on <a href={registryUrl} target="_blank" rel="noopener noreferrer">MyRegistry ↗</a>.</p>}
        <footer className="registry-provider-footer">
          <div className="registry-freshness"><span>{data ? <>Last checked <time dateTime={data.checkedAt}>{new Date(data.checkedAt).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })}</time>{stale ? ' · updates delayed' : ''}</> : 'Gift details from MyRegistry'}</span>
            <button type="button" onClick={() => void load()} disabled={refreshing}>{refreshing ? 'Checking…' : 'Refresh gifts'}</button>
          </div>
          <p>Purchase through MyRegistry, and follow its prompts to mark your gift as purchased.</p>
        </footer>
      </section>
      <p className="registry-thanks">Thank you for being part of our story.</p>
    </main>
  );
}
