from render import *; from PIL import Image; import io
from concurrent.futures import ProcessPoolExecutor
T=P/'thumb'; SL=Path('/home/user/am-src/android/src/compat/slow-assets/effects/thumb')
cutp=np.load('/tmp/fx/parrot_cut.npy'); full=np.load('/tmp/fx/parrot.npy')
sea=np.dstack([np.array(Image.open(T/'beatflash.hero.avif').convert('RGB').resize((720,720))),np.full((720,720),255,np.uint8)])
bg=np.zeros((720,720,3),np.float32)+np.array([38,40,50]); bg[::60,:]=[60,64,78]; bg[:,::60]=[60,64,78]
J={'schizomax':(full,dict(chaos=70)),'breakcore':(full,{}),'strobe':(full,dict(frequency=2,alternate=1,length_=.35)),'fireaura':(cutp,{}),'neonaura':(cutp,{}),
'liveoutline':(cutp,dict(style=1,width=20)),'blobtrack':(full,dict(textSize=30,width=4,density=3)),'fabric':(full,dict(threads=46,strength=2,lights=.6)),'hitpresets':(full,dict(kind=17)),'grade':(full,dict(contrast=.25,shadows=.25,temperature=-.35,vibrance=.7,yellowHue=-.5,orangeHue=-.3,allDark=.2))}
import build
READY={'hitpresets.'+build.slug(n[0]):(full,dict(kind=i)) for i,n in enumerate(build.KINDS)}
J.update(READY)
import sys
J={n:v for n,v in J.items() if n.split('.')[0] in sys.argv[1:] or len(sys.argv)<2}
def frames(n,src,o,fps):
    out=[]
    for i in range(fps*2):
        t=i/fps; bt=t%0.5; b=max(0,1-bt/0.35)**2
        s=src
        if n=='blobtrack':
            k=1.12+.1*np.sin(t*np.pi); M=cv2.getRotationMatrix2D((360+26*np.sin(t*np.pi),380),2.5*np.sin(t*np.pi),k); s=cv2.warpAffine(src,M,(720,720),borderMode=cv2.BORDER_REFLECT)
        kw=dict(time=t+ (0 if n!='fireaura' else 3),beat=b,beatTime=bt,beatIndex=int(t/0.5)+3)
        small=cv2.resize(s,(384,384),interpolation=cv2.INTER_AREA)
        oo=dict(o); 
        for px in ('width','textSize'):
            if px in oo: oo[px]*=384/720
        if n=='neonaura': oo['width']=6
        if n=='fabric': oo['strength']*=min(1,max(0,1.3*np.sin(t*np.pi/2)))
        if n=='grade': oo={k:v*(1 if k=='allDark' else (.5-.5*np.cos(t*np.pi))*1.3) for k,v in oo.items()}
        r=onbg(run(n.split('.')[0],small,oo,**kw),cv2.resize(bg,(384,384),interpolation=cv2.INTER_AREA)); out.append(Image.fromarray(r).resize((192,192),Image.LANCZOS))
    return out
def one(n):
    src,o=J[n]; key=n.split('.')[0]
    for fps,lim,dst in ((15,150_000 if '.' in n else 390_000,T),(12,70_000 if '.' in n else 145_000,SL)):
        fr=frames(n,src,o,fps)
        for q in (72,60,48,36,25,15,8,3):
            b=io.BytesIO(); fr[0].save(b,'WEBP',save_all=True,append_images=fr[1:],duration=1000//fps,loop=0,quality=q,method=4)
            if b.tell()<lim: break
        (dst/f'{n}.webp').write_bytes(b.getvalue())
    if '.' in n: return n,b.tell(),q
    i={'strobe':0,'fireaura':10}.get(n,8); t=i/15
    if n=='fabric': o={**o,'threads':80}
    r=onbg(run(n,src,o,time=t+3,beat=.6,beatTime=.05,beatIndex=4),bg)
    Image.fromarray(r).save(T/f'{n}.hero.avif',quality=55)
    return n,b.tell(),q
if __name__=='__main__':
    with ProcessPoolExecutor(4) as e:
        for x in e.map(one,J): print(x)
    W=Image.new('RGB',(192*len(J),384))
    for i,n in enumerate(J):
        im=Image.open(T/f'{n}.webp'); im.seek(9); W.paste(im.convert('RGB'),(i*192,0)); im.seek(min(16,im.n_frames-1)); W.paste(im.convert('RGB'),(i*192,192))
    W.save('/tmp/fx/tt.png')
