package com.drivemate.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.speech.RecognizerIntent;
import java.util.List;

/** Android speech UI adapter; text acceptance/session rules live outside the activity and Android APIs. */
final class VoiceSearchController {
    static final int REQUEST=12;
    interface Host {boolean canSearch();void error(String message);void search(String query);}
    private final Activity activity;private final Host host;
    private final VoiceSearchPolicy.Session session=new VoiceSearchPolicy.Session();
    VoiceSearchController(Activity activity,Host host){this.activity=activity;this.host=host;}
    boolean pending(){return session.pending();}
    void restorePending(boolean value){session.restorePending(value);}
    void start(){
        if(!host.canSearch()){host.error("End navigation and wait for route calculation before changing the destination.");return;}
        if(session.pending())return;
        new AlertDialog.Builder(activity).setTitle("Search by voice")
            .setMessage("Uses your phone's Android speech service, which may send audio to its provider. Offline recognition is requested but depends on that service. You will review the recognised text before searching. You can also type an address or postcode.")
            .setPositiveButton("Continue",(dialog,which)->launch()).setNegativeButton("Cancel",null).show();
    }
    @SuppressWarnings("deprecation")
    private void launch(){
        if(!session.begin(host.canSearch())){if(!host.canSearch())host.error("End navigation before changing the destination.");return;}
        Intent intent=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE,"en-GB");
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,VoiceSearchPolicy.MAX_RESULTS);
        intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true);
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT,"Say an address, place or postcode");
        try{activity.startActivityForResult(intent,REQUEST);}
        catch(ActivityNotFoundException unavailable){session.finish(false);host.error("No speech service is available. Enable an Android speech service, or type an address or postcode.");}
        catch(SecurityException denied){session.finish(false);host.error("The speech service could not open. Check its permissions, or type an address or postcode.");}
    }
    void result(int resultCode,Intent data){
        if(!session.finish(host.canSearch()))return;
        if(resultCode==Activity.RESULT_CANCELED)return;
        if(resultCode!=Activity.RESULT_OK||data==null){host.error("Speech search did not return a result. Try again or type an address or postcode.");return;}
        List<String> raw;
        try{raw=data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);}
        catch(android.os.BadParcelableException|ClassCastException malformed){host.error("The speech result could not be read. Try again or type your destination.");return;}
        List<String> choices=VoiceSearchPolicy.alternatives(raw);
        if(choices.isEmpty()){host.error("No usable address or postcode was heard. Try again or type your destination.");return;}
        long revision=session.revision();
        if(choices.size()==1){
            new AlertDialog.Builder(activity).setTitle("Search for this?").setMessage(choices.get(0))
                .setPositiveButton("Search",(dialog,which)->choose(revision,choices.get(0))).setNegativeButton("Cancel",(dialog,which)->session.choose(revision,false))
                .setOnCancelListener(dialog->session.choose(revision,false)).show();
        }else{
            new AlertDialog.Builder(activity).setTitle("Choose what you said")
                .setItems(choices.toArray(new String[0]),(dialog,which)->choose(revision,choices.get(which)))
                .setNegativeButton("Cancel",(dialog,which)->session.choose(revision,false)).setOnCancelListener(dialog->session.choose(revision,false)).show();
        }
    }
    private void choose(long revision,String query){
        if(!session.choose(revision,host.canSearch()))return;
        host.search(query);
    }
}
