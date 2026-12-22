import csv,os,subprocess,urllib.request,io,wave,random,time,json,struct,math
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
import soundfile as sf
random.seed(1); np.random.seed(1); torch.manual_seed(1); torch.set_num_threads(4)
SR=16000; H='https://huggingface.co/datasets/google/fleurs/resolve/main/data/%s/'
def fleurs(l,split,limit):
    b=H%l; urllib.request.urlretrieve(b+'audio/%s.tar.gz'%split,'a.tgz'); subprocess.run(['tar','xzf','a.tgz'],check=True); os.remove('a.tgz')
    out=[]; fs=sorted(os.listdir(split)); random.shuffle(fs)
    for f in fs[:limit]:
        x,s=sf.read(split+'/'+f,dtype='float32')
        if x.ndim>1:x=x.mean(1)
        out.append((x*32767).clip(-32768,32767).astype(np.int16))
    subprocess.run(['rm','-rf',split]); return out
def hf(name,config,split,n):
    try:
        from datasets import load_dataset,Audio
        d=load_dataset(name,config,split=split,streaming=True)
        col=[c for c,f in d.features.items() if f.__class__.__name__=='Audio'][0]
        d=d.cast_column(col,Audio(decode=False)); out=[]
        import torchaudio.functional as TF
        for r in d.shuffle(seed=1,buffer_size=500) if False else d:
            a=r[col]; x,s=sf.read(io.BytesIO(a['bytes']),dtype='float32')
            if x.ndim>1:x=x.mean(1)
            if s!=SR:x=TF.resample(torch.tensor(x),s,SR).numpy()
            out.append((x*32767).clip(-32768,32767).astype(np.int16))
            if len(out)>=n:break
        print('ok',name,len(out),flush=True); return out
    except Exception as e:
        print('no',name,repr(e)[:200],flush=True); return []

from transformers import WhisperModel
class Front(nn.Module):  # Whisper log-mel spectrogram as plain convolutions, so the app can feed raw sound
    def __init__(s):
        super().__init__()
        from transformers import WhisperFeatureExtractor
        fb=torch.tensor(np.array(WhisperFeatureExtractor.from_pretrained('openai/whisper-tiny').mel_filters),dtype=torch.float32)
        if fb.shape[0]!=80:fb=fb.T
        s.register_buffer('fb',fb[None]); n=torch.arange(400).float(); w=0.5-0.5*torch.cos(2*math.pi*n/400); k=torch.arange(201).float()[:,None]
        s.register_buffer('re',(torch.cos(2*math.pi*k*n/400)*w)[:,None]); s.register_buffer('im',(-torch.sin(2*math.pi*k*n/400)*w)[:,None])
    def forward(s,x):
        x=F.pad(x[:,None],(200,200)); r=F.conv1d(x,s.re,stride=160)[:,:,:-1]; i=F.conv1d(x,s.im,stride=160)[:,:,:-1]
        m=torch.log10(torch.clamp(torch.matmul(s.fb,r*r+i*i),min=1e-10)); m=torch.maximum(m,m.amax((1,2),keepdim=True)-8); return (m+4)/4
