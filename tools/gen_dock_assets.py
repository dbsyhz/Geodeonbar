from PIL import Image, ImageDraw, ImageFilter
import numpy as np, os
rng=np.random.default_rng(11)
OUT='/home/claude/geodeonbar/app/src/main/res/drawable-xxhdpi/'
S=3.0
def d(v): return int(round(v*S))

def blur1d(a, sigma):
    im=Image.fromarray(((a-a.min())/(np.ptp(a)+1e-9)*255).astype(np.uint8).reshape(-1,1))
    im=im.filter(ImageFilter.GaussianBlur(sigma))
    b=np.asarray(im).astype(float).reshape(-1)
    return (b-b.mean())/(b.std()+1e-9)

def blur2d(a, sigma):
    im=Image.fromarray(((a-a.min())/(np.ptp(a)+1e-9)*255).astype(np.uint8))
    b=np.asarray(im.filter(ImageFilter.GaussianBlur(sigma))).astype(float)
    return (b-b.mean())/(b.std()+1e-9)

def cap_mask(w, cap):
    """양 끝 모자 안에서만 1->0 으로 잦아든다. 잘라 붙이는 지점에서 0 이라야
       가운데 띠와 이어 붙일 때 선이 안 생긴다."""
    frac=max(cap*0.8,1)/w
    x=np.linspace(0,1,w)
    m=np.clip(1-np.minimum(x,1-x)/frac,0,1)**1.6
    return m[None,:]

def plate(w,h,rad, face_top, face_bot, rim_lo, rim_hi, rim_px, scuff, cap, bite=0.45):
    cm=cap_mask(w,cap)
    # --- 실루엣: y 방향으로만 갉고, x 방향 요철은 끝에서만 ---
    m=Image.new('L',(w*2,h*2),0)
    ImageDraw.Draw(m).rounded_rectangle([0,0,w*2-1,h*2-1],radius=rad*2,fill=255)
    m=np.asarray(m.resize((w,h),Image.LANCZOS)).astype(float)
    m = m + blur1d(rng.normal(0,1,h),1.2)[:,None]*255*0.035*bite \
          + blur2d(rng.normal(0,1,(h,w)),2.0)*255*0.05*bite*cm
    m=np.clip(m,0,255)

    inner=np.asarray(Image.fromarray(m.astype(np.uint8)).filter(ImageFilter.MinFilter(rim_px*2+1))).astype(float)
    inner=np.clip(inner + blur1d(rng.normal(0,1,h),1.5)[:,None]*7, 0, 255)

    # --- 결: 가로로 눕힌 줄. y 로만 변하니 가로로 늘려도 안 번진다 ---
    rows_f = blur1d(rng.normal(0,1,h),0.7)[:,None]
    rows_c = blur1d(rng.normal(0,1,h),7.0)[:,None]
    t=np.linspace(0,1,h)[:,None,None]
    face=np.stack([np.full((h,w),face_top[i])+(face_bot[i]-face_top[i])*np.linspace(0,1,h)[:,None] for i in range(3)],axis=2)
    face += (rows_f*2.6 + rows_c*3.0)[:,:,None]
    face += np.linspace(7,-9,h)[:,None,None]
    # 끝에만 얼룩을 조금
    face += (blur2d(rng.normal(0,1,(h,w)),8.0)*3.0*cm)[:,:,None]

    rim=np.stack([np.full((h,w),rim_hi[i])+(rim_lo[i]-rim_hi[i])*np.linspace(0,1,h)[:,None] for i in range(3)],axis=2)
    rim += (blur1d(rng.normal(0,1,h),1.0)[:,None]*6.0)[:,:,None]
    rim += (blur2d(rng.normal(0,1,(h,w)),1.6)*9.0*cm)[:,:,None]

    t2=(inner/255.0)[:,:,None]
    rgb=rim*(1-t2)+face*t2

    # 긁힘은 끝에만 (늘어나는 구간에 그으면 길게 늘어난다)
    lay=Image.new('L',(w,h),0); dr=ImageDraw.Draw(lay)
    for _ in range(scuff):
        side=rng.integers(0,2)
        x0=rng.integers(3,max(5,int(cap*0.6))) if side==0 else rng.integers(w-int(cap*0.6),w-6)
        y=rng.integers(int(h*0.18),int(h*0.82)); ln=rng.integers(4,max(6,int(cap*0.35)))
        dr.line([(x0,y),(x0+ln,y)],fill=int(rng.integers(45,105)),width=1)
    sc=np.asarray(lay.filter(ImageFilter.GaussianBlur(0.5))).astype(float)/255.0*22
    rgb=rgb+sc[:,:,None]*np.array([1.0,0.93,0.8])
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

TH=d(42); RAD=d(4)
TCAP=RAD+d(4)
# 기존 버튼과 같은 색. bg_btn_normal / bg_btn_primary 에서 그대로 가져온다.
idle = plate(d(150),TH,RAD,(26,19,13),(16,12,8),(96,70,34),(176,124,40),d(1),7,TCAP)
act  = plate(d(150),TH,RAD,(142,31,42),(104,20,30),(150,104,36),(240,172,44),d(1.5),9,TCAP)
prs  = plate(d(150),TH,RAD,(62,44,22),(40,28,14),(130,94,36),(214,156,52),d(1.2),6,TCAP)
save9(idle,'bg_dock_tab_idle',TCAP,d(3),13)
save9(act ,'bg_dock_tab_active',TCAP,d(3),13)
save9(prs ,'bg_dock_tab_pressed',TCAP,d(3),13)
