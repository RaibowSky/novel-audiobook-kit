# Download the lines listeners marked in the player (報錯模式) from the site's D1 database.
#   python tools/reports.py BOOK_ID [out.json]        (runs `npx wrangler d1 execute` in site/, needs `wrangler login`)
# Then:  python tools/fix.py BOOK_ID --ids out.json    and   python tools/reports.py --clear BOOK_ID  when done.
import os, sys, json, subprocess
SITE_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'site')
DB = os.environ.get('KIT_DB', 'audiobook')   # the database_name in site/wrangler.jsonc

def d1(sql):
    r = subprocess.run(f'npx -y wrangler@4 d1 execute {DB} --remote --json --command "{sql}"', shell=True, cwd=SITE_DIR,
                       capture_output=True, text=True, encoding='utf-8', errors='replace')
    if r.returncode: sys.exit(r.stderr[-800:] or r.stdout[-800:])
    return json.loads(r.stdout)[0]['results']

args = sys.argv[1:]
if args and args[0] == '--clear':
    book = args[1]; assert book.isalnum()
    d1(f"DELETE FROM reports WHERE book = '{book}'"); print('cleared', book); sys.exit()
book = args[0]; assert book.isalnum()
rows = d1(f"SELECT ch, id, text, note, at FROM reports WHERE book = '{book}' ORDER BY ch, id")
out = args[1] if len(args) > 1 else f'reports_{book}.json'
json.dump(rows, open(out, 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
for r in rows: print(f"ch{r['ch']} {r['id']}: {r['text'][:40]}  [{r['note'] or ''}]")
print(len(rows), 'reports ->', out)
