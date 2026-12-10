package com.drivemate.app;

/** Ordered turn/alert scheduling state shared by the attached and detached navigation paths. */
final class NavigationSpeechState {
    enum Turn { NONE, NOW, APPROACH, EARLY, LANE, REASSURE }
    private int early=-1,close=-1,immediate=-1,lane=-1,reassurance=-1;
    private String lanePrompt="";
    private long speedAt,trafficAt;
    private double trafficStart=-1;
    synchronized void resetTurns(){early=close=immediate=lane=-1;lanePrompt="";}
    synchronized void reset(){resetTurns();reassurance=-1;speedAt=trafficAt=0;trafficStart=-1;}
    synchronized Turn turn(int index,double distance,float speed,int mode,String prompt){
        double urgent=NavigationMatch.immediateDistance(speed),approach=NavigationMatch.approachDistance(speed),far=NavigationMatch.earlyDistance(speed);
        if(distance<=urgent&&immediate!=index){immediate=index;return DrivingVoicePolicy.turn(mode,2)?Turn.NOW:Turn.NONE;}
        if(distance>urgent&&distance<=approach&&close!=index&&immediate!=index){
            close=index;if(!DrivingVoicePolicy.turn(mode,1))return Turn.NONE;
            if(!prompt.isEmpty()){lane=index;lanePrompt=prompt;}return Turn.APPROACH;
        }
        if(distance>approach&&distance<=far&&early!=index&&close!=index&&immediate!=index){
            early=index;if(!DrivingVoicePolicy.turn(mode,0))return Turn.NONE;
            if(!prompt.isEmpty()){lane=index;lanePrompt=prompt;}return Turn.EARLY;
        }
        if(distance>urgent&&!prompt.isEmpty()&&(lane!=index||!prompt.equals(lanePrompt))&&DrivingVoicePolicy.turn(mode,1)){
            lane=index;lanePrompt=prompt;return Turn.LANE;
        }
        if(mode==DrivingVoicePolicy.FULL&&distance>Math.max(2400,far*2)&&reassurance!=index&&speed>3){
            reassurance=index;return Turn.REASSURE;
        }
        return Turn.NONE;
    }
    synchronized boolean speedWarning(long now){
        if(speedAt!=0&&now-speedAt<=120000)return false;speedAt=now;return true;
    }
    synchronized boolean trafficWarning(double start,long now){
        if((trafficStart>=0&&Math.abs(trafficStart-start)<=50)||(trafficAt!=0&&now-trafficAt<=90000))return false;
        trafficStart=start;trafficAt=now;return true;
    }
}
