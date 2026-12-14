"""Offline motion samples. Run with Python 3; no Android SDK or dependencies needed.

The UI loads the packaged data once. The slower 70% clock lives in OrbitView,
not in the sampled motion. Run with --check to verify the checked-in asset.
"""
import struct
import sys
import math as m
from pathlib import Path
from statistics import median
FPS=240
TURN=3.6
T=18
g=6.90
N=T*FPS
tau=m.tau

def deriv(s):
    # Equal point masses, equal lengths. Angles measured from the downward vertical.
    a,b,da,db=s
    k=m.cos(a-b); j=m.sin(a-b)
    p=-2*g*m.sin(a)-db*db*j
    q=-g*m.sin(b)+da*da*j
    return da,db,(p-k*q)/(2-k*k),(2*q-k*p)/(2-k*k)

def advance(s):
    shift=lambda k,r:[p+t*r/FPS for p,t in zip(s,k)]
    a=deriv(s);b=deriv(shift(a,.5));c=deriv(shift(b,.5));d=deriv(shift(c,1))
    return [v+(r+2*t+2*u+w)/(6*FPS) for v,r,t,u,w in zip(s,a,b,c,d)]
def energy(s):
    a,b,da,db=s
    return da*da+db*db/2+da*db*m.cos(a-b)-g*(2*m.cos(a)+m.cos(b))

def response():
    # Blend two seconds of history at the seam, then smooth out high-frequency jerks.
    s=[2.24,-1.18,.08,.55]
    start=energy(s)
    pad=2*FPS
    impulses=[]
    for i in range(N+pad):
        s=advance(s)
        a,b=s[:2]
        impulses.append(.57*m.sin(a)+.43*m.sin(b))
    assert abs(energy(s)-start)<.001
    for i in range(pad):
        q=i/pad; u=q*q*q*(10-15*q+6*q*q)
        impulses[i]=u*impulses[i]+(1-u)*impulses[i+N]
    taps=[(i,m.exp(-.5*(i/(.165*FPS))**2)) for i in range(-120,121,3)]
    total=sum(x[1] for x in taps)
    return [sum(impulses[(i+j)%N]*weight for j,weight in taps)/total for i in range(N)]

def orbit_clock():
    # Clock the five turns at the original cadence. Each gap is a joint between two
    # arcs. The shoulders of the fall peak when both joints straddle the nadir.
    steps=3600
    def response_at(degrees):
        def bump(x,sigma):return m.exp(-.5*((degrees-x)/sigma)**2)
        fall=bump(180,35)+1.12*(bump(139,15)+bump(221,15))
        crest=.18*m.cos(m.radians(4*degrees))*(bump(0,55)+bump(360,55))
        return fall,crest
    samples=[response_at((i+.5)*360/steps) for i in range(steps)]
    mean=sum(fall for fall,_ in samples)/steps
    distance=[0.]
    for fall,crest in samples:
        distance.append(distance[-1]+.455+.545*fall/mean+crest)
    def angle(phase):
        turns,part=divmod(phase,360)
        k=part*steps/360
        i=min(steps-1,int(k))
        point=distance[i]+(distance[i+1]-distance[i])*(k-i)
        return 360*(turns+point/distance[-1])
    return angle

def table():
    roll=orbit_clock()
    dx=response()
    out=[]
    for i in range(N+1):
        phase=360*i/(FPS*TURN)+16
        angles=[]
        for j,offset in enumerate([0,88,175,268]):
            perturb=7*dx[(i+round(FPS*offset*TURN/360))%N]
            angles.append(roll(phase+offset+perturb))
        out.append(angles)
    return out

def check(rows):
    widths=[];vel=[];bottom=[];top=[];center=[]
    for row in rows:
        intervals=[b-a for a,b in zip(row,row[1:]+[row[0]+360])]
        widths.extend(d-24 for d in intervals)
        center.append([a+d/2 for a,d in zip(row,intervals)])
    for one,two in zip(center,center[1:]):
        for a,b in zip(one,two):
            v=FPS*(b-a)
            vel.append(v)
            if abs(a%360-180)<25:bottom.append(v)
            if abs(a%360-180)>155:top.append(v)
    edges=[(b-a)*FPS for old,new in zip(rows,rows[1:]) for a,b in zip(old,new)]
    fmt=lambda x:round(x,2)
    print('lengths',fmt(min(widths)),fmt(max(widths)),'velocity',fmt(min(vel)),fmt(max(vel)), 'edge rates',fmt(min(edges)),fmt(max(edges)), 'median top/bottom',fmt(median(top)),fmt(median(bottom)))
    print('bottom/top ratio',fmt(median(bottom)/median(top)), 'seam error',max(abs(b-a-T/TURN*360) for a,b in zip(rows[0],rows[-1])))
    assert min(widths)>10 and min(edges)>0 and min(vel)>0 and median(bottom)>median(top)*3.5


def generate(rows):
    # 18 seconds at 60 Hz. Four 16-bit joint positions per sample, unwrapped.
    stride=FPS//60
    points=[tuple(round(a*28) for a in r) for r in rows[::stride]]
    angular_error=0
    for i,r in enumerate(rows[:-1]):
        idx,rem=divmod(i,stride)
        for j,a in enumerate(r):
            u,v=points[idx][j],points[idx+1][j]
            angular_error=max(angular_error,abs(a-(u+(v-u)*rem/stride)/28))
    print('max joint error (degrees)',angular_error)
    assert angular_error<.08
    # First 2 units of the symmetric reflection, 1/512 intervals.
    # The final sample is below half a byte even for the brightest face.
    light=lambda q: .60*m.exp(-4.4*q*q)+.40*m.exp(-10*q*q)
    curve=bytes(round(255*light(i/512)) for i in range(1025))
    error=max(abs(light(i/8192)-curve[round(i/16)]/255) for i in range(16385))
    print('max reflection error (8-bit alpha)',error*.8*.218*255)
    assert error*.8*.218*255<.25 and curve[-1]==0
    return b''.join(struct.pack('>4H',*p) for p in points)+curve


if __name__=='__main__':
    rows=table()
    check(rows)
    data=generate(rows)
    path=Path(__file__).resolve().parents[1]/'app/src/main/assets/colorpip_motion.bin'
    assert len(data)==9673
    if '--check' in sys.argv:
        assert path.read_bytes()==data, 'regenerate the motion asset'
    else:
        path.write_bytes(data)
    print(len(data),'bytes')
