# One-command deploy of the site to Cloudflare, behind Cloudflare Access (login) from the first minute.
#   python tools/deploy_site.py [--name audiobook] [--emails a@x.com,b@y.com]
# Needs Node.js. Sign in once to both CLIs (each opens a browser page):
#   npx wrangler login
#   npx -y cf@latest auth login
# What it does (safe to run again; it reuses what already exists):
#   1. site/wrangler.jsonc from the example (Worker name = --name)
#   2. the D1 database (progress / reports) and its tables
#   3. wrangler deploy  -> https://<name>.<your-subdomain>.workers.dev
#   4. a Cloudflare Access application on the whole Worker (every URL it answers on), allowing only --emails
#      (default: the email of your Cloudflare account)
# Your account needs a Zero Trust organization (free for up to 50 users). If step 4 says it is missing, open
# https://one.dash.cloudflare.com once, pick a team name and the Free plan, then run this again.
import os, re, sys, json, shutil, subprocess

SITE = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'site')
args = sys.argv[1:]
opt = lambda k, d=None: args[args.index(k) + 1] if k in args else d
NAME = opt('--name', 'audiobook')
if not re.fullmatch(r'[a-z0-9-]{1,50}', NAME): sys.exit('--name: lowercase letters, digits and -')

NPX = shutil.which('npx') or sys.exit('Node.js (npx) is not installed')
def run(cmd, json_out=False, check=True):
    r = subprocess.run([NPX, '-y'] + cmd, cwd=SITE, capture_output=True, text=True, encoding='utf-8', errors='replace')
    if check and r.returncode:
        sys.exit(f'failed: {" ".join(cmd[:4])}\n{(r.stderr or r.stdout)[-1500:]}')
    if not json_out: return r.stdout
    m = re.search(r'[\[{].*[\]}]', r.stdout, re.S)
    return json.loads(m.group(0)) if m else None
CF = ['cf@latest']; WR = ['wrangler@4']

# 0. logins
me = run(CF + ['auth', 'whoami'], json_out=True, check=False) or {}
if not me.get('authenticated'): sys.exit('run first:  npx -y cf@latest auth login')
if 'You are logged in' not in run(WR + ['whoami'], check=False): sys.exit('run first:  npx wrangler login')
emails = [e.strip() for e in (opt('--emails') or me['email']).split(',') if e.strip()]

# 1. config
cfg = os.path.join(SITE, 'wrangler.jsonc')
if not os.path.exists(cfg):
    s = open(os.path.join(SITE, 'wrangler.example.jsonc'), encoding='utf-8').read()
    s = s.replace('"name": "audiobook"', f'"name": "{NAME}"').replace('"database_name": "audiobook"', f'"database_name": "{NAME}"')
    open(cfg, 'w', encoding='utf-8').write(s); print('created site/wrangler.jsonc')
s = open(cfg, encoding='utf-8').read()
NAME = re.search(r'"name":\s*"([^"]+)"', s).group(1)
DB = re.search(r'"database_name":\s*"([^"]+)"', s).group(1)

# 2. database
if 'PASTE-YOUR-DATABASE-ID' in s:
    found = [d for d in (run(CF + ['d1', 'list'], json_out=True) or []) if d.get('name') == DB]
    uuid = found[0]['uuid'] if found else run(CF + ['d1', 'create', '--name', DB], json_out=True)['uuid']
    s = s.replace('PASTE-YOUR-DATABASE-ID', uuid); open(cfg, 'w', encoding='utf-8').write(s)
    print('database', DB, 'ready')
run(WR + ['d1', 'migrations', 'apply', DB, '--remote'])
print('tables ready')

# 3. deploy
out = run(WR + ['deploy'])
url = (re.findall(r'https://\S+', out) or [''])[0]
print('deployed', url)

# 4. Access on the whole Worker
wid = run(CF + ['workers', 'scripts', 'search', '--name', NAME], json_out=True)
wid = next(w['id'] for w in wid if w.get('script_name') == NAME)
apps = run(CF + ['zero-trust', 'access', 'applications', 'list'], json_out=True, check=False)
if apps is None: sys.exit('could not read Access applications: create your Zero Trust organization first (see the top of this file)')
if any(d.get('type') == 'worker' and d.get('worker_id') == wid for a in apps for d in (a.get('destinations') or [])):
    print('Access already protects this Worker (edit who may log in at https://one.dash.cloudflare.com > Access > Applications)')
else:
    body = {'type': 'self_hosted', 'name': NAME, 'session_duration': '720h',
            'destinations': [{'type': 'worker', 'worker_id': wid}],
            'policies': [{'name': 'listeners', 'decision': 'allow', 'include': [{'email': {'email': e}} for e in emails]}]}
    run(CF + ['zero-trust', 'access', 'applications', 'create', '--body', json.dumps(body)], json_out=True)
    print('Access on:', ', '.join(emails), 'may log in')
print('\nopen', url or f'https://{NAME}.<your-subdomain>.workers.dev', '(you will be asked to log in)')
