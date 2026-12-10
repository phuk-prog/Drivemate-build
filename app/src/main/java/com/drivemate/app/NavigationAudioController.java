package com.drivemate.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/** Owns speech policy, focus and playback on one audio looper. The UI only submits commands. */
final class NavigationAudioController {
    interface Readiness { void changed(boolean ready); }
    private final HandlerThread thread=new HandlerThread("dm-navigation-audio",android.os.Process.THREAD_PRIORITY_DEFAULT);
    private final Handler worker,main=new Handler(Looper.getMainLooper());
    private final Context app;
    private volatile Readiness readiness;
    private volatile boolean initialised;
    private final VoiceQueue queue=new VoiceQueue();
    private final AtomicInteger epoch=new AtomicInteger(),submitted=new AtomicInteger();
    private final HashSet<String> automatic=new HashSet<>();
    private volatile boolean ready,busy,closed;
    private volatile long lastSpeech=-1;
    private AudioManager manager;
    private AudioFocusRequest focus;
    private TextToSpeech speech;
    private VoiceOutput routed;
    private int routedCount,serial;
    NavigationAudioController(Context context,Readiness readiness){
        app=context.getApplicationContext();this.readiness=readiness;
        thread.start();worker=new Handler(thread.getLooper());worker.post(this::initialise);
    }
    private void initialise(){
        if(closed)return;
        manager=(AudioManager)app.getSystemService(Context.AUDIO_SERVICE);
        routed=new VoiceOutput(app,this::routedFinished,worker);
        speech=new TextToSpeech(app,status->worker.post(()->{
            if(closed||speech==null)return;
            if(status==TextToSpeech.SUCCESS){
                speech.setAudioAttributes(speechAttributes());
                int lang=speech.setLanguage(Locale.UK);
                ready=lang!=TextToSpeech.LANG_MISSING_DATA&&lang!=TextToSpeech.LANG_NOT_SUPPORTED;
                speech.setOnUtteranceProgressListener(new UtteranceProgressListener(){
                    @Override public void onStart(String id){DriveTrace.voice("START",id);}
                    @Override public void onDone(String id){DriveTrace.voice("DONE",id);worker.post(()->finished(id));}
                    @Override public void onError(String id){DriveTrace.voice("ERROR",id);worker.post(()->finished(id));}
                    @Override public void onStop(String id,boolean interrupted){DriveTrace.voice("STOP","id="+id+" interrupted="+interrupted);worker.post(()->finished(id));}
                });
            }
            initialised=true;main.post(()->{Readiness listener=readiness;if(!closed&&listener!=null)listener.changed(ready);});
        }));
    }
    /**
     * Android never lets a recorder capture USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, so while "Record my drive" is running the
     * prompts are spoken as USAGE_MEDIA speech instead. Nothing else about playback changes; focus still uses navigation guidance.
     */
    private static AudioAttributes speechAttributes(){
        int usage=DriveRecorderService.isRecording()?AudioAttributes.USAGE_MEDIA:AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE;
        return new AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    }
    private static AudioAttributes attributes(){return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();}
    void setReadiness(Readiness listener){readiness=listener;if(listener!=null&&initialised)main.post(()->{if(!closed&&readiness==listener)listener.changed(ready);});}
    boolean ready(){return ready&&!closed;}
    boolean busy(){return !closed&&(busy||submitted.get()>0);}
    long lastSpeechAt(){return lastSpeech;}
    void resetDuplicates(){if(!closed)worker.post(queue::reset);}
    void say(String message,int priority,float volume,boolean pauseMusic){
        if(message==null||message.trim().isEmpty())return;
        if(!ready()){DriveTrace.voice("NOT_READY",message);return;}
        DriveTrace.voice("REQUEST p"+priority,message);
        int ticket=epoch.get();submitted.incrementAndGet();
        if(!worker.post(()->{
            try{
                if(closed||ticket!=epoch.get()||!ready)return;
                VoiceQueue.Action action=queue.offer(priority,message,SystemClock.elapsedRealtime());
                if(action==VoiceQueue.Action.DROP){DriveTrace.voice("DROPPED",message);return;}
                boolean flush=action==VoiceQueue.Action.PLAY_NOW;DriveTrace.voice(flush?"PLAY_NOW (interrupts current)":"QUEUED",message);
                if(flush)clearPlayback();
                lastSpeech=SystemClock.elapsedRealtime();
                requestFocus(pauseMusic);
                android.content.SharedPreferences prefs=app.getSharedPreferences("drivemate_settings",Context.MODE_PRIVATE);
                int fallback=prefs.getInt(VoiceRouting.prefKey(""),VoiceRouting.AUTOMATIC);
                String car=routed.carName();
                routed.setMode(VoiceRouting.clamp(car.isEmpty()?fallback:prefs.getInt(VoiceRouting.prefKey(car),fallback)));
                if(routed.routed()){
                    if(!automatic.isEmpty()){automatic.clear();speech.stop();}
                    DriveTrace.voice("ROUTED_OUTPUT",message);routedCount++;busy=true;routed.say(message,false,volume);
                }else{
                    if(routedCount>0){routedCount=0;routed.stop();}
                    String id="dm-auto-"+(++serial);DriveTrace.voice("SPEAK "+id,message);
                    automatic.add(id);busy=true;
                    Bundle params=new Bundle();params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME,volume);
                    speech.setAudioAttributes(speechAttributes());
                    if(speech.speak(message,flush?TextToSpeech.QUEUE_FLUSH:TextToSpeech.QUEUE_ADD,params,id)!=TextToSpeech.SUCCESS)finished(id);
                }
            }finally{submitted.decrementAndGet();}
        }))submitted.decrementAndGet();
    }
    private void requestFocus(boolean pause){
        if(manager==null||focus!=null)return;
        focus=new AudioFocusRequest.Builder(VoiceRouting.focusGain(pause)).setAudioAttributes(attributes())
                .setOnAudioFocusChangeListener(change->{},worker).build();
        manager.requestAudioFocus(focus);
    }
    private void finished(String id){if(automatic.remove(id))finishIfIdle();}
    private void routedFinished(){if(routedCount>0){routedCount--;finishIfIdle();}}
    private void finishIfIdle(){
        if(!automatic.isEmpty()||routedCount>0)return;
        busy=false;queue.finished();releaseFocus();
    }
    private void releaseFocus(){if(manager!=null&&focus!=null)manager.abandonAudioFocusRequest(focus);focus=null;}
    private void clearPlayback(){
        automatic.clear();routedCount=0;busy=false;
        if(speech!=null)speech.stop();
        if(routed!=null)routed.stop();
    }
    private void stopInternal(){clearPlayback();queue.reset();releaseFocus();}
    void stop(){DriveTrace.voice("STOP_ALL","audio stopped");epoch.incrementAndGet();if(!closed)worker.post(this::stopInternal);}
    void shutdown(){
        if(closed)return;closed=true;epoch.incrementAndGet();
        worker.post(()->{stopInternal();if(routed!=null)routed.shutdown();if(speech!=null){speech.shutdown();speech=null;}thread.quitSafely();});
    }
    /** A small platform query for the settings dialog; no playback state is touched. */
    String carName(){return VoiceOutput.carName(app);}
}