LEN=80000  # 5 s
class Net(nn.Module):
    def __init__(s,name):
        super().__init__(); s.f=Front(); e=WhisperModel.from_pretrained(name,attn_implementation='eager').encoder
        s.c1,s.c2,s.l,s.n=e.conv1,e.conv2,e.layers,e.layer_norm; s.register_buffer('pos',e.embed_positions.weight[:LEN//320].detach().clone()[None]); d=s.d=e.config.d_model
        for p in s.parameters():p.requires_grad=False
        s.w=nn.Parameter(torch.zeros(len(s.l)+1)); s.a=nn.Linear(d,1); s.h=nn.Sequential(nn.LayerNorm(2*d),nn.Dropout(.2),nn.Linear(2*d,96),nn.GELU(),nn.Dropout(.2),nn.Linear(96,1))
        s.train_last=[s.l[-1]]
        for m in s.train_last:
            for p in m.parameters():p.requires_grad=True
    def forward(s,x):
        h=F.gelu(s.c2(F.gelu(s.c1(s.f(x))))).transpose(1,2)+s.pos; hs=[h]
        for l in s.l:
            if l is s.l[-1] and s.training:h=h.detach(); hs=[v.detach() for v in hs]
            h=l(h,None,layer_head_mask=None) if False else l(h,attention_mask=None)
            h=h[0] if isinstance(h,tuple) else h; hs.append(h)
        w=torch.softmax(s.w,0); h=sum(w[i]*F.layer_norm(v,(s.d,)) for i,v in enumerate(hs))
        a=torch.softmax(s.a(h),1); m=(a*h).sum(1); v=(a*(h-m[:,None])**2).sum(1); return s.h(torch.cat([m,torch.sqrt(v+1e-5)],1))[:,0]
def fix(c):
    c=c[:LEN]; return np.pad(c,(0,LEN-len(c)))
def crop(x,n):
    # crop where there is voice
    if len(x)<=n:return np.pad(x,(0,n-len(x)))
    best=None
    for _ in range(4):
        i=random.randrange(len(x)-n); c=x[i:i+n]; e=np.abs(c.astype(np.float32)).mean()
        if best is None or e>best[0]:best=(e,c)
    return best[1]
def aug(x):
    x=x.astype(np.float32)/32768; x=x/(np.abs(x).max()+1e-4)*10**random.uniform(-1.6,-.05)
    if random.random()<.35:  # room
        n=int(SR*random.uniform(.05,.35)); h=np.random.randn(n)*np.exp(-np.arange(n)/(n/5)); h[0]=random.uniform(2,8); h/=np.abs(h).sum()**.5*3
        x=np.convolve(x,h.astype(np.float32))[:len(x)].astype(np.float32); x=x/(np.abs(x).max()+1e-4)*.4
    if random.random()<.7:   # coloured microphone: random tilt and band limits
        X=np.fft.rfft(x); f=np.linspace(0,8000,len(X)); g=np.ones(len(X))
        g*=10**(np.interp(f,[0,500,1500,3000,5000,8000],np.random.uniform(-9,9,6))/20)
        if random.random()<.4:g[f>random.uniform(3200,7500)]*=.01
        if random.random()<.4:g[f<random.uniform(80,350)]*=.05
        x=np.fft.irfft(X*g,len(x)).astype(np.float32)
    if random.random()<.7:   # noise
        n=np.random.randn(len(x)); 
        if random.random()<.6:n=np.cumsum(n); n-=np.convolve(n,np.ones(400)/400,'same')
        n=n/(n.std()+1e-6); x=x+n.astype(np.float32)*(x.std()+1e-5)*10**(-random.uniform(4,30)/20)
    if random.random()<.3:x=np.clip(x*random.uniform(1,4),-1,1)
    return x.astype(np.float32)
def export(n,path):
    n.eval()
    for p in n.parameters():p.requires_grad_(False)
    torch.onnx.export(n,torch.zeros(1,LEN),'full.onnx',input_names=['pcm'],output_names=['score'],opset_version=17,dynamo=False)
    from onnxruntime.quantization import quantize_dynamic,QuantType
    quantize_dynamic('full.onnx',path,weight_type=QuantType.QInt8,op_types_to_quantize=['MatMul'],per_channel=True)
    import onnxruntime as ort
    o=ort.SessionOptions(); o.intra_op_num_threads=2; S=ort.InferenceSession(path,o,providers=['CPUExecutionProvider'])
    r=lambda c:float(np.ravel(S.run(None,{'pcm':c[None].astype(np.float32)})[0])[0])
    z=(np.random.randn(LEN)*.05).astype(np.float32); print('export: torch %.4f onnx %.4f'%(n(torch.tensor(z)[None])[0].item(),r(z)),os.path.getsize(path)>>10,'KB',flush=True); return r
_n=Net(os.environ.get('BASE','openai/whisper-tiny')); export(_n,'try.onnx'); del _n
t0=time.time()
tr={0:fleurs('ko_kr','train',2300),1:fleurs('fa_ir','train',3100)}; te={0:fleurs('ko_kr','test',380),1:fleurs('fa_ir','test',400)}
print('fleurs',{k:len(v) for k,v in tr.items()},time.time()-t0,flush=True)
extra={}
def yodas(sub,n):
    try:
        import requests,tarfile
        L=requests.get('https://huggingface.co/api/datasets/espnet/yodas/tree/main/data/%s/audio?recursive=1'%sub).json(); L=[f for f in L if f['path'].endswith('.tar.gz')]
        print(sub,[(f['path'],f['size']>>20) for f in L[:4]],len(L),flush=True); out=[]
        random.Random(3).shuffle(L)
        for f in L[:3]:
            r=requests.get('https://huggingface.co/datasets/espnet/yodas/resolve/main/'+f['path'],stream=True); t=tarfile.open(fileobj=r.raw,mode='r|gz'); k=0; got=0; seen={}
            for m in t:
                if not m.name.endswith('.wav'):continue
                v=os.path.basename(m.name)[:11]; seen[v]=seen.get(v,0)+1
                if seen[v]>4:continue
                x,sr=sf.read(io.BytesIO(t.extractfile(m).read()),dtype='float32')
                if len(x)<sr*1.5 or sr!=16000 or np.abs(x).mean()<.004:continue
                out.append((v,(x[:16000*12]*32767).astype(np.int16))); got+=1
                if got>=n//3 or time.time()-t0>1500:break
        print('ok yodas',sub,len(out),len({v for v,_ in out}),flush=True); return out
    except Exception as e:print('no yodas',sub,repr(e)[:300],flush=True); return []
extra['ko zeroth']=(0,hf('kresnik/zeroth_korean',None,'test',300))
extra['ko zeroth2']=(0,hf('Bingsu/zeroth-korean',None,'test',300)) if not extra['ko zeroth'][1] else (0,[])
for n,c,s in(('mozilla-foundation/common_voice_11_0','fa','test'),('hezarai/common-voice-13-fa',None,'test'),('SeyedAli/Persian-Speech-Dataset',None,'test'),('MohammadGholizadeh/fleurs-farsi',None,'test'),('pourmand1376/asr-farsi-youtube-chunked-10-seconds',None,'val'),('pourmand1376/asr-farsi-youtube-chunked-10-seconds',None,'train')):extra['fa '+n.split('/')[1]+s]=(1,hf(n,c,s,300))

ko2=hf('kresnik/zeroth_korean',None,'train',2500)
for y,sub in((0,'ko000'),(0,'ko100'),(1,'fa000'),(1,'fa100')):
    z=yodas(sub,1800); vids=sorted({v for v,_ in z}); held=set(vids[::6]); tr[y]+=[x for v,x in z if v not in held]; extra['yodas '+sub]=(y,[x for v,x in z if v in held][:300]*2)
tr[0]+=ko2
for k,(y,v) in extra.items():
    if not k.startswith('yodas'):tr[y]+=v[:len(v)//2]*2
print('train',{k:len(v) for k,v in tr.items()},'%.0fs'%(time.time()-t0),flush=True)
net=Net(os.environ.get('BASE','openai/whisper-tiny')); STEPS=int(os.environ.get('STEPS','1100'))
enc=[p for m in net.train_last for p in m.parameters()]; head=[net.w,*net.a.parameters(),*net.h.parameters()]
opt=torch.optim.AdamW([{'params':enc,'lr':3e-5},{'params':head,'lr':1e-3}],weight_decay=1e-2); sch=torch.optim.lr_scheduler.OneCycleLR(opt,[6e-5,2e-3],STEPS)
RUN=None
def run1(c):
    return RUN(c) if RUN else net(torch.tensor(c)[None])[0].item()
def test(xs,y,sec,noisy=False):
    net.eval(); ok=0
    random.seed(5); np.random.seed(5)
    with torch.no_grad():
        for x in xs:
            c=crop(x,int(sec*SR)); c=aug(c) if noisy else c.astype(np.float32)/32768
            ok+=int((run1(fix(c))>0)==bool(y))
    net.train(); return ok/max(1,len(xs))
from concurrent.futures import ProcessPoolExecutor
def make(seed):
    random.seed(seed); np.random.seed(seed); n=int(SR*random.choice([1,1.5,2,2.5,3,4,5])); X=[];Y=[]
    for i in range(48):
        y=i%2; X.append(fix(aug(crop(random.choice(tr[y]),n)))); Y.append(y)
    return np.stack(X),np.array(Y,np.float32)
log=open('out/log.txt','w')
def say(*a):
    print(*a,flush=True); print(*a,file=log,flush=True)
import multiprocessing as mp
with ProcessPoolExecutor(3,mp_context=mp.get_context('fork')) as ex:
    torch.set_num_threads(2); run=0; q=[ex.submit(make,i) for i in range(24)]
    for i in range(STEPS):
        X,Y=q.pop(0).result(); q.append(ex.submit(make,1000+i))
        l=F.binary_cross_entropy_with_logits(net(torch.tensor(X)),torch.tensor(Y)*.98+.01); opt.zero_grad(); l.backward(); nn.utils.clip_grad_norm_(net.parameters(),2); opt.step(); sch.step(); run+=l.item()
        if i%100==99:say(i+1,'loss %.4f'%(run/100),'%.0fs'%(time.time()-t0));run=0
        if time.time()-t0>int(os.environ.get('MAXS','5400')):say('time');break

def report(tag):
    say('==',tag)
    for sec in(1,1.5,2,3,5):
        say('%ss'%sec,'fleurs ko %.3f fa %.3f'%(test(te[0][::3],0,sec),test(te[1][::3],1,sec)),'noisy ko %.3f fa %.3f'%(test(te[0][::3],0,sec,True),test(te[1][::3],1,sec,True)),*['%s %.3f'%(k,test(v[len(v)//2:][:100],y,sec)) for k,(y,v) in extra.items() if v])
net.eval(); torch.set_num_threads(4)
torch.save(net.state_dict(),'out/net.pt'); RUN=export(net,'out/language_id.onnx')
t=time.time(); [RUN(np.zeros(LEN,np.float32)) for _ in range(20)]; say('int8 %.0f ms'%((time.time()-t)*50),os.path.getsize('out/language_id.onnx')>>10,'KB')
report('int8')
with open('out/vectors.txt','w') as f:
    for y in(0,1):
        for j in range(3):
            c=crop(te[y][j*7],2*SR); c.astype('<i2').tofile('out/v%d%d.pcm'%(y,j)); f.write('v%d%d.pcm %.4f\n'%(y,j,RUN(fix(c.astype(np.float32)/32768))))
say('done %.0fs'%(time.time()-t0))
