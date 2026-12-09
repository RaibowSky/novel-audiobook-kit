// Audiobook site on Cloudflare Workers: the player and audio are static assets; this Worker adds
//   /api/progress  per-listener reading position (synced across devices)
//   /api/reports   lines a listener marked as wrong (report mode in the player)
// plus HTTP Range support for the mp3 files (needed for seeking on iOS).
// Who is listening comes from Cloudflare Access (cf-access-authenticated-user-email). Without Access everyone
// shares one progress record ("guest"): put the site behind Access if more than one person uses it.
function parseRange(h, size) {
  const m = /bytes=(\d*)-(\d*)/.exec(h || "");
  if (!m) return null;
  let start, end;
  if (m[1] === "") { start = Math.max(0, size - Number(m[2])); end = size - 1; }
  else { start = Number(m[1]); end = m[2] === "" ? size - 1 : Math.min(Number(m[2]), size - 1); }
  return start <= end && start < size ? { start, end } : "bad";
}
const okBook = (b) => /^[a-z0-9]{1,20}$/.test(String(b || ""));

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const J = (o, st = 200) => new Response(JSON.stringify(o), { status: st, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" } });
    const who = (request.headers.get("cf-access-authenticated-user-email") || "guest").toLowerCase();

    if (url.pathname === "/api/progress") {
      if (!env.DB) return J({});
      if (request.method === "GET") {
        const { results } = await env.DB.prepare("SELECT book, num, pos, at FROM progress WHERE who = ?").bind(who).all();
        const out = {};
        for (const r of results) out[r.book] = { num: r.num, pos: r.pos, at: r.at };
        return J(out);
      }
      if (request.method === "POST") {
        const b = await request.json().catch(() => null);
        if (!b || !okBook(b.book) || !Number.isFinite(b.num) || !Number.isFinite(b.at)) return J({ error: "bad" }, 400);
        // an older update (from a device that was offline) never overwrites a newer one
        await env.DB.prepare(
          "INSERT INTO progress (who, book, num, pos, at) VALUES (?1, ?2, ?3, ?4, ?5) " +
          "ON CONFLICT (who, book) DO UPDATE SET num = excluded.num, pos = excluded.pos, at = excluded.at WHERE excluded.at > progress.at"
        ).bind(who, b.book, Math.floor(b.num), Math.max(0, Number(b.pos) || 0), Math.floor(b.at)).run();
        return J({ ok: true });
      }
      return J({ error: "method" }, 405);
    }

    if (url.pathname === "/api/reports") {
      if (!env.DB) return J({ error: "no database bound" }, 500);
      if (request.method === "GET") {
        const book = url.searchParams.get("book"), ch = Number(url.searchParams.get("ch"));
        if (!okBook(book) || !Number.isInteger(ch) || ch < 1) return J({ error: "bad" }, 400);
        return J((await env.DB.prepare("SELECT id, note FROM reports WHERE book = ? AND ch = ?").bind(book, ch).all()).results);
      }
      if (request.method === "POST") {
        const b = await request.json().catch(() => null);
        const ch = Number(b && b.ch);
        if (!b || !okBook(b.book) || !Number.isInteger(ch) || ch < 1 || !b.id) return J({ error: "bad" }, 400);
        const id = String(b.id).slice(0, 40);
        if (b.remove) {
          await env.DB.prepare("DELETE FROM reports WHERE book = ? AND ch = ? AND id = ?").bind(b.book, ch, id).run();
          return J({ ok: true, removed: true });
        }
        await env.DB.prepare("INSERT OR REPLACE INTO reports (book, ch, id, text, note, at, who) VALUES (?, ?, ?, ?, ?, ?, ?)")
          .bind(b.book, ch, id, String(b.text || "").slice(0, 500), String(b.note || "").slice(0, 500), new Date().toISOString(), who).run();
        return J({ ok: true });
      }
      return J({ error: "method" }, 405);
    }

    // static files; add Range support (the assets server answers whole files only)
    const res = await env.ASSETS.fetch(request);
    const range = request.headers.get("Range");
    const h = new Headers(res.headers);
    h.set("Accept-Ranges", "bytes");
    if (url.pathname.endsWith("index.json") || url.pathname.endsWith("books.json")) h.set("Cache-Control", "no-cache");
    if (!range || res.status !== 200 || request.method === "HEAD") return new Response(res.body, { status: res.status, headers: h });
    const buf = await res.arrayBuffer();
    const r = parseRange(range, buf.byteLength);
    if (!r) return new Response(buf, { status: 200, headers: h });
    if (r === "bad") { h.set("Content-Range", `bytes */${buf.byteLength}`); return new Response(null, { status: 416, headers: h }); }
    h.set("Content-Range", `bytes ${r.start}-${r.end}/${buf.byteLength}`);
    h.set("Content-Length", String(r.end - r.start + 1));
    return new Response(buf.slice(r.start, r.end + 1), { status: 206, headers: h });
  },
};
