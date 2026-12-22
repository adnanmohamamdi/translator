import glob,time,wave,numpy as np,sherpa_onnx as s,sys
d='sherpa-onnx-whisper-tiny/'
lid=s.SpokenLanguageIdentification(s.SpokenLanguageIdentificationConfig(whisper=s.SpokenLanguageIdentificationWhisperConfig(encoder=d+'tiny-encoder.int8.onnx',decoder=d+'tiny-decoder.int8.onnx'),num_threads=2,provider='cpu'))
out=open('screens/lid.txt','w')
for cut in (2,4,30):
    ok=n=0; bad=[]; t=time.time()
    for f in sorted(glob.glob('clips/*.wav')):
        w=wave.open(f); x=np.frombuffer(w.readframes(w.getnframes()),np.int16)/32768.; x=x[8000:8000+cut*16000].astype(np.float32)
        st=lid.create_stream(); st.accept_waveform(16000,x); r=lid.compute(st); n+=1
        g=f[-6:-4]; ok+= r==g
        if r!=g: bad.append((g,r))
    out.write('whisper-tiny lid %ss: %d/%d  %.2fs each  wrong %s\n'%(cut,ok,n,(time.time()-t)/n,bad))
