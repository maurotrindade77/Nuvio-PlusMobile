package com.nuvio.ci.marker;

import android.app.Activity;
import android.media.audiofx.Visualizer;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;

/** Synthetic AVD only. Analyze playback mix after decoding, never open the microphone. */
public class Probe extends Activity {


    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (!android.os.Build.HARDWARE.startsWith("ranchu") &&
                !android.os.Build.MODEL.toLowerCase().contains("sdk")) {
            finish();
            return;
        }
        startForegroundService(new android.content.Intent(this, Meter.class));
        finish();
    }

    // A cached background Activity is suspended on API 36. Keep the disposable
    // analyzer active until the synthetic recording finishes or the lab stops it.
    public static final class Meter extends android.app.Service {
    private volatile boolean stopped;

    @Override public android.os.IBinder onBind(android.content.Intent intent) { return null; }
    @Override public int onStartCommand(android.content.Intent intent, int flags, int startId) {
        getSystemService(android.app.NotificationManager.class).createNotificationChannel(
            new android.app.NotificationChannel("test","Audio test",android.app.NotificationManager.IMPORTANCE_LOW));
        startForeground(11,new android.app.Notification.Builder(this,"test")
            .setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Synthetic playback test").build());
        new Thread(this::observe,"test-output-meter").start();
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        stopped=true;
        super.onDestroy();
    }

    private static double amplitude(byte[] sample, double frequency, double rate) {
        double re=0, im=0;
        for(int n=0;n<sample.length;n++) {
            int v=(sample[n]&255)-128;
            double a=2.*Math.PI*frequency*n/rate;
            re+=v*Math.cos(a);
            im+=v*Math.sin(a);
        }
        return Math.hypot(re,im)/sample.length;
    }

    private void observe() {
        Visualizer meter=null;
        try {
            meter=new Visualizer(0);
            int size=Visualizer.getCaptureSizeRange()[1];
            meter.setCaptureSize(size);
            meter.setScalingMode(Visualizer.SCALING_MODE_AS_PLAYED);
            meter.setEnabled(true);
            byte[] sample=new byte[size];
            Log.i("MarkerProbe","ready "+size);
            long until=SystemClock.elapsedRealtime()+2150000L;
            while(!stopped && SystemClock.elapsedRealtime()<until) {
                int result=meter.getWaveForm(sample);
                double rate=meter.getSamplingRate()/1000.;
                if (result==Visualizer.SUCCESS && rate>0) {
                    long stamp=SystemClock.elapsedRealtime();
                    long low=Math.round(amplitude(sample,440,rate)*100);
                    long high=Math.round(amplitude(sample,880,rate)*100);
                    Log.i("MarkerProbe",stamp+" "+low+" "+high);
                }
                SystemClock.sleep(50);
            }
        } catch(Exception ex) {
            Log.w("MarkerProbe","unavailable "+ex.getClass().getSimpleName());
        } finally {
            if(meter!=null) meter.release();
            stopSelf();
        }
    }
}
}
