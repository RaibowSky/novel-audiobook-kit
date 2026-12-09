# One-command deploy of the site to Cloudflare, behind Cloudflare Access (login).
#   python tools/deploy_site.py [--name audiobook] [--emails a@x.com,b@y.com] [--account ACCOUNT_ID]
# Needs Node.js. Sign in once to both CLIs, with the same Cloudflare account (each opens a browser page):
#   npx wrangler login
#   npx -y cf@1 auth login
#
# Fail-closed: the site is never reachable without login, even if a step fails.
#   0. checks both logins point at the same account, the emails, and that Access can be configured
#   1. site/wrangler.jsonc from the example (Worker name = --name)
#   2. the D1 database (progress / reports) and its tables
#   3. first deploy of a new Worker with every public URL switched OFF
#   4. a Cloudflare Access application on the whole Worker (all its URLs), allowing only --emails
#      (default: the email of your Cloudflare account)
#   5. the real deploy (URLs on), then it opens the site without logging in and requires a redirect to the
#      Access login page. Anything else is reported as an error.
# Safe to run again: it reuses the database and the Access application it finds.
# Your account needs a Zero Trust organization (free for up to 50 users). If step 0 says Access cannot be read,
# open https://one.dash.cloudflare.com once, pick a team name and the Free plan, then run this again.
import os, re, sys, json, time, shutil, argparse, subprocess, urllib.request, urllib.error

SITE = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'site')
CFG = os.path.join(SITE, 'wrangler.jsonc')
EMAIL = re.compile(r'[^@\s,;"&|<>^%]+@[^@\s,;"&|<>^%]+\.[^@\s,;"&|<>^%]+')

ap = argparse.ArgumentParser(description='Deploy the audiobook site behind Cloudflare Access.', allow_abbrev=False)
ap.add_argument('--name', help='Worker name for a new site/wrangler.jsonc (default: audiobook)')
ap.add_argument('--emails', help='comma-separated emails allowed to log in (default: your Cloudflare email)')
ap.add_argument('--account', help='Cloudflare account ID (only needed if you have several accounts)')
A = ap.parse_args()

NPX = shutil.which('npx') or sys.exit('Node.js (npx) is not installed')
ENV = dict(os.environ, NO_COLOR='1', FORCE_COLOR='0', CI='1')
CF = ['cf@1']; WR = ['wrangler@4']

def run(cmd, check=True):
    r = subprocess.run([NPX, '-y'] + cmd, cwd=SITE, env=ENV, stdin=subprocess.DEVNULL, capture_output=True,
                       text=True, encoding='utf-8', errors='replace')
    if check and r.returncode:
        err = re.sub(r'\x1b\[[0-9;]*m', '', r.stderr.strip() or r.stdout.strip())
        die(f'failed: npx {" ".join(cmd[:5])}\n{err[-1500:]}')
    return r

def as_json(text):
    """The JSON value a CLI printed, ignoring banners or warnings around it."""
    try: return json.loads(text)
    except ValueError: pass
    dec = json.JSONDecoder()
    for m in re.finditer(r'^[ \t]*([\[{])', text, re.M):
        try: return dec.raw_decode(text, m.start(1))[0]
        except ValueError: continue
    return None

def cfj(cmd, want=(list, dict)):
    r = run(CF + cmd); v = as_json(r.stdout)
    if not isinstance(v, want): die(f'unexpected output from cf {" ".join(cmd[:4])}:\n{r.stdout[-800:]}')
    return v

PUBLIC_DEPLOYED = False
def die(msg):
    if PUBLIC_DEPLOYED:
        msg += ('\n\n*** WARNING: the site is deployed but Access could not be confirmed, so it may be PUBLIC. ***\n'
                'Fix the problem and run this again, or take it down now with:  npx wrangler delete  (in site/)')
    sys.exit(msg)

def jsonc(text):
    """Parse wrangler.jsonc: drop // and /* */ comments outside strings, and trailing commas."""
    out, i, n, q = [], 0, len(text), False
    while i < n:
        c = text[i]
        if q:
            out.append(c)
            if c == '\\': out.append(text[i + 1]); i += 1
            elif c == '"': q = False
        elif c == '"': q = True; out.append(c)
        elif text.startswith('//', i): i = text.find('\n', i); i = n if i < 0 else i; continue
        elif text.startswith('/*', i): i = text.find('*/', i) + 2; continue
        else: out.append(c)
        i += 1
    return json.loads(re.sub(r',(\s*[}\]])', r'\1', ''.join(out)))

# ---- 0. checks: nothing is created before all of these pass ----
emails = [e.strip() for e in (A.emails or '').split(',') if e.strip()]
bad = [e for e in emails if not EMAIL.fullmatch(e)]
if bad: sys.exit('not an email address: ' + ', '.join(bad) + '   (separate several with commas)')
if A.emails is not None and not emails: sys.exit('--emails is empty')
me = as_json(run(CF + ['auth', 'whoami'], check=False).stdout) or {}
if not me.get('authenticated'): sys.exit('sign in first:  npx -y cf@1 auth login')
wme = as_json(run(WR + ['whoami', '--json'], check=False).stdout) or {}
if not wme.get('loggedIn'): sys.exit('sign in first:  npx wrangler login')
cf_acc = {a['id'] for a in me.get('accounts', [])}; wr_acc = {a['id'] for a in wme.get('accounts', [])}
both = cf_acc & wr_acc
acct = A.account or (both.pop() if len(both) == 1 else None)
if not acct or acct not in cf_acc or acct not in wr_acc:
    sys.exit('wrangler and cf must be signed in to the same Cloudflare account'
             + ('' if len(both) < 2 else '; you have several, pick one with --account ID'))
