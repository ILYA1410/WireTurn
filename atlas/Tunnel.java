package dev.ilya.one;
import android.app.*;
import android.content.*;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.amnezia.awg.GoBackend;

public class Tunnel extends VpnService {
    static volatile String active="";
    static volatile int activeMode=3;
    static final AtomicLong tx=new AtomicLong(),rx=new AtomicLong();
    static final ArrayDeque<String> history=new ArrayDeque<>();
    private static SharedPreferences savedLog;
    static synchronized void restore(Context context){
        if(savedLog!=null)return;
        savedLog=context.getSharedPreferences("atlas_events",0);
        String previous=savedLog.getString("log","");
        if(!previous.isEmpty())Collections.addAll(history,previous.split("\n"));
        note("Запуск Atlas · Android "+android.os.Build.VERSION.SDK_INT);
    }
    static volatile String state="Отключено";
    static volatile String traffic="";
    static synchronized void note(String msg){
        while(history.size()>=250)history.removeFirst();
        history.addLast(new java.text.SimpleDateFormat("HH:mm:ss",Locale.US).format(new Date())+"  "+msg);
        if(savedLog!=null)savedLog.edit().putString("log",log()).apply();
    }
    static synchronized String log(){return String.join("\n",history);}
    static synchronized void clear(){history.clear();if(savedLog!=null)savedLog.edit().clear().apply();}
    static final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();
    Relay.Session relay;
    int handle=-1;
    ScheduledFuture<?> watch;
    long last,started;
    volatile int generation;
    boolean managed;
    static void command(Context ctx,String action){
        ctx.sendBroadcast(new Intent(ctx.getPackageName()+"."+action).setClassName(ctx,"com.wireturn.app.NotificationActionReceiver"));
    }
    public int onStartCommand(Intent intent,int flags,int id){
        restore(this);
        if(intent==null||"STOP".equals(intent.getAction())){stopSelf();return START_NOT_STICKY;}
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("one","VPN",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,Main.class),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop=PendingIntent.getService(this,0,new Intent(this,Tunnel.class).setAction("STOP"),PendingIntent.FLAG_IMMUTABLE);
        startForeground(42,new Notification.Builder(this,"one").setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Atlas · AmneziaWG").setContentText("Открыть состояние VPN").setContentIntent(open)
            .setOngoing(true).addAction(0,"Отключить",stop).build());
        final int gen=++generation;
        worker.execute(()->{
            shutdown();
            if(gen!=generation)return;
            active=intent.getStringExtra("id");
            try{connect(getSharedPreferences("loc"+active,0),gen);}
            catch(Exception|LinkageError e){
                String error="Сбой на этапе «"+state+"» · "+e.getClass().getSimpleName();
                note(error);
                shutdown();
                state=error;
                stopSelfResult(id);
            }
        });
        return START_NOT_STICKY;
    }
    void stage(String s){state=s;note(s);}
    void connect(SharedPreferences prefs,int gen)throws Exception{
        stage("Чтение профиля");
        Profile p=new Profile(prefs.getString("conf",""));
        int mode=prefs.getInt("mode",3);
        activeMode=mode;
        note("Маршрут · "+Main.modes[mode]);
        String endpoint="127.0.0.1:41951";
        if(mode==3){
            stage("Определение адреса сервера");
            String ip=InetAddress.getByName(prefs.getString("host",p.host)).getHostAddress();
            endpoint=(ip.contains(":")?"["+ip+"]":ip)+":"+p.port;
        }else{
            if(mode==1&&prefs.getBoolean("auto",false)){
                stage("Запрос запуска профиля WireTurn");
                managed=true;
                command(this,"START_CORE");
            }
            stage("Запуск локального моста");
            relay=new Relay.Session(prefs);
            relay.start();
        }
        stage("Загрузка AmneziaWG");
        GoBackend.awgVersion();
        stage("Адреса и маршруты VPN");
        Builder b=new Builder().setSession("Atlas").setMtu(p.mtu).setBlocking(true);
        b.addDisallowedApplication(getPackageName());
        for(String key:new String[]{"address","allowedips"})for(String item:p.list(key)){
            String[] parts=item.split("/");
            if(!parts[0].matches("[0-9a-fA-F:.]+"))throw new IllegalArgumentException();
            InetAddress ip=InetAddress.getByName(parts[0]);
            int mask=parts.length==2?Integer.parseInt(parts[1]):ip.getAddress().length*8;
            if(key.equals("address"))b.addAddress(ip,mask);else b.addRoute(ip,mask);
        }
        if(p.fields.containsKey("dns"))for(String dns:p.list("dns")){
            if(dns.matches("[0-9A-Fa-f:.]+")&&(dns.contains(".")||dns.contains(":")))b.addDnsServer(dns);
            else b.addSearchDomain(dns);
        }
        if(android.os.Build.VERSION.SDK_INT>=29)b.setMetered(false);
        String settings=p.config(endpoint);
        if(gen!=generation)return;
        stage("Создание интерфейса Android VPN");
        try(ParcelFileDescriptor tun=b.establish()){
            if(tun==null)throw new SecurityException();
            stage("Запуск ядра AmneziaWG");
            handle=GoBackend.awgTurnOn("atlas",tun.detachFd(),settings);
            if(handle<0)throw new IllegalStateException();
        }
        stage("Ожидание рукопожатия");
        last=0;started=System.currentTimeMillis()/1000;
        watch=worker.scheduleWithFixedDelay(()->{
            if(gen!=generation)return;
            try{
                String data=GoBackend.awgGetConfig(handle);
                long stamp=0,up=0,down=0;
                for(String s:data.split("\n")){
                    if(s.startsWith("last_handshake_time_sec="))stamp=Long.parseLong(s.split("=")[1]);
                    if(s.startsWith("tx_bytes="))up=Long.parseLong(s.substring(9));
                    if(s.startsWith("rx_bytes="))down=Long.parseLong(s.substring(9));
                }
                long now=System.currentTimeMillis()/1000;
                if(stamp>last){last=stamp;stage("Рукопожатие AmneziaWG подтверждено");}
                if(last==0&&now-started>=25&&!state.startsWith("Нет"))stage("Нет ответа AmneziaWG за 25 с");
                if(last>0&&now-last>180&&!state.startsWith("Давно"))stage("Давно нет нового рукопожатия");
                traffic="↑ "+up+" Б     ↓ "+down+" Б"+(last>0?"     · "+(now-last)+" с":"");
            }catch(Exception e){note("Ошибка чтения статистики AWG");}
        },1,3,TimeUnit.SECONDS);
    }
    void shutdown(){
        if(watch!=null){watch.cancel(false);watch=null;}
        if(handle>=0){GoBackend.awgTurnOff(handle);handle=-1;note("Интерфейс закрыт");}
        if(relay!=null){relay.close();relay=null;note("Мост остановлен");}
        if(managed){command(this,"STOP_CORE");managed=false;note("Запрошена остановка транспорта");}
        active="";traffic="";tx.set(0);rx.set(0);
    }
    public void onRevoke(){note("Android отозвал разрешение VPN");stopSelf();}
    public void onDestroy(){
        generation++;
        worker.execute(()->{shutdown();if(!state.startsWith("Сбой"))stage("Отключено");});
        super.onDestroy();
    }
}
