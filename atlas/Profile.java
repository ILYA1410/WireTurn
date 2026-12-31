package dev.ilya.one;
import java.net.*;
import java.util.*;

final class Profile {
    final Map<String,String> fields=new LinkedHashMap<>();
    final String host;
    final int port,mtu;
    static void check(boolean ok,String message){
        if(!ok) throw new IllegalArgumentException(message);
    }
    static String hex(String s){
        byte[] data=Base64.getDecoder().decode(s);
        check(data.length==32,"Неверный размер ключа");
        StringBuilder b=new StringBuilder();
        for(byte v:data)b.append(String.format(Locale.US,"%02x",v&255));
        return b.toString();
    }
    Profile(String text){
        int section=0;
        for(String raw:text.replace("\ufeff","").split("\n")){
            String s=raw.split("#",2)[0].trim();
            if(s.isEmpty())continue;
            if(s.equalsIgnoreCase("[Interface]")){check(section==0,"Повтор Interface");section++;continue;}
            if(s.equalsIgnoreCase("[Peer]")){check(section==1,"Нужен один Peer");section++;continue;}
            String[] pair=s.split("=",2);
            check(section>0 && pair.length==2,"Нужен файл AmneziaWG .conf");
            String key=pair[0].trim().toLowerCase(Locale.US),value=pair[1].trim();
            check(key.matches(section==1?"address|dns|mtu|privatekey|listenport|jc|jmin|jmax|[sh][1-4]|i[1-5]|headerprotectionkey|contentpaddingaddition|rekeyaftertime|rekeytimeout|rejectaftertime|keepalivetimeout|maxhandshakeattempts|randomtrailers|disablecookies":"publickey|presharedkey|allowedips|endpoint|persistentkeepalive"),"Неподдерживаемое поле профиля");
            check(!value.contains("\r")&&!value.contains("\0"),"Повреждённый профиль");
            if(fields.containsKey(key)){
                check(key.matches("address|dns|allowedips"),"Повтор параметра");
                value=fields.get(key)+","+value;
            }
            fields.put(key,value);
        }
        for(String key:"address privatekey publickey allowedips endpoint".split(" "))check(!fields.getOrDefault(key,"").isEmpty(),"Нет поля "+key);
        for(String key:"privatekey publickey presharedkey headerprotectionkey".split(" "))if(fields.containsKey(key))hex(fields.get(key));
        String ep=fields.get("endpoint");
        int split=ep.lastIndexOf(':');
        check(split>0,"Не указан порт");
        host=ep.substring(0,split).replaceAll("^\\[|\\]$","");
        check(host.matches("[A-Za-z0-9.:-]{1,253}")&&!host.equals("127.0.0.1"),"Нужен исходный профиль сервера");
        port=Integer.parseInt(ep.substring(split+1));
        mtu=Integer.parseInt(fields.getOrDefault("mtu","1280"));
        check(port>0&&port<=65535&&mtu>=576&&mtu<=8192,"Проверьте MTU и порт");
    }
    String[] list(String key){return fields.get(key).split("\\s*,\\s*");}
    String config(String endpoint){
        StringBuilder s=new StringBuilder("private_key="+hex(fields.get("privatekey"))+"\n");
        for(String name:"ListenPort Jc Jmin Jmax S1 S2 S3 S4 H1 H2 H3 H4 I1 I2 I3 I4 I5 HeaderProtectionKey ContentPaddingAddition RekeyAfterTime RekeyTimeout RejectAfterTime KeepaliveTimeout MaxHandshakeAttempts RandomTrailers DisableCookies".split(" ")){
            String val=fields.get(name.toLowerCase(Locale.US));
            if(val==null)continue;
            if(name.equals("HeaderProtectionKey"))val=hex(val);
            if(name.equals("RandomTrailers")||name.equals("DisableCookies"))val=val.matches("(?i)on|1|true|t|yes")?"1":"0";
            s.append(name.replaceAll("([a-z])([A-Z])","$1_$2").toLowerCase(Locale.US)).append('=').append(val).append('\n');
        }
        s.append("replace_peers=true\npublic_key=").append(hex(fields.get("publickey"))).append('\n');
        for(String r:list("allowedips"))s.append("allowed_ip=").append(r).append('\n');
        if(fields.containsKey("presharedkey"))s.append("preshared_key=").append(hex(fields.get("presharedkey"))).append('\n');
        return s.append("endpoint=").append(endpoint).append("\npersistent_keepalive_interval=").append(fields.getOrDefault("persistentkeepalive","25")).append('\n').toString();
    }
}
