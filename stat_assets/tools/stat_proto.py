import cv2, numpy as np, glob, json, collections
ROW_Y0 = 1370                     # f3 strips start at y=1370 (full frame)
STATS = ['bang','atk','aspd','mana']
KOR = {'bang':'방깍','atk':'공증','aspd':'공속','mana':'마법회복'}
def wmask(c):
    hsv=cv2.cvtColor(c,cv2.COLOR_BGR2HSV)
    return (((hsv[:,:,2]>190)&(hsv[:,:,1]<70))*255).astype(np.uint8)
def fillmask(c):
    hsv=cv2.cvtColor(c,cv2.COLOR_BGR2HSV)
    white=(hsv[:,:,2]>185)&(hsv[:,:,1]<80)
    red=(c[:,:,2]>190)&(c[:,:,1]<175)&(c[:,:,0]<175)
    return ((white|red)*255).astype(np.uint8)

def build_icon_templates():
    centers={'bang':646,'atk':717,'aspd':787,'mana':857}
    frames=[f'/tmp/stat/f3/사신1_{i:03d}.png' for i in range(10,60,4)]
    tpl={}
    for k,cx in centers.items():
        acc=[]
        for f in frames:
            a=cv2.imread(f)
            acc.append(wmask(a[1420-ROW_Y0:1455-ROW_Y0, cx-18:cx+18]).astype(np.float32))
        m=(np.median(np.array(acc),axis=0)>127).astype(np.uint8)*255
        tpl[k]=m
        a=cv2.imread(frames[2]); cv2.imwrite(f'/tmp/stat/tpl/icon_{k}.png', a[1420-ROW_Y0:1455-ROW_Y0, cx-18:cx+18])
        cv2.imwrite(f'/tmp/stat/tpl/icon_{k}_mask.png', m)
    return tpl

def find_icons(row, tpl, thr=0.55):
    m=wmask(row)
    found={}
    for k,t in tpl.items():
        r=cv2.matchTemplate(m,t,cv2.TM_CCOEFF_NORMED)
        _,mx,_,loc=cv2.minMaxLoc(r)
        if mx>=thr: found[k]=(mx,loc[0],loc[1])
    return found

def segment(mask):
    n,lab,st,_=cv2.connectedComponentsWithStats(mask,connectivity=8)
    comps=[st[i] for i in range(1,n) if st[i][3]>=5 and st[i][4]>=6]
    tall=[c for c in comps if c[3]>=12]
    if not tall: return []
    top=int(np.median([c[1] for c in tall])); bot=int(np.median([c[1]+c[3] for c in tall]))
    band=max(1,bot-top)
    keep=[]
    for c in comps:
        ov=min(bot,c[1]+c[3])-max(top,c[1])
        if ov>=0.5*min(band,c[3]) and c[3]<=band*1.3: keep.append([c[0],c[0]+c[2]])
    keep.sort()
    merged=[]
    for a,b in keep:
        if merged and a<=merged[-1][1]-1: merged[-1][1]=max(merged[-1][1],b)
        else: merged.append([a,b])
    out=[]
    for a,b in merged:
        sub=mask[top:bot,a:b]
        if sub.size==0: continue
        out.append(sub)
    return out

def norm(g): return cv2.resize(g,(14,20),interpolation=cv2.INTER_AREA).astype(np.float32)/255.

def number_box(row, x, y):
    # 아이콘 아래 숫자 칸: 아이콘(36px) 중심 ±38, 아이콘 아래 1~30px
    cx=x+18
    y0=y+35; y1=min(row.shape[0], y0+28)
    return row[y0:y1, max(0,cx-40):cx+40]

def read_number(box, digits):
    gl=segment(fillmask(box))
    if not gl: return None,0
    s='';worst=1.0
    for g in gl:
        v=norm(g); best=None;bs=-1
        for ch,t in digits.items():
            sc=1-np.abs(v-t).mean()
            if sc>bs: bs,best=sc,ch
        s+=best; worst=min(worst,bs)
    return s,worst
