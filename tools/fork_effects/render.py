import json,sys,cv2,numpy as np,skia
from pathlib import Path
P=Path('/home/user/am-src/shared/assets/effects')
def cut():
    from PIL import Image
    im=np.array(Image.open(P/'thumb/beatflash.hero.avif').convert('RGB'))
    m=np.full(im.shape[:2],cv2.GC_PR_BGD,np.uint8)
    poly=np.array([[95,250],[260,115],[340,95],[440,100],[490,190],[545,270],[545,390],[500,440],[600,480],[719,560],[719,719],[0,719],[0,690],[100,600],[250,520],[190,470],[140,400],[135,330],[95,290]])
    cv2.fillPoly(m,[poly],cv2.GC_PR_FGD)
    core=np.array([[180,260],[440,150],[500,300],[490,400],[420,560],[560,560],[650,719],[60,719],[260,560],[200,440]])
    cv2.fillPoly(m,[core],cv2.GC_FGD)
    b=np.zeros((1,65));g=np.zeros((1,65))
    cv2.grabCut(im,m,None,b,g,6,cv2.GC_INIT_WITH_MASK)
    a=np.where((m==1)|(m==3),255,0).astype(np.uint8)
    n,lab,st,_=cv2.connectedComponentsWithStats(a); a=np.where(lab==1+np.argmax(st[1:,4]),255,0).astype(np.uint8)
    a=cv2.GaussianBlur(cv2.morphologyEx(a,cv2.MORPH_CLOSE,np.ones((9,9))),(0,0),1.5)
    return im,a
def rgba(im,a): return np.dstack([im,a])
def toimg(arr): return skia.Image.fromarray(arr,colorType=skia.kRGBA_8888_ColorType,)
def run(name,src,over={},time=1.0,beat=0.0,beatTime=1.0,beatIndex=2,drawn=1.0):
    d=json.load(open(P/f'{name}.json')); h,w=src.shape[:2]
    vals={p['id']:p['default'] for p in d['params']}; vals.update(over)
    kinds={p['id']:p['type'] for p in d['params']}
    auto={'time':time,'beat':beat,'beatTime':beatTime,'beatIndex':beatIndex,'cycles':time*vals.get('frequency',1)}
    auto['drawn']=drawn
    if drawn!=1:
        for q in d['params']:
            if q.get('unit')=='px': vals[q['id']]*=drawn
    pre=src.astype(np.float32); pre[...,:3]*=pre[...,3:]/255
    img=toimg(src)
    bufs={'image':(img,1)}
    def go(sksl,down):
        r=skia.RuntimeEffect.MakeForShader(sksl); 
        eff=getattr(r,'effect',r)
        if eff is None: raise SystemExit(name+': '+str(r.errorText))
        b=skia.RuntimeShaderBuilder(eff); s=1/down
        import re
        for q,t,n in re.findall(r'(layout\(color\) )?uniform (\w+) (\w+);',sksl):
            if t=='shader':
                im,dn=bufs[n]
                m=skia.Matrix.Scale(dn/down,dn/down)
                b.setChild(n,im.makeShader(skia.TileMode.kDecal,skia.TileMode.kDecal,skia.SamplingOptions(skia.FilterMode.kLinear),m))
            elif n=='size': b.setUniform(n,skia.V2(w*s,h*s))
            elif q:
                c=vals[n].lstrip('#'); c=[int(c[i:i+2],16)/255 for i in (0,2,4)]; b.setUniform(n,skia.V4(*c,1))
            else: b.setUniform(n,float(auto[n] if n in auto and n not in kinds else vals[n]))
        W,H=max(1,int(-(-w//down))),max(1,int(-(-h//down)))
        sf=skia.Surface.MakeRaster(skia.ImageInfo.Make(W,H,skia.kRGBA_8888_ColorType,skia.kPremul_AlphaType))
        c=sf.getCanvas(); c.clear(0); p=skia.Paint(); p.setShader(b.makeShader()); p.setBlendMode(skia.BlendMode.kSrc); c.drawPaint(p)
        return sf.makeImageSnapshot()
    down=lambda ps: max(1,ps['downsample']*drawn) if name=='blobtrack' and ps['target']!='near' else ps['downsample']
    for ps in d.get('passes',[]): bufs[ps['target']]=(go(ps['sksl'],down(ps)),down(ps))
    out=go(d['sksl'],1)
    a=np.zeros((h,w,4),np.uint8); out.readPixels(skia.ImageInfo.Make(w,h,skia.kRGBA_8888_ColorType,skia.kPremul_AlphaType),a,w*4,0,0)
    return a
def onbg(a,bg): 
    al=a[...,3:].astype(np.float32)/255
    return np.clip(a[...,:3]+bg*(1-al),0,255).astype(np.uint8)
