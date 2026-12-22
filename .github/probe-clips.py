import csv,subprocess,os,urllib.request,tarfile,random
os.makedirs('clips',exist_ok=True)
for l,s in (('fa_ir','fa'),('ko_kr','ko')):
    b='https://huggingface.co/datasets/google/fleurs/resolve/main/data/%s/'%l
    urllib.request.urlretrieve(b+'dev.tsv',s+'.tsv'); urllib.request.urlretrieve(b+'audio/dev.tar.gz',s+'.tgz')
    subprocess.run(['tar','xzf',s+'.tgz'],check=True)
    rows=[r for r in csv.reader(open(s+'.tsv',encoding='utf8'),delimiter='\t',quoting=csv.QUOTE_NONE)]
    rows=[r for r in rows if os.path.exists('dev/'+r[1])][:30]
    with open('clips/%s.txt'%s,'w') as f:
        for i,r in enumerate(rows):
            n='clips/%02d%s'%(i,s); f.write('%02d%s\t%s\n'%(i,s,r[2]))
            subprocess.run(['ffmpeg','-loglevel','error','-y','-i','dev/'+r[1],'-ar','16000','-ac','1','-f','s16le',n+'.pcm'],check=True)
            subprocess.run(['ffmpeg','-loglevel','error','-y','-i','dev/'+r[1],'-ar','16000','-ac','1',n+'.wav'],check=True)
    subprocess.run(['rm','-rf','dev'])
