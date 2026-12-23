package com.polyvoice.studio;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.media.*;
import android.os.*;
import java.io.IOException;
import java.util.Arrays;

public final class RealtimeVoiceService extends Service {
 static final AudioSessionGate GATE=new AudioSessionGate();
 static volatile boolean enabled,captureAllowed;
 static volatile int voice=0;
 static volatile String status="Voz ao vivo desativada.";
 private static final int RATE=48000,BLOCK=9600,NOTIFY=84;
 private static final String CHANNEL="poly_monitor_v11";
 private final Handler main=new Handler(Looper.getMainLooper());
 private volatile boolean stopping,destroyed;
 private static final String DIAG="monitor_diagnostics_v21";
 static void restoreDiagnostic(Context c){if(!enabled&&status.equals("Voz ao vivo desativada.")){String previous=c.getSharedPreferences(DIAG,MODE_PRIVATE).getString("end","");if(!previous.isEmpty())status=previous;}}
 private void saveStatus(String msg){getSharedPreferences(DIAG,MODE_PRIVATE).edit().putString("end",msg).apply();}
 private volatile AudioTrack track;
 private Thread worker;
 private boolean receiverRegistered,owns;
 private final BroadcastReceiver screenOff=new BroadcastReceiver(){public void onReceive(Context c,Intent i){}};
 private final Runnable guard=new Runnable(){public void run(){
  if(destroyed||stopping)return;
  NotificationManager nm=getSystemService(NotificationManager.class);
  NotificationChannel ch=nm.getNotificationChannel(CHANNEL);
  if(!nm.areNotificationsEnabled()||ch==null||ch.getImportance()==NotificationManager.IMPORTANCE_NONE||checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){requestStop();return;}
  main.postDelayed(this,500);
 }};
 @Override public IBinder onBind(Intent i){return null;}
 private PendingIntent action(String name,int code){return PendingIntent.getService(this,code,new Intent(this,RealtimeVoiceService.class).setAction(name),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
 private Notification notice(String message){
  PendingIntent open=PendingIntent.getActivity(this,1,new Intent(this,StudioActivity.class),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE),stop=action("stop",2);
  return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Poly V23 • "+EffectSettings.mix.name(EffectSettings.name(voice))).setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message)).setContentIntent(open).addAction(new Notification.Action.Builder(null,"Alternar modo",action("mode",3)).build()).addAction(new Notification.Action.Builder(null,"Trocar efeito",action("changefx",4)).build()).addAction(new Notification.Action.Builder(null,"Desativar",stop).build()).setDeleteIntent(stop).setOnlyAlertOnce(true).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build();
 }
 private void report(String msg){if(destroyed)return;status=msg;main.post(()->{if(!destroyed&&enabled&&!stopping)getSystemService(NotificationManager.class).notify(NOTIFY,notice(status));});}
 @Override public int onStartCommand(Intent i,int flags,int id){
  EffectSettings.load(this);String action=i==null?"stop":i.getAction();
  if("stop".equals(action)){requestStop();return START_NOT_STICKY;}
  if(enabled){if("mode".equals(action))EffectSettings.setMix(this,EffectSettings.mix.withMode((EffectSettings.mix.mode+1)%3));else if("changefx".equals(action))EffectSettings.select(this,voice==0?1:0);else if("poly".equals(action))EffectSettings.select(this,0);else if("robot".equals(action)||"robot2".equals(action))EffectSettings.select(this,1);return START_NOT_STICKY;}
  if(!"enable".equals(action)||!GATE.acquire(this,true)){stopSelf();return START_NOT_STICKY;}
  owns=true;
  try{
   NotificationManager nm=getSystemService(NotificationManager.class);nm.createNotificationChannel(new NotificationChannel(CHANNEL,"Monitor de voz em tempo real",NotificationManager.IMPORTANCE_LOW));
   if(!nm.areNotificationsEnabled()||nm.getNotificationChannel(CHANNEL).getImportance()==NotificationManager.IMPORTANCE_NONE)throw new IOException("Notificação desativada");
   startForeground(NOTIFY,notice("Iniciando monitor V23 (Modo VRChat)."),ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE|ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
   if(headphone()==null)throw new IOException("Conecte um fone Bluetooth, com fio ou USB e habilite áudio de mídia");
   if(Build.VERSION.SDK_INT>=33)registerReceiver(screenOff,new IntentFilter(Intent.ACTION_SCREEN_OFF),Context.RECEIVER_NOT_EXPORTED);else registerReceiver(screenOff,new IntentFilter(Intent.ACTION_SCREEN_OFF));
   receiverRegistered=true;captureAllowed=i.getBooleanExtra("captureOutput",true);enabled=true;saveStatus("Última sessão encerrada.");Intent config=new Intent(i);config.putExtra("captureOutput",true);main.post(guard);
   worker=new Thread(()->runAudio(config),"PolyLiveMonitor");worker.start();
  }catch(Exception e){status="Não iniciou: "+e.getMessage();saveStatus(status);captureAllowed=false;GATE.release(this);owns=false;stopSelf();}
  return START_NOT_STICKY;
 }
 private AudioDeviceInfo headphone(){return HeadphoneRoutes.pick(getSystemService(AudioManager.class));}
 private static void requireRoute(AudioTrack t,AudioDeviceInfo d)throws IOException{if(!HeadphoneRoutes.confirmed(t,d)){t.setVolume(0);throw new IOException("Rota de fone perdida; monitor encerrado");}}
 private void requestStop(){stopping=true;AudioTrack t=track;if(t!=null)try{t.setVolume(0);t.pause();t.flush();}catch(Exception ignored){}stopSelf();}
 private void runAudio(Intent cfg){
  AudioRecord r=null;AudioTrack t=null;AudioRouting.OnRoutingChangedListener routingListener=null;String end="Voz desativada. Microfone liberado.";
  final boolean allowCapture=true;
  short[] polyIn=new short[BLOCK],polyOut=new short[BLOCK],robotIn=new short[1920],robotOut=new short[1920];
  try{
   AudioDeviceInfo device=headphone();if(device==null)throw new IOException("Fone desconectado");
   int outMin=AudioTrack.getMinBufferSize(RATE,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT),inMin=AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
   if(outMin<=0||inMin<=0)throw new IOException("Áudio 48 kHz indisponível");
   t=new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_ALL).build()).setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).setBufferSizeInBytes(Math.max(outMin,BLOCK*2)).setTransferMode(AudioTrack.MODE_STREAM).build();
   track=t;if(t.getState()!=AudioTrack.STATE_INITIALIZED||!t.setPreferredDevice(device))throw new IOException("Saída para fone recusada");
   t.setVolume(0);final AudioTrack guarded=t;final AudioDeviceInfo chosenDevice=device;
   routingListener=route->{if(!HeadphoneRoutes.confirmed(guarded,chosenDevice))try{guarded.setVolume(0);}catch(Exception ignored){}};
   t.addOnRoutingChangedListener(routingListener,main);
   t.play();
   long until=SystemClock.elapsedRealtime()+(HeadphoneRoutes.wireless(device.getType())?5000:1800);
   while(!stopping&&!HeadphoneRoutes.confirmed(t,device)&&SystemClock.elapsedRealtime()<until){int n=t.write(polyOut,0,960,AudioTrack.WRITE_NON_BLOCKING);if(n<0)throw new IOException("Saída indisponível");SystemClock.sleep(15);}
   if(stopping)return;requireRoute(t,device);
   r=new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION).setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()).setBufferSizeInBytes(Math.max(inMin,BLOCK*2)).setPrivacySensitive(false).build();
   if(r.getState()!=AudioRecord.STATE_INITIALIZED)throw new IOException("Microfone indisponível");
   if(HeadphoneRoutes.wireless(device.getType())){
    AudioDeviceInfo mic=HeadphoneRoutes.builtInMic(getSystemService(AudioManager.class));
    if(mic!=null)r.setPreferredDevice(mic);
   }
   if(stopping)return;r.startRecording();
   VoiceDSP poly=new VoiceDSP();RobotDSP robot=new RobotDSP();VoiceMix mixer=new VoiceMix(EffectSettings.mix);int lastVoice=-1,lastMode=-1;
   int applied=EffectSettings.poly.pitch,appliedBright=EffectSettings.poly.brightness;EffectSettings.Poly lastPoly=null;
   double refHz=cfg.getDoubleExtra("refHz",0),refBrightness=cfg.getDoubleExtra("refBrightness",0);
   VoiceDSP.Profile ref=new VoiceDSP.Profile(refHz,refBrightness,1);int blocks=0;
   while(!stopping){
    int chosen=voice;short[] in=chosen!=0?robotIn:polyIn,out=chosen!=0?robotOut:polyOut;int frames=in.length;
    int pos=0;long deadline=SystemClock.elapsedRealtime()+1200;
    while(pos<frames&&!stopping){
     requireRoute(t,device);
     int n=r.read(in,pos,frames-pos,AudioRecord.READ_NON_BLOCKING);if(n<0)throw new IOException("Captura interrompida ("+n+")");pos+=n;
     if(n==0){if(SystemClock.elapsedRealtime()>=deadline){Arrays.fill(in,(short)0);break;}SystemClock.sleep(5);}
    }
    if(stopping)break;
    if(chosen!=lastVoice){poly=new VoiceDSP();robot=new RobotDSP(EffectSettings.robot);lastVoice=chosen;lastPoly=null;lastMode=-1;}
    if(chosen!=0){robot.setParams(EffectSettings.robot);robot.setReference(EffectSettings.robotRef);robot.process(in,out);}
    else{
     EffectSettings.Poly q=EffectSettings.poly;
     if(q!=lastPoly){applied=q.pitch;appliedBright=q.brightness;}
     if(q.auto&&refHz>0&&(blocks%5==0||q!=lastPoly)){VoiceDSP.Profile p=VoiceDSP.analyze(in,RATE);if(p.hz>0)applied=VoiceDSP.shift(ref,p,q.pitch);appliedBright=(int)Math.max(-70,Math.min(70,(refBrightness-p.brightness)*100+q.brightness));}
     if(!q.auto||refHz<=0){applied=q.pitch;appliedBright=q.brightness;}lastPoly=q;
     poly.process(in,out,applied,q.metal,q.carrier,q.echo,appliedBright,q.reverse);
    }
    VoiceMix.Config mix=EffectSettings.mix;mixer.process(in,out,mix);
    if(lastMode!=mix.mode){lastMode=mix.mode;report("Fone "+HeadphoneRoutes.label(device)+" • "+mix.name(EffectSettings.name(chosen))+" • VRChat Ativo");}
    if(stopping)break;
    requireRoute(t,device);
    t.setVolume(HeadphoneRoutes.wireless(device.getType())?.18f:.25f);pos=0;deadline=SystemClock.elapsedRealtime()+500;
    while(pos<frames&&!stopping){
     requireRoute(t,device);
     int n=t.write(out,pos,frames-pos,AudioTrack.WRITE_NON_BLOCKING);if(n<0)throw new IOException("Falha de saída");
     pos+=n;if(n==0){if(SystemClock.elapsedRealtime()>=deadline)throw new IOException("Saída congestionada");SystemClock.sleep(5);}
    }
    blocks++;
   }
  }catch(Exception ex){if(!stopping)end="Monitor interrompido: "+ex.getMessage();}
  finally{
   if(t!=null){if(routingListener!=null)try{t.removeOnRoutingChangedListener(routingListener);}catch(Exception ignored){}try{t.setVolume(0);t.pause();t.flush();}catch(Exception ignored){}try{t.release();}catch(Exception ignored){}}
   if(r!=null){try{r.stop();}catch(Exception ignored){}try{r.release();}catch(Exception ignored){}}
   track=null;Arrays.fill(polyIn,(short)0);Arrays.fill(polyOut,(short)0);Arrays.fill(robotIn,(short)0);Arrays.fill(robotOut,(short)0);
   String result=end;main.post(()->{worker=null;owns=false;GATE.release(this);enabled=false;captureAllowed=false;status=result;saveStatus(result);if(!destroyed)stopSelf();});
  }
 }
 @Override public void onDestroy(){
  destroyed=true;stopping=true;AudioTrack t=track;if(t!=null)try{t.setVolume(0);t.pause();t.flush();}catch(Exception ignored){}
  main.removeCallbacks(guard);if(receiverRegistered)try{unregisterReceiver(screenOff);}catch(Exception ignored){}
  if(worker==null&&owns){GATE.release(this);owns=false;enabled=false;captureAllowed=false;saveStatus("Voz ao vivo desativada.");}
  stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();
 }
}
