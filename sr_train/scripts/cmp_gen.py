# the networks for every camera side by side on made-up clips with truth. usage: cmp.py name=ckpt[:keep] ...
import sys,os,copy,glob,numpy as np,torch,cv2
R=os.path.expanduser('~/v9g/sr_train'); sys.path[:0]=[R,R+'/scripts']; av=sys.argv[1:]
V=os.path.expanduser('~/q224/cidis/dataset/thermal/val')
sys.argv=['t','--hr',os.path.expanduser('~/v9/smoke_hr'),'--val',V,'--init',os.path.expanduser('~/v9g/init/g48.pth'),'--out',os.path.expanduser('~/v9g/cmp'),'--optics','.5','--iters','1']
src=open(R+'/scripts/train_v9.py').read(); src=src[:src.index('# fixed clips to judge by')]        # its set-up: kernels, options, wide_optics
exec(compile(src.replace("pathlib.Path(__file__)","pathlib.Path('%s/scripts/x.py')"%R),'t','exec')); F=torch.nn.functional
def get(p):
    sd=load(p); s=shape_of(sd); c=s['num_in_ch']
    if c==3:                       # v6: three denoised frames; laid where rollout has the raw ones
        w=sd['body.0.weight']; z=torch.zeros(w.shape[0],8,*w.shape[2:]); z[:,:3]=w; sd={**sd,'body.0.weight':z}; s['num_in_ch']=8
    m=SRVGGBurst(**s); m.load_state_dict(sd); return m.to(dev).eval(),c
nets={}
for q in av: n,p=q.split('=',1); p,_,k=p.partition(':'); nets[n]=(*get(os.path.expanduser(p)),float(k or .8))
vf=sorted(glob.glob(V+'/*')); vf=vf[::max(1,len(vf)//16)][:16]; ims=torch.stack([torch.from_numpy(cv2.imread(f,0)[:320,:320])[None].float()/255 for f in vf]).to(dev)
g1=lambda x,s: gauss(x,torch.full((len(x),),s,device=x.device))
band=lambda x: g1(x,1.)-g1(x,5.)
T={n:{} for n in nets}
with torch.no_grad():
  for gi,(reg,lev) in enumerate((('hand',[4.,12.]),('hand',[1.5,4.]),('still',[1.5,4.]),('pan',[1.5,12.]),('lens',[1.5,12.]),('far',[1.5,12.]))):
    gen=torch.Generator(dev).manual_seed(177+gi); kg=torch.Generator('cpu').manual_seed(5); o=copy.deepcopy(opt); o['sensor_span_c']=lev; o['sensor_prob']=1.;  o['burst']['iir_prob']=1.; o['burst']['iir_strength']=[.85,.86]
    for c in range(0,16,4):
        i=torch.randint(0,len(K1),(4,),generator=kg); q,k1=ims[c:c+4],K1[i]
        if reg in('lens','far'): q,k1=wide_optics(q,k1,1.,.45,gen,*((2.,4.5) if reg=='lens' else (4.5,12.)))
        clip=v9.synth_clip(q,k1,o,20,gen,K2[i],regime=reg if reg in('still','hand','pan') else 'hand'); gt=clip['gt'][:,12:]
        b=gt.reshape(-1,1,*gt.shape[2:]); act=g1(band(b).abs(),4.); flat=act<torch.quantile(act.flatten(1)[:,::16],.4,dim=1)[:,None,None,None]; flat[...,:24,:]=flat[...,-24:,:]=False; flat[...,:24]=flat[...,-24:]=False
        for n,(m,cin,keep) in nets.items():
            cl=clip
            if cin==3:
                l=clip['lead']; raw=clip['raw'].clone(); raw[:,:,0]=torch.cat([l[:,:1],l[:,:-1]],1); raw[:,:,1]=torch.cat([l[:,:1],l[:,:1],l[:,:-2]],1); cl={**clip,'raw':raw}
            y,_=v9.rollout(m,cl,keep=keep,burn=99,state_in=cin==25,amp=amp); y=y[:,12:].reshape(b.shape); e=y-b
            ps=-10*torch.log10((e[...,24:-24,24:-24]**2).mean((1,2,3))); d=lambda z:(z[...,1:]-z[...,:-1])[...,24:-24,24:-24].abs().mean((1,2,3))
            q=band(e); scr=torch.stack([(q[j][flat[j]].abs()>.02).float().mean()*100 for j in range(len(q))]); fk=torch.stack([q[j][flat[j]].square().mean().sqrt()*255 for j in range(len(q))])
            T[n].setdefault(f'{reg} {lev[0]}-{lev[1]}',[]).append(torch.stack([ps,d(y)/d(b),fk,scr],1).mean(0))
ks=list(next(iter(T.values())))
print('PSNR dB / sharpness / false texture on smooth parts (levels) / its share over 5 levels %'); print(' '*10+''.join(f'{k:>30s}' for k in ks))
for n in nets: print(f'{n:10s}'+''.join('%30s'%('%.2f %.2f %.2f %.2f'%tuple(torch.stack(T[n][k]).mean(0).tolist())) for k in ks),flush=True)
