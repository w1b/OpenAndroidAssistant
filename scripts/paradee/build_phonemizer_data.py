"""Builds the phonemizer's data file from misaki's lexicons, spaCy's en_core_web_sm tokenizer and tagger, and
Paradee's unknown-word model. Run in an environment with paradee, misaki, spacy and en_core_web_sm:

  uv run --with onnx python scripts/paradee/unknown_words_npz.py <paradee>/data/g2p.onnx unknown.npz
  python scripts/paradee/build_phonemizer_data.py unknown.npz <paradee>/data/g2p.json.gz <Paradee-8M-v1.3>/config.json en_lexeme_norm.json out.bin [--us]

en_lexeme_norm.json is from https://github.com/explosion/spacy-lookups-data (MIT); the spaCy model has it as hashes.

Everything is little-endian. The file is a table of named sections; app/src/main/cpp/paradee/src/g2p.cpp reads them.
"""
import gzip,json,re,struct,sys,importlib.resources
from collections import Counter
import numpy as np
import spacy
from spacy.symbols import IDS
from spacy.strings import get_string_id
from spacy.tokenizer import Tokenizer
from spacy.lang.norm_exceptions import BASE_NORMS
import misaki.data

NPZ,FALLBACK,CONFIG,NORMS,OUT=sys.argv[1:6]; US_ONLY='--us' in sys.argv
sections=[]
def section(name,data): sections.append((name,data)); print(f'{name:10s} {len(data):9d}')