ENV['CLOUDFLARE_ACCOUNT_ID'] = acct
if not emails:
    if not me.get('email'): sys.exit('could not read your account email; pass --emails')
    emails = [me['email']]

def access_apps():
    apps, page = [], 1
    while True:
        r = run(CF + ['zero-trust', 'access', 'applications', 'list', '--per-page', '100', '--page', str(page)], check=False)
        v = as_json(r.stdout)
        if r.returncode or not isinstance(v, list):
            die('cannot read your Access applications. If you have never used Cloudflare Zero Trust, open '
                'https://one.dash.cloudflare.com once, choose a team name and the Free plan, then run this again.\n'
                + (r.stderr.strip() or r.stdout.strip())[-800:])
        apps += v
        if len(v) < 100: return apps
        page += 1
access_apps()   # fails here, before anything is deployed, if Access is not usable

# ---- 1. config ----
if not os.path.exists(CFG):
    s = open(os.path.join(SITE, 'wrangler.example.jsonc'), encoding='utf-8').read()
    n = A.name or 'audiobook'
    if not re.fullmatch(r'[a-z0-9-]{1,50}', n): sys.exit('--name: lowercase letters, digits and -')
    s = s.replace('"name": "audiobook"', f'"name": "{n}"').replace('"database_name": "audiobook"', f'"database_name": "{n}"')
    open(CFG, 'w', encoding='utf-8').write(s); print('created site/wrangler.jsonc')
s = open(CFG, encoding='utf-8').read(); conf = jsonc(s)
NAME = conf['name']
if A.name and A.name != NAME: sys.exit(f'site/wrangler.jsonc already names the Worker "{NAME}", not "{A.name}"; edit or delete it first')
DB = conf['d1_databases'][0]['database_name']
if conf.get('preview_urls') is not False: print('note: add "preview_urls": false to site/wrangler.jsonc (Access covers them anyway)')

# ---- 2. database ----
if conf['d1_databases'][0].get('database_id') in (None, '', 'PASTE-YOUR-DATABASE-ID'):
    found = [d for d in cfj(['d1', 'list'], list) if d.get('name') == DB]
    if found: uuid = found[0]['uuid']; print(f'reusing the existing database "{DB}"')
    else: uuid = cfj(['d1', 'create', '--name', DB], dict)['uuid']; print(f'created database "{DB}"')
    s = s.replace('PASTE-YOUR-DATABASE-ID', uuid); open(CFG, 'w', encoding='utf-8').write(s); conf = jsonc(s)
run(WR + ['d1', 'migrations', 'apply', DB, '--remote'])
print('tables ready')

# ---- 3 + 4. make sure Access protects the Worker before any URL is switched on ----
def worker_id():
    for _ in range(5):
        hit = [w for w in cfj(['workers', 'scripts', 'search', '--name', NAME], list) if w.get('script_name') == NAME]
        if hit: return hit[0]['id']
        time.sleep(3)
    return None
def protecting(wid):
    return [a for a in access_apps() if any(d.get('type') == 'worker' and d.get('worker_id') == wid for d in (a.get('destinations') or []))]

wid = worker_id()
if not wid or not protecting(wid):
    if not wid:   # brand-new Worker: upload it with every URL off, so it exists but answers nowhere
        closed = dict(conf, workers_dev=False, preview_urls=False); closed.pop('routes', None); closed.pop('route', None)
        tmp = os.path.join(SITE, '.wrangler.closed.json'); json.dump(closed, open(tmp, 'w', encoding='utf-8'))
        try: run(WR + ['deploy', '-c', tmp])
        finally: os.remove(tmp)
        wid = worker_id() or die(f'uploaded the Worker but cannot find "{NAME}" in your account')
        print('uploaded the Worker with all URLs off')
    else:
        PUBLIC_DEPLOYED = True   # it already exists without Access: it may be public right now
    body = {'type': 'self_hosted', 'name': NAME, 'session_duration': '720h',
            'destinations': [{'type': 'worker', 'worker_id': wid}],
            'policies': [{'name': 'listeners', 'decision': 'allow', 'include': [{'email': {'email': e}} for e in emails]}]}
    cfj(['zero-trust', 'access', 'applications', 'create', '--body', json.dumps(body)], dict)
    print('Access on: ' + ', '.join(emails) + ' may log in')
else:
    print('Access already protects this Worker' + (' (--emails NOT applied; edit the list at https://one.dash.cloudflare.com'
          ' > Access > Applications)' if A.emails else ''))

# ---- 5. the real deploy, then prove the site asks for a login ----
PUBLIC_DEPLOYED = True
out = run(WR + ['deploy']).stdout
urls = sorted(set(u.rstrip('/.,)') for u in re.findall(r'https://[^\s\'"<>]+', out) if 'developers.cloudflare.com' not in u))
if not urls: die('deployed, but wrangler printed no URL to check')

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k): return None
opener = urllib.request.build_opener(NoRedirect)
def login_wall(u):
    try: r = opener.open(urllib.request.Request(u + '/api/progress', headers={'User-Agent': 'deploy-check'}), timeout=15); code, loc = r.status, ''
    except urllib.error.HTTPError as e: code, loc = e.code, e.headers.get('Location') or ''
    except Exception as e: return False, str(e)[:80]
    return code in (301, 302, 303, 307) and '.cloudflareaccess.com' in loc, f'HTTP {code}'
for u in urls:
    for i in range(12):
        ok, why = login_wall(u)
        if ok: break
        time.sleep(5)
    if not ok: die(f'{u} did not redirect to the Access login ({why})')
    print('login required:', u)
PUBLIC_DEPLOYED = False
print('\ndone. open', urls[0])
