// A thin proxy to TMDB that adds this project's API key, so people using the Reprise apps
// don't need one. Only the three read-only calls the apps make are passed through.
const ALLOWED = [
  /^(movie|tv)\/\d+$/, // a title's details
  /^search\/multi$/, // search by name
  /^tv\/\d+\/season\/\d+$/, // a season's episodes
];

module.exports = async (req, res) => {
  if (req.method !== 'GET') return res.status(405).json({ error: 'GET only' });
  const path = [].concat(req.query.path || []).join('/');
  if (!ALLOWED.some((re) => re.test(path))) return res.status(404).json({ error: 'Not found' });
  if (!process.env.TMDB_TOKEN) return res.status(503).json({ error: 'Not configured' });

  console.log(`tmdb ${path}`); // the path only, to see the proxy is used
  const url = new URL(`https://api.themoviedb.org/3/${path}`);
  for (const [key, value] of Object.entries(req.query)) {
    if (key !== 'path') url.searchParams.set(key, [].concat(value)[0]);
  }
  try {
    const upstream = await fetch(url, {
      headers: { Authorization: `Bearer ${process.env.TMDB_TOKEN}`, Accept: 'application/json' },
    });
    // Titles change slowly; let the CDN keep answers for a day.
    if (upstream.ok) res.setHeader('Cache-Control', 'public, s-maxage=86400, stale-while-revalidate=604800');
    res.status(upstream.status).setHeader('Content-Type', 'application/json; charset=utf-8');
    res.send(await upstream.text());
  } catch {
    res.status(502).json({ error: 'TMDB unreachable' });
  }
};