# ---- string tables: sorted keys, front-coded in blocks of 16, both sides packed with a learned byte code ----
def learn_codes(strings,size=255):
    """Up to `size` pieces (single characters and frequent runs) that byte codes stand for (greedy pair merging)."""
    sample=strings if len(strings)<=25000 else strings[::len(strings)//25000]
    chars=sorted({c for s in strings for c in s}); assert len(chars)<=size,len(chars)
    seqs=Counter(tuple(s) for s in sample); seqs=[list(k) for k in seqs]
    pieces=list(chars)
    while len(pieces)<size:
        pairs=Counter()
        for s in seqs: pairs.update(zip(s,s[1:]))
        new=[p for p,n in pairs.most_common(8) if n>3 and p[0]+p[1] not in pieces][:1]
        if not new: break
        a,b=new[0]; m=a+b; pieces.append(m)
        for s in seqs:
            i=0
            while i<len(s)-1:
                if s[i]==a and s[i+1]==b: s[i:i+2]=[m]
                i+=1
    return pieces
def encoder(pieces):
    index={p:i for i,p in enumerate(pieces)}; longest=max(map(len,pieces),default=1)
    def enc(s):   # the fewest codes that spell s
        best=[0]+[10**9]*len(s); back=[0]*(len(s)+1)
        for i in range(1,len(s)+1):
            for j in range(max(0,i-longest),i):
                if best[j]+1<best[i] and s[j:i] in index: best[i],back[i]=best[j]+1,j
        out=[]; i=len(s)
        while i: out.append(index[s[back[i]:i]]); i=back[i]
        return bytes(out[::-1])
    return enc
def table(d):
    """dict str -> str as bytes: u32 count, two code tables, u32 block offsets, blocks."""
    items=sorted(d.items(),key=lambda kv:kv[0].encode('utf-16-be'))
    suffixes=[]; prev=''
    for i,(k,_) in enumerate(items):
        n=0
        if i%16:
            while n<min(15,len(k),len(prev)) and k[n]==prev[n]: n+=1
        suffixes.append((n,k[n:])); prev=k
    kp,vp=learn_codes([s for _,s in suffixes]),learn_codes([v for _,v in items]); ke,ve=encoder(kp),encoder(vp)
    data=bytearray(); offsets=[]
    for i,((n,suf),(_,v)) in enumerate(zip(suffixes,items)):
        if i%16==0: offsets.append(len(data))
        s=ke(suf); data.append(n<<4|min(len(s),15))
        if len(s)>=15: data.append(len(s))
        data+=s; p=ve(v); assert len(p)<256 and len(s)<256; data.append(len(p)); data+=p
    out=bytearray(struct.pack('<I',len(items)))
    for pieces in(kp,vp):
        out+=struct.pack('<H',len(pieces))
        for p in pieces: b=p.encode(); out+=bytes([len(b)])+b
    while len(out)%4: out.append(0)
    out+=struct.pack(f'<I{len(offsets)}I',len(offsets),*offsets)+data
    return bytes(out)

# ---- misaki's lexicons ----
TAGS=['DEFAULT','None','VERB','NOUN','ADJ','ADV','DT','VBD','VBN','VBP']   # stored as characters 2, 3, ...
def entry(v):
    """A plain pronunciation, or chr(1) and then for each tag its character and pronunciation (chr(1): none)."""
    if isinstance(v,str): return v
    return '\x01'+''.join(chr(2+TAGS.index(t))+('\x01' if p is None else p) for t,p in v.items())
fallback=json.load(gzip.open(FALLBACK,'rt',encoding='utf-8'))
for lang in('us',) if US_ONLY else('us','gb'):
    for kind in('gold','silver'):
        d=json.loads(importlib.resources.files(misaki.data).joinpath(f'{lang}_{kind}.json').read_text(encoding='utf-8'))
        section(f'{lang}.{kind}',table({k:entry(v) for k,v in d.items()}))
    names=fallback['lexicon'][f'en-{lang}']['w']; latin={k:v for k,v in names.items() if all(ord(c)<0x180 or 0x370<=ord(c)<0x400 or c in'‘’“”–' for c in k)}
    print('names in other scripts left out',len(names)-len(latin),'of',len(names)); section(f'{lang}.names',table(latin))

# ---- spaCy's tokenizer ----
nlp=spacy.load('en_core_web_sm',enable=['tok2vec','tagger']); T=nlp.tokenizer
section('rules',table({k:''.join(chr(32+len(t[spacy.symbols.ORTH]))+t.get(spacy.symbols.NORM,'')+'\n' for t in v) for k,v in T.rules.items()}))
bare=Tokenizer(nlp.vocab,rules=None,prefix_search=T.prefix_search,suffix_search=T.suffix_search,infix_finditer=T.infix_finditer,url_match=T.url_match)
split={}
for k in T.rules:
    if T.find_prefix(k) or T.find_infix(k) or T.find_suffix(k) or ' ' in k:
        toks=[t.text for t in bare(k)]
        if ''.join(toks)==k and (len(toks)>1): split[k]=''.join(chr(len(t)) for t in toks)
section('joins',table(split)); print('rules that rejoin split tokens',len(split))
norms={}
hashes=dict(nlp.vocab.lookups.get_table('lexeme_norm').items()); strings={get_string_id(k):k for k in json.load(open(NORMS,encoding='utf-8'))}
for h,v in hashes.items(): norms[strings[h]]=v
for k,v in BASE_NORMS.items(): norms.setdefault(k,v)
assert all(nlp.vocab[k].norm_==v for k,v in norms.items()),[(k,v,nlp.vocab[k].norm_) for k,v in norms.items() if nlp.vocab[k].norm_!=v][:20]
section('norms',table({k:v for k,v in norms.items() if v!=k.lower()}))
section('symbols',table({k:str(v) for k,v in IDS.items() if k}))
def classes(pattern,index): return re.compile(re.findall(r'\[(?:\\.|[^\]\\])*\]',pattern)[index])
from spacy.lang.char_classes import ALPHA,ALPHA_LOWER,ALPHA_UPPER,ICONS
infix=T.infix_finditer.__self__.pattern
for s in(ALPHA,ALPHA_LOWER,ALPHA_UPPER,ICONS): assert s in infix,'the model was built with other character classes'
def ranges(cls):
    r=re.compile(f'[{cls}]'); out=[]
    for c in range(0x110000):
        if 0xD800<=c<0xE000 or not r.match(chr(c)): continue
        if out and out[-1][1]==c-1: out[-1][1]=c
        else: out.append([c,c])
    return struct.pack(f'<I{2*len(out)}I',len(out),*[x for r in out for x in r])
for n,c in(('alpha',ALPHA),('lower',ALPHA_LOWER),('upper',ALPHA_UPPER),('icons',ICONS)): section('chars.'+n,ranges(c))

# ---- spaCy's tagger: hashed embeddings, a maxout mixing layer, four residual convolutions, a softmax ----
def q8(w,axis):
    """int8 weights with one scale per row or column."""
    s=np.abs(w).max(axis=axis,keepdims=True)/127; s[s==0]=1
    return np.clip(np.rint(w/s),-127,127).astype(np.int8),s.astype(np.float32).ravel()
def tagger():
    m=nlp.get_pipe('tok2vec').model; out=bytearray()
    embeds=[n for n in m.walk() if n.name=='hashembed']; maxouts=[n for n in m.walk() if n.name=='maxout']; norms=[n for n in m.walk() if n.name=='layernorm']
    soft=[n for n in nlp.get_pipe('tagger').model.walk() if n.name=='softmax'][0]
    assert [e.attrs['seed'] for e in embeds]==[8,9,10,11,12,13] and len(maxouts)==5
    labels=nlp.get_pipe('tagger').labels; b='\n'.join(labels).encode(); out+=struct.pack('<I',len(b))+b
    while len(out)%4: out.append(0)
    out+=struct.pack('<6I',*[e.get_param('E').shape[0] for e in embeds])
    floats,bytes_=bytearray(),bytearray()
    for e in embeds: w,s=q8(e.get_param('E'),1); floats+=s.tobytes(); bytes_+=w.tobytes()
    for x,n in zip(maxouts,norms):
        W=x.get_param('W'); W=W.reshape(-1,W.shape[-1]); w,s=q8(W,1)
        floats+=s.tobytes()+x.get_param('b').astype('<f4').tobytes()+n.get_param('G').astype('<f4').tobytes()+n.get_param('b').astype('<f4').tobytes()
        bytes_+=w.T.tobytes()   # one column (all outputs) per input
    W=soft.get_param('W'); floats+=W.T.astype('<f4').tobytes()+soft.get_param('b').astype('<f4').tobytes()
    return bytes(out+floats+bytes_)
section('tagger',tagger())

# ---- Paradee's unknown-word model ----
Z=np.load(NPZ); V=fallback['vocab']
keep=[i for i,c in enumerate(V['in']) if c in('<pad>','<s1>','<s2>','<en-us>','<en-gb>','#','<unk>') or len(c)==1 and ord(c)<0x2100 and not 0x900<=ord(c)<0x980]
def unknown():
    names={'<pad>':'\x00','<s1>':'\x01','<s2>':'\x02','<en-us>':'\x03','<en-gb>':'\x04','<unk>':'\x05'}
    ins=[names.get(V['in'][i],V['in'][i]) for i in keep]; assert all(len(c)==1 and ord(c)<65536 for c in ins)
    out=bytearray(struct.pack(f'<I{len(ins)}H',len(ins),*map(ord,ins)))
    b='\n'.join(V['out']).encode(); out+=struct.pack('<I',len(b))+b
    while len(out)%4: out.append(0)
    f=lambda *k:b''.join(Z[x].astype('<f4').tobytes() for x in k)
    layers=['l0','l1','l2']; floats=f('emb.s','emb.z','pos.weight')
    for i,l in enumerate(layers):
        p=f'enc.layers.{i}.'
        floats+=f(p+'norm1.weight',p+'norm1.bias',p+'norm2.weight',p+'norm2.bias')
        for q,bias in(('qkv','self_attn.in_proj_bias'),('proj','self_attn.out_proj.bias'),('ff1','linear1.bias'),('ff2','linear2.bias')): floats+=f(f'{l}.{q}.s',p+bias)
    floats+=f('norm.weight','norm.bias','out.s','out.bias')
    b8=Z['emb.w'][keep].tobytes()+b''.join(Z[f'{l}.{q}.w'].tobytes() for l in layers for q in('qkv','proj','ff1','ff2'))+Z['out.w'].tobytes()
    assert all(Z[k]==0 for k in Z.files if k.endswith('.z') and k!='emb.z')
    return bytes(out)+floats+b8
section('unknown',unknown()); print('letters kept',len(keep),'of',len(V['in']))
section('tokens',b''.join(struct.pack('<HH',ord(k),v) for k,v in sorted(json.load(open(CONFIG))['vocab'].items(),key=lambda x:ord(x[0]))))

head=bytearray(b'OAAG2P01'+struct.pack('<I',len(sections))); at=len(head)+24*len(sections)
for n,d in sections:
    at=(at+3)&~3; head+=n.encode().ljust(16,b'\0')+struct.pack('<II',at,len(d)); at+=len(d)
out=bytearray(head)
for n,d in sections:
    while len(out)%4: out.append(0)
    out+=d
open(OUT,'wb').write(out); print('total',len(out))
