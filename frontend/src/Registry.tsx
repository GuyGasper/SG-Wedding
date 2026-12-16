export function Registry({ registryUrl }: { registryUrl: string | null }) {
  return (
    <main id="content" className="registry-page" aria-label="Gift registry">
      <p className="registry-script">a little something for our next chapter</p>
      <h1>Registry</h1>
      <div className="registry-divider" aria-hidden="true" />
      <p className="registry-intro">
        Celebrating with you is the greatest gift. If you would like to give something more,
        we’ve gathered a few favorites for our home together.
      </p>
      <section className="registry-provider" aria-label="The Knot registry">
        <h2><img className="registry-provider-logo" src="/images/the-knot-wordmark.svg" alt="The Knot" width="224" height="50" /></h2>
        {registryUrl ? <>
          <p>Browse our gift list and choose something you love.</p>
          <a className="registry-button" href={registryUrl} target="_blank" rel="noopener noreferrer"
            aria-label="View our registry on The Knot (opens in a new tab)">
            View our registry <span aria-hidden="true">↗</span>
          </a>
        </> : <p role="status">Our gift list is coming together. Please check back soon.</p>}
      </section>
      <p className="registry-thanks">Thank you for being part of our story.</p>
    </main>
  );
}
