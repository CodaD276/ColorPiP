package com.local.colorpip.xposed;

import java.util.Random;

public class PipOpticsCheck {
    public static void main(String[] args) {
        for (String transfer : new String[]{null, "HDR10/PQ", "HLG", "Dolby Vision", "?", "HDR10+/Vivid"}) {
            for (int q : new int[]{0,16,64,80,120,125,126}) assert !PipOptics.useDecoder(transfer,q);
        }
        assert PipOptics.useDecoder("SDR",0) && PipOptics.useDecoder("SDR",80);
        assert !PipOptics.useDecoder("SDR",125) && !PipOptics.useDecoder("SDR",126);
        assert PipOptics.canSample(false,false,true);
        assert !PipOptics.canSample(false,false,false);
        assert !PipOptics.canSample(false,true,true);
        assert !PipOptics.canSample(true,false,true);
        assert PipOptics.acceptsFrame(1,2,true,499,500);
        assert !PipOptics.acceptsFrame(1,2,true,501,500);
        assert !PipOptics.acceptsFrame(1,1,true,400,500);
        assert !PipOptics.acceptsFrame(1,2,false,400,500);
        assert !PipOptics.acceptsFrame(-1,2,true,400,500);
        assert PipOptics.fade(-1)==0 && PipOptics.fade(.5f)==.5f && PipOptics.fade(2)==1;
        assert PipOptics.retryDelay(1)>0 && PipOptics.retryDelay(3)>0 && PipOptics.retryDelay(4)<0;
        PipSampling<Object> gate=new PipSampling<>();
        assert gate.schedule() && !gate.schedule();
        int first=gate.start(true);
        assert first>=0 && !gate.schedule();
        gate.invalidate(true);
        assert !gate.complete(first) && gate.schedule();
        int next=gate.start(true);
        assert gate.complete(next);
        Object playing = new Object(), paused = new Object();
        gate.publish(playing);
        assert gate.coversVideo();
        assert gate.schedule();
        int old = gate.start(true);
        gate.paused = true;
        gate.refresh();
        assert gate.lens()==playing && !gate.coversVideo();
        assert !gate.complete(old) && gate.schedule();
        assert gate.complete(gate.start(true));
        gate.publish(paused);
        assert gate.lens()==paused && !gate.coversVideo();
        for(int i=0;i<10000;i++) assert !gate.schedule();
        gate.paused=false;
        gate.refresh();
        assert gate.lens()==paused && !gate.coversVideo();
        assert gate.schedule() && gate.complete(gate.start(true));
        gate.publish(playing);
        assert gate.coversVideo() && gate.lens()==playing;
        gate.refresh();
        gate.invalidate(true);
        assert gate.lens()==null && !gate.coversVideo();
        gate.publish(playing);
        gate.invalidate(false);
        assert gate.lens()==null && !gate.coversVideo();
        assert gate.schedule();
        assert gate.complete(gate.start(true));
        gate.publish(playing);
        gate.disable();
        assert gate.lens()==null && !gate.schedule();
        gate.invalidate(false);
        assert !gate.schedule();
        gate.invalidate(true);
        assert gate.schedule();
        next=gate.start(true);
        gate.publish(playing);
        gate.close();
        assert gate.lens()==null && !gate.complete(next) && !gate.schedule();
        Random rng=new Random(42);
        PipBackdropBlur.Kernel kernel=new PipBackdropBlur.Kernel();
        for (int n=0;n<20000;n++) {
            int w=128+rng.nextInt(3200), h=96+rng.nextInt(2400);
            int x=1+rng.nextInt(w), y=1+rng.nextInt(h);
            float gain=rng.nextFloat()*4.8f;
            long area=PipBlurArea.extent(w,h,new int[]{0,0,x,y},gain);
            int tw=(int)(area>>32),th=(int)area;
            assert tw<=w && th<=h;
            if (w*h<1024*1024) assert tw==w && th==h;
            float sigma=PipBackdropBlur.sigma(Math.min(x,y),gain);
            kernel.update(sigma);
            int margin=PipBackdropBlur.support(sigma)+2;
            assert tw>=Math.min(w,x+2*margin) && th>=Math.min(h,y+2*margin);
            double total=kernel.center;
            for(int j=0;j<kernel.pairs;j++) total+=kernel.taps[2*j+1]*2;
            assert Math.abs(1-total)<1e-5;
        }
        System.out.println("PiP optics, frame gate, 20000 tile/kernel checks OK");
    }
}
