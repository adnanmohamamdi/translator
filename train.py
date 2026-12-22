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
# features: 40 log-mel bands, 25 ms Hann window in a 512 FFT, 10 ms step, mean removed per band
def melbank():
    m=lambda f:2595*math.log10(1+f/700); im=lambda x:700*(10**(x/2595)-1)
    p=[im(m(100)+(m(7000)-m(100))*i/41) for i in range(42)]; B=np.zeros((40,257),np.float32)
    for i in range(40):
        for k in range(257):
            f=k*SR/512
            if p[i]<f<=p[i+1]:B[i,k]=(f-p[i])/(p[i+1]-p[i])
            elif p[i+1]<f<p[i+2]:B[i,k]=(p[i+2]-f)/(p[i+2]-p[i+1])
    return torch.tensor(B)
MB=melbank(); WIN=torch.hann_window(400,periodic=False)
def feats(x):  # batch,samples in int16 scale/32768
    fr=x.unfold(-1,400,160)*WIN
    e=torch.fft.rfft(fr,512).abs()**2
    m=torch.log(e@MB.T+1e-6)
    return (m-m.mean(1,keepdim=True)).transpose(1,2)
class Net(nn.Module):
    def __init__(s):
        super().__init__()
        c=[(40,64,5,2,1),(64,64,3,1,1),(64,96,5,2,1),(96,96,3,1,2),(96,128,3,1,3)]
        s.c=nn.ModuleList(nn.Conv1d(a,b,k,st,dilation=d) for a,b,k,st,d in c); s.b=nn.ModuleList(nn.BatchNorm1d(b) for _,b,_,_,_ in c)
        s.o=nn.Linear(256,1); s.d=nn.Dropout(.3)
    def forward(s,x):
        for c,b in zip(s.c,s.b):x=F.relu(b(c(x)))
        m=x.mean(2); v=((x-m.unsqueeze(2))**2).mean(2); return s.o(s.d(torch.cat([m,torch.sqrt(v+1e-5)],1)))[:,0]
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
t0=time.time()
tr={0:fleurs('ko_kr','train',2300),1:fleurs('fa_ir','train',3100)}; te={0:fleurs('ko_kr','test',380),1:fleurs('fa_ir','test',400)}
print('fleurs',{k:len(v) for k,v in tr.items()},time.time()-t0,flush=True)
extra={}
extra['ko zeroth']=(0,hf('kresnik/zeroth_korean',None,'test',300))
extra['ko zeroth2']=(0,hf('Bingsu/zeroth-korean',None,'test',300)) if not extra['ko zeroth'][1] else (0,[])
for n,c,s in(('mozilla-foundation/common_voice_11_0','fa','test'),('hezarai/common-voice-13-fa',None,'test'),('SeyedAli/Persian-Speech-Dataset',None,'test'),('MohammadGholizadeh/fleurs-farsi',None,'test'),('pourmand1376/asr-farsi-youtube-chunked-10-seconds',None,'val'),('pourmand1376/asr-farsi-youtube-chunked-10-seconds',None,'train')):extra['fa '+n.split('/')[1]+s]=(1,hf(n,c,s,300))
# half of every other corpus helps training, half stays unseen
for k,(y,v) in extra.items():
    tr[y]+=v[:len(v)//2]*3
net=Net(); opt=torch.optim.AdamW(net.parameters(),2e-3,weight_decay=1e-2); STEPS=3600; sch=torch.optim.lr_scheduler.OneCycleLR(opt,4e-3,STEPS)
def test(xs,y,sec,noisy=False):
    net.eval(); ok=0
    random.seed(5); np.random.seed(5)
    with torch.no_grad():
        for x in xs:
            c=crop(x,int(sec*SR)); c=aug(c) if noisy else c.astype(np.float32)/32768
            ok+=int((net(feats(torch.tensor(c)[None]))[0]>0)==bool(y))
    net.train(); return ok/max(1,len(xs))
from concurrent.futures import ProcessPoolExecutor
def make(seed):
    random.seed(seed); np.random.seed(seed); n=int(SR*random.choice([1,1.5,2,3,4,6])); X=[];Y=[]
    for i in range(64):
        y=i%2; X.append(aug(crop(random.choice(tr[y]),n))); Y.append(y)
    return np.stack(X),np.array(Y,np.float32)
log=open('out/log.txt','w')
def say(*a):
    print(*a,flush=True); print(*a,file=log,flush=True)
import multiprocessing as mp
with ProcessPoolExecutor(3,mp_context=mp.get_context('fork')) as ex:
    torch.set_num_threads(2); run=0; q=[ex.submit(make,i) for i in range(24)]
    for i in range(STEPS):
        X,Y=q.pop(0).result(); q.append(ex.submit(make,1000+i))
        l=F.binary_cross_entropy_with_logits(net(feats(torch.tensor(X))),torch.tensor(Y)*.98+.01); opt.zero_grad(); l.backward(); nn.utils.clip_grad_norm_(net.parameters(),2); opt.step(); sch.step(); run+=l.item()
        if i%300==299:say(i+1,'loss %.4f'%(run/300),'%.0fs'%(time.time()-t0));run=0
        if time.time()-t0>2400:say('time');break
for sec in(1,1.5,2,3,5):
    say('%ss'%sec,'fleurs ko %.3f fa %.3f'%(test(te[0],0,sec),test(te[1],1,sec)),'noisy ko %.3f fa %.3f'%(test(te[0],0,sec,True),test(te[1],1,sec,True)),*['%s(%d) %.3f'%(k,len(v)-len(v)//2,test(v[len(v)//2:],y,sec)) for k,(y,v) in extra.items() if v])
net.eval()
# export: convolutions with batch norm folded in, float32 little endian
w=[]
for c,b in zip(net.c,net.b):
    s=b.weight/torch.sqrt(b.running_var+b.eps); w+=[(c.weight*s[:,None,None]).detach().numpy(),(c.bias*s+b.bias-b.running_mean*s).detach().numpy()]
w+=[net.o.weight.detach().numpy(),net.o.bias.detach().numpy()]
open('out/lid.bin','wb').write(b''.join(a.astype('<f4').tobytes() for a in w))
with open('out/vectors.txt','w') as f:
    for y in(0,1):
        for j in range(3):
            c=crop(te[y][j*7],int(1.5*SR)); c.astype('<i2').tofile('out/v%d%d.pcm'%(y,j))
            with torch.no_grad():f.write('v%d%d.pcm %.4f\n'%(y,j,net(feats(torch.tensor(c.astype(np.float32)/32768)[None]))[0].item()))
say('done %.0fs'%(time.time()-t0),os.path.getsize('out/lid.bin'))
