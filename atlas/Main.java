package dev.ilya.one;
import android.app.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.net.VpnService;
import android.graphics.drawable.GradientDrawable;
import java.io.*;
import java.util.*;

public class Main extends Activity {
    static final String[] modes={"TLS","WireTurn → TLS","HTTP CONNECT → TLS","AmneziaWG · UDP"};
    final String[] hints={"На VDS нужен мост TCP 39443 и файл доступа.","В разделе транспортов выберите профиль с выходом SOCKS5. Отключите там режим VPN. Укажите порт и данные SOCKS5 в настройках маршрута.","Нужен локальный HTTP-прокси с CONNECT на порт 39443.","Прямое соединение с сервером из файла .conf. Дополнительная настройка сервера не нужна."};
    SharedPreferences db,p;
    String id,pending;
    int mode;
    TextView status,location,route,info,events;
    LinearLayout body;
    final Handler timer=new Handler(Looper.getMainLooper());
    final Runnable tick=new Runnable(){
        public void run(){
            String active=Tunnel.active;
            status.setText((active.isEmpty()?"":getSharedPreferences("loc"+active,0).getString("name","VPN")+"   ·   "+modes[Tunnel.activeMode]+"\n")+Tunnel.state+"\n"+Tunnel.traffic);
            String[] lines=Tunnel.log().split("\n");
            events.setText(String.join("\n",Arrays.copyOfRange(lines,Math.max(0,lines.length-4),lines.length)));
            timer.postDelayed(this,1000);
        }
    };
    int dp(int v){return Math.round(getResources().getDisplayMetrics().density*v);}
    void style(TextView v,int bg,int fg){
        GradientDrawable shape=new GradientDrawable();shape.setCornerRadius(dp(16));shape.setColor(bg);
        v.setBackground(shape);v.setTextColor(fg);v.setPadding(dp(12),dp(14),dp(12),dp(14));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.bottomMargin=dp(8);v.setLayoutParams(params);
    }
    TextView text(String s,int size){
        TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(0xffc7dbea);v.setPadding(0,dp(7),0,dp(10));body.addView(v);return v;
    }
    Button button(String s,View.OnClickListener action){
        Button b=new Button(this);b.setAllCaps(false);b.setText(s);style(b,0xff20384b,0xffeffaff);b.setOnClickListener(action);body.addView(b);return b;
    }
    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    protected void onCreate(Bundle b){
        super.onCreate(b);
        Tunnel.restore(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        db=getSharedPreferences("atlas",0);
        pending=b==null?null:b.getString("pending");
        ScrollView root=new ScrollView(this);root.setBackgroundColor(0xff0c1926);
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(dp(20),dp(40),dp(20),dp(50));root.addView(body);setContentView(root);
        text("Atlas  /  VPN",28).setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        status=text("",15);status.setTextColor(0xff89ebd8);
        location=button("",v->choose());
        text("МАРШРУТ    ·    листайте в стороны",12);
        route=text("",20);route.setGravity(Gravity.CENTER);style(route,0xff284960,0xffedfbff);
        route.setOnTouchListener(new View.OnTouchListener(){
            float x;
            public boolean onTouch(View v,MotionEvent e){
                if(e.getAction()==0)x=e.getX();
                if(e.getAction()==1){mode=(mode+(e.getX()-x>dp(32)?3:1))%4;render();}
                return true;
            }
        });
        info=text("",14);
        style(button("Подключить",v->connect()),0xff87ebd6,0xff09373b);
        button("Отключить",v->{stopService(new Intent(this,Tunnel.class));Tunnel.note("Запрос отключения");});
        button("＋  Импорт локации из .conf",v->pick(1));
        button("Настройки локации и прокси",v->{if(selected())settings();});
        button("Импорт доступа к мосту",v->{if(selected()){pending=id;pick(2);}});
        button("Транспорты и профили WireTurn",v->{
            new AlertDialog.Builder(this).setTitle("Транспорт для AmneziaWG")
                .setMessage("Для работы через мост нужен режим прокси. Выберите профиль и проверьте адрес SOCKS5, порт и авторизацию. Вернитесь сюда кнопкой «Назад».")
                .setPositiveButton("Открыть в режиме прокси",(d,n)->{
                    Tunnel.command(this,"STOP_VPN");
                    Tunnel.note("Запрошен режим прокси WireTurn");
                    startActivity(new Intent().setClassName(this,"com.wireturn.app.ui.activities.MainActivity"));
                }).setNegativeButton("Отмена",null).show();
        });
        button("Остановить транспорт WireTurn",v->{Tunnel.command(this,"STOP_CORE");Tunnel.note("Запрос остановки WireTurn");});
        text("СОБЫТИЯ",12);events=text("",13);
        button("Открыть журнал",v->logs());
        select(db.getString("current",""));
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=0)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},5);
    }
    protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);b.putString("pending",pending);}
    protected void onResume(){super.onResume();timer.post(tick);}
    protected void onPause(){timer.removeCallbacks(tick);super.onPause();}
    boolean selected(){if(!id.isEmpty())return true;toast("Сначала импортируйте .conf");return false;}
    void select(String key){
        id=key;db.edit().putString("current",key).apply();p=getSharedPreferences("loc"+id,0);
        mode=p.getInt("mode",3);render();
    }
    void render(){
        location.setText(p.getString("name","＋  Добавить локацию")+"   ▾");
        route.setText("‹   "+modes[mode]+"   ›");
        info.setText(hints[mode]+(mode==3?"":p.contains("token")?"\nДоступ к мосту сохранён":"\nНужен файл .bridge"));
    }
    Set<String> ids(){return new LinkedHashSet<>(db.getStringSet("ids",Collections.emptySet()));}
    void choose(){
        String[] keys=ids().toArray(new String[0]);
        if(keys.length==0){pick(1);return;}
        String[] names=new String[keys.length];
        for(int i=0;i<keys.length;i++)names[i]=getSharedPreferences("loc"+keys[i],0).getString("name","VPN");
        new AlertDialog.Builder(this).setTitle("Локации").setItems(names,(d,n)->select(keys[n])).setPositiveButton("Добавить",(d,n)->pick(1)).show();
    }
    EditText field(LinearLayout box,String hint,String val){
        EditText e=new EditText(this);e.setSingleLine();e.setHint(hint);e.setText(val);box.addView(e);return e;
    }
    void settings(){
        LinearLayout box=new LinearLayout(this);box.setOrientation(1);box.setPadding(dp(18),0,dp(18),0);
        ScrollView sv=new ScrollView(this);sv.addView(box);
        EditText name=field(box,"Название",p.getString("name",""));
        EditText host=field(box,"Адрес сервера",p.getString("host",""));
        EditText socks=field(box,"Порт SOCKS5",p.getString("port1","2081"));
        EditText user=field(box,"Логин SOCKS5, если нужен",p.getString("user",""));
        EditText pass=field(box,"Пароль SOCKS5",p.getString("pass",""));pass.setInputType(129);
        EditText http=field(box,"Порт HTTP",p.getString("port2","8080"));
        CheckBox auto=new CheckBox(this);auto.setText("Запускать выбранный профиль WireTurn вместе с маршрутом SOCKS5");auto.setChecked(p.getBoolean("auto",true));box.addView(auto);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Локация и прокси").setView(sv).setPositiveButton("Сохранить",null)
            .setNegativeButton("Закрыть",null).setNeutralButton("Удалить",(d,i)->remove()).show();
        dialog.getButton(-1).setOnClickListener(v->{
            try{
                String addr=host.getText().toString().trim(),label=name.getText().toString().trim();
                if(label.isEmpty()||!addr.matches("[A-Za-z0-9.:-]{1,253}"))throw new IllegalArgumentException();
                for(EditText e:new EditText[]{socks,http}){int port=Integer.parseInt(e.getText().toString());if(port<1||port>65535)throw new IllegalArgumentException();}
                p.edit().putString("name",label).putString("host",addr).putString("port1",socks.getText().toString()).putString("port2",http.getText().toString())
                    .putString("user",user.getText().toString()).putString("pass",pass.getText().toString()).putBoolean("auto",auto.isChecked()).apply();
                render();dialog.dismiss();
            }catch(Exception e){toast("Проверьте название, адрес и порты");}
        });
    }
    void remove(){
        new AlertDialog.Builder(this).setMessage("Удалить локальный профиль и его ключи?").setNegativeButton("Отмена",null).setPositiveButton("Удалить",(d,n)->{
            if(id.equals(Tunnel.active))stopService(new Intent(this,Tunnel.class));
            Set<String> keys=ids();keys.remove(id);db.edit().putStringSet("ids",keys).apply();p.edit().clear().apply();select(keys.isEmpty()?"":keys.iterator().next());
        }).show();
    }
    void pick(int code){startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),code);}
    void connect(){
        if(!selected())return;
        if(mode!=3&&!p.contains("token")){toast("Импортируйте .bridge для локации");return;}
        p.edit().putInt("mode",mode).apply();pending=id;
        Tunnel.note("Проверка разрешения Android VPN");
        Intent consent=VpnService.prepare(this);
        if(consent!=null)startActivityForResult(consent,3);else launch();
    }
    void launch(){startForegroundService(new Intent(this,Tunnel.class).putExtra("id",pending));}
    protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(result!=RESULT_OK){Tunnel.note(code==3?"Android VPN не разрешён":"Выбор файла отменён");return;}
        if(code==3){launch();return;}
        try{
            if(code==4){
                try(OutputStream out=getContentResolver().openOutputStream(data.getData(),"wt")){out.write(Tunnel.log().getBytes("UTF-8"));}
                toast("Журнал сохранён");return;
            }
            ByteArrayOutputStream buf=new ByteArrayOutputStream();
            try(InputStream in=getContentResolver().openInputStream(data.getData())){
                byte[] block=new byte[4096];int size;
                while((size=in.read(block))>0){if(buf.size()+size>65536)throw new IOException();buf.write(block,0,size);}
            }
            String value=buf.toString("UTF-8").trim();
            if(code==1){
                Profile profile=new Profile(value);
                String key=UUID.randomUUID().toString();
                getSharedPreferences("loc"+key,0).edit().putString("conf",value).putString("host",profile.host).putString("name","Сервер "+(ids().size()+1)).putBoolean("auto",true).apply();
                Set<String> keys=ids();keys.add(key);db.edit().putStringSet("ids",keys).apply();select(key);
                Tunnel.note("Проверен и добавлен профиль AWG");settings();
            }else if(code==2){
                if(!value.matches("(?i)[a-f0-9]{64}\\s+[a-f0-9]{64}")||!id.equals(pending))throw new IOException();
                String[] parts=value.split("\\s+");
                p.edit().putString("pin",parts[0]).putString("token",parts[1]).apply();Tunnel.note("Импортирован доступ к мосту");render();
            }
        }catch(Exception e){String msg="Ошибка "+(code==1?"профиля .conf":code==2?"файла .bridge":"записи журнала")+" · "+e.getClass().getSimpleName();Tunnel.note(msg);toast(msg);}
    }
    void logs(){
        TextView t=new TextView(this);t.setTextIsSelectable(true);t.setPadding(dp(14),dp(12),dp(14),dp(12));t.setText(Tunnel.log());
        ScrollView s=new ScrollView(this);s.addView(t);
        new AlertDialog.Builder(this).setTitle("Журнал VPN").setView(s).setPositiveButton("Сохранить",(d,n)->startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").putExtra(Intent.EXTRA_TITLE,"Atlas-log.txt"),4))
            .setNegativeButton("Закрыть",null).setNeutralButton("Очистить",(d,n)->Tunnel.clear()).show();
        s.post(()->s.fullScroll(View.FOCUS_DOWN));
    }
}
