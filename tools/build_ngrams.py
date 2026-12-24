import re, json, glob, math, random, collections, csv, html
random.seed(7)
TOK = re.compile(r"[a-zæøåéüö]+(?:'[a-z]+)?|[.!?\n]", re.I)

def sentences_from_text(t):
    # split into sentences on . ! ? and newlines; keep word tokens
    out, cur = [], []
    for tok in TOK.findall(t):
        if tok in ".!?\n":
            if cur: out.append(cur); cur = []
        else:
            cur.append(tok.lower())
    if cur: out.append(cur)
    return out

def load_lex(fn):
    return set(l.split('\t')[0] for l in open(fn, encoding='utf8'))

# ---------------- English
en_every, en_formal = [], []
for f in ['firefox', 'overheard']:
    raw = open(f'/home/claude/corpora/webtext/{f}.txt', encoding='latin-1').read()
    # drop speaker labels such as "Girl:" or "Guy #1:" at the start of lines
    raw = '\n'.join(re.sub(r'^[^:\n]{1,30}:\s*', '', line) for line in raw.split('\n'))
    en_every += sentences_from_text(raw)
for f in glob.glob('/home/claude/corpora/nps_chat/*.xml'):
    for m in re.finditer(r'<Post[^>]*>(.*?)</Post>', open(f, encoding='latin-1').read(), re.S):
        txt = html.unescape(re.sub(r'<[^>]+>', ' ', m.group(1)))
        if re.search(r'\bU\d+\b|JOIN|PART', txt): continue    # user handles, joins
        en_every += sentences_from_text(txt)
for f in glob.glob('/home/claude/corpora/brown/c[a-r]*'):
    words = [w.split('/')[0] for w in open(f, encoding='latin-1').read().split()]
    en_formal += sentences_from_text(' '.join(words).replace(' .', '.'))

# ---------------- Norwegian
no_sent = []
for f in glob.glob('/home/claude/universaldependencies/ud_norwegian-bokmaal/*.conllu'):
    for line in open(f, encoding='utf8'):
        if line.startswith('# text = '): no_sent += sentences_from_text(line[9:])
for f in ['dev', 'test', 'train']:
    try:
        for d in json.load(open(f'/home/claude/ltgoslo/norec_fine/{f}.json', encoding='utf8')):
            no_sent += sentences_from_text(d['text'])
    except FileNotFoundError: pass

def split(sents, frac=0.1):
    sents = [s for s in sents if len(s) >= 2]
    random.shuffle(sents); n = int(len(sents) * frac)
    return sents[n:], sents[:n]

en_train_every, en_test = split(en_every)
no_train, no_test = split(no_sent)
en_train = en_train_every + en_formal
print("EN train sentences", len(en_train), "words", sum(map(len, en_train)), "| test", len(en_test))
print("NO train sentences", len(no_train), "words", sum(map(len, no_train)), "| test", len(no_test))
json.dump({'en': en_test, 'no': no_test}, open('test_sents.json', 'w'))

def counts(train, weights=None):
    bi = collections.defaultdict(collections.Counter); tri = collections.defaultdict(collections.Counter)
    for k, s in enumerate(train):
        w = 1 if weights is None else weights[k]
        toks = ['<s>', '<s>'] + s
        for i in range(2, len(toks)):
            bi[toks[i-1]][toks[i]] += w
            tri[toks[i-2] + ' ' + toks[i-1]][toks[i]] += w
    return bi, tri

def write(fn, bi, tri, lex, extra_bi=None, extra_tri=None):
    lines = 0
    with open(fn, 'w', encoding='utf8') as o:
        for table, top, mn, extra in ((bi, 8, 2, extra_bi), (tri, 5, 2, extra_tri)):
            ctxs = set(table) | set(extra or {})
            for ctx in ctxs:
                if any(t != '<s>' and t not in lex for t in ctx.split()): continue
                c = table.get(ctx, collections.Counter()); tot = sum(c.values())
                probs = {}
                if tot >= 3:
                    for w, n in c.items():
                        if n >= mn and w in lex: probs[w] = n / tot
                if extra and ctx in extra:       # Google Books phrases mixed in (35 %)
                    e = extra[ctx]; et = sum(e.values())
                    for w, n in e.items():
                        if w in lex: probs[w] = probs.get(w, 0) * (0.65 if tot >= 3 else 0) + 0.35 * n / et if tot >= 3 else n / et
                best = sorted(probs.items(), key=lambda kv: -kv[1])[:top]
                if not best: continue
                o.write(ctx + '\t' + ' '.join(f'{w} {p:.3f}' for w, p in best) + '\n'); lines += 1
    print(fn, lines, 'contexts')

en_lex = load_lex('/home/claude/hexswype/app/src/main/assets/words_en.txt') | {"i"}
no_lex = load_lex('/home/claude/hexswype/app/src/main/assets/words_nb.txt')
# everyday English counts double compared with the formal collection
bi, tri = counts(en_train, [2 if k < len(en_train_every) else 1 for k in range(len(en_train))])
gb_bi, gb_tri = collections.defaultdict(collections.Counter), collections.defaultdict(collections.Counter)
for n, table in ((2, gb_bi), (3, gb_tri)):
    for row in csv.DictReader(open(f'/home/claude/orgtre/google-books-ngram-frequency/ngrams/{n}grams_english.csv')):
        t = row['ngram'].lower().split()
        if len(t) != n or not all(re.fullmatch(r"[a-z]+", x) for x in t): continue
        table[' '.join(t[:-1])][t[-1]] += int(row['freq'])
write('/home/claude/hexswype/app/src/main/assets/ngrams_en.txt', bi, tri, en_lex, gb_bi, gb_tri)
bi, tri = counts(no_train)
write('/home/claude/hexswype/app/src/main/assets/ngrams_nb.txt', bi, tri, no_lex)
