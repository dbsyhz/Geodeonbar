from PIL import Image, ImageDraw, ImageFilter
import numpy as np, os
rng=np.random.default_rng(5)
OUT='/home/claude/geodeonbar/app/src/main/res/drawable-xxhdpi/'
S=3.0; SS=4
def d(v): return int(round(v*S))

def soft2(shape,sig):
    a=rng.normal(0,1,shape)
    im=Image.fromarray(((a-a.min())/(np.ptp(a)+1e-9)*255).astype(np.uint8))
    return (np.asarray(im.filter(ImageFilter.GaussianBlur(sig))).astype(float)-128)/64.0
def soft1(n,sig):
    a=rng.normal(0,1,n)
    im=Image.fromarray(((a-a.min())/(np.ptp(a)+1e-9)*255).astype(np.uint8).reshape(-1,1))
    return ((np.asarray(im.filter(ImageFilter.GaussianBlur(sig))).astype(float).reshape(-1))-128)/64.0

def oct_pts(w,h,c): return [(c,0),(w-c,0),(w,c),(w,h-c),(w-c,h),(c,h),(0,h-c),(0,c)]

def poly(w,h,cut,inset,width=None):
    im=Image.new('L',(w*SS,h*SS),0); dr=ImageDraw.Draw(im)
    i=inset*SS; W,H,C=w*SS-i*2,h*SS-i*2,max(1,cut*SS-i//2)
    p=[(x+i,y+i) for x,y in oct_pts(W,H,C)]
    if width is None: dr.polygon(p,fill=255)
    else: dr.polygon(p,outline=255,width=max(1,width*SS))
    return np.asarray(im.resize((w,h),Image.LANCZOS)).astype(float)/(1 if width is None else 255.0)

def cap_mask(w,cap):
    """끝에서만 1, 늘어나는 가운데에선 0. 이음선이 안 생기게 모자 안에서 잦아든다."""
    frac=max(cap*0.75,1)/w; x=np.linspace(0,1,w)
    return (np.clip(1-np.minimum(x,1-x)/frac,0,1)**1.5)[None,:]

def plate(w,h,cut,cap,face_top,face_bot,br_hi,br_lo):
    cm=cap_mask(w,cap)
    m=poly(w,h,cut,0)
    edge=np.clip(m-poly(w,h,cut,1),0,255)/255.0
    m=np.clip(m-edge*np.clip(soft1(h,1.3)[:,None]+soft2((h,w),1.2)*cm,0,1.2)*110,0,255)

    t=np.linspace(0,1,h)[:,None]
    face=np.stack([face_top[i]+(face_bot[i]-face_top[i])*t for i in range(3)],axis=2)*np.ones((1,w,1))
    face=face+(soft1(h,9.0)[:,None]*2.4)[:,:,None]+(soft2((h,w),13.0)*3.0*cm)[:,:,None]
    yy=np.linspace(-1,1,h)[:,None]
    face=face-np.clip(yy**2*0.45,0,1)[:,:,None]*10

    g=np.linspace(0,1,h)[:,None,None]
    brass=np.array(br_hi,float)*(1-g)+np.array(br_lo,float)*g
    brass=brass+(soft1(h,1.0)[:,None]*6.0)[:,:,None]+(soft2((h,w),1.1)*7.0*cm)[:,:,None]

    lip=poly(w,h,cut,0,1); bev=poly(w,h,cut,1,2); inn=poly(w,h,cut,d(3),1)
    bev=bev*np.clip(1-np.clip(soft2((h,w),0.9)*cm,0,1)*0.45,0,1)

    rgb=face*(1-lip[:,:,None]*0.75)+np.array([18,12,8],float)*lip[:,:,None]*0.75
    rgb=rgb*(1-bev[:,:,None])+brass*bev[:,:,None]
    rgb=rgb*(1-inn[:,:,None]*0.55)+(np.array(br_hi,float)*0.42)*inn[:,:,None]*0.55

    lay=Image.new('L',(w,h),0); dr=ImageDraw.Draw(lay)
    for _ in range(9):
        cx=rng.integers(d(2),max(d(3),cap-d(1))) if rng.integers(0,2) else rng.integers(w-cap+d(1),w-d(2))
        cy=rng.integers(d(2),h-d(2)); ln=rng.integers(d(1),d(4))
        dr.line([(cx,cy),(cx+ln,cy)],fill=int(rng.integers(55,120)),width=1)
    sc=np.asarray(lay.filter(ImageFilter.GaussianBlur(0.4))).astype(float)/255.0*24
    rgb=rgb+sc[:,:,None]*np.array([1.0,0.93,0.78])
    return Image.fromarray(np.dstack([np.clip(rgb,0,255),m]).astype(np.uint8),'RGBA')

def save9(img,name,cap,strip,pad_dp):
    w,h=img.size
    core=Image.new('RGBA',(cap*2+strip,h),(0,0,0,0))
    core.paste(img.crop((0,0,cap,h)),(0,0))
    mx=w//2-strip//2
    core.paste(img.crop((mx,0,mx+strip,h)),(cap,0))
    core.paste(img.crop((w-cap,0,w,h)),(cap+strip,0))
    nw=core.width
    out=Image.new('RGBA',(nw+2,h+2),(0,0,0,0)); out.paste(core,(1,1)); px=out.load()
    for x in range(cap,cap+strip): px[x+1,0]=(0,0,0,255)
    for y in range(h//2-1,h//2+1): px[0,y+1]=(0,0,0,255)
    pad=d(pad_dp)
    for x in range(1+pad,nw+1-pad): px[x,h+1]=(0,0,0,255)
    vp=d(4)
    for y in range(1+vp,h+1-vp): px[nw+1,y]=(0,0,0,255)
    f=OUT+name+'.9.png'; out.save(f,optimize=True)
    print(f'{name:24s} {nw}x{h}  최소 {(nw-strip)/S:.0f}dp  {os.path.getsize(f)//1024}KB')

W=d(150); H=d(44); CUT=d(6); CAP=CUT+d(5)
idle=plate(W,H,CUT,CAP,(28,21,14),(15,11,8),(188,144,66),(88,64,30))
act =plate(W,H,CUT,CAP,(150,34,46),(104,20,30),(238,196,112),(126,92,44))
prs =plate(W,H,CUT,CAP,(64,46,24),(40,28,14),(220,170,80),(110,80,36))
save9(idle,'bg_dock_tab_idle',CAP,d(3),13)
save9(act ,'bg_dock_tab_active',CAP,d(3),13)
save9(prs ,'bg_dock_tab_pressed',CAP,d(3),13)
