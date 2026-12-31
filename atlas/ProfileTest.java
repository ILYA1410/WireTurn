package dev.ilya.one;
import java.util.Base64;
public class ProfileTest {
    public static void main(String[] args){
        String key=Base64.getEncoder().encodeToString(new byte[32]);
        String body="[Interface]\r\nPrivateKey = "+key+"\nAddress=10.2.0.2/32, fd00::2/128\nDNS=10.2.0.1\nJc=4\nS4=31\nH1=1-5\nI1=<b 0x01>\nHeaderProtectionKey="+key+"\n[Peer]\nPublicKey="+key+"\nPresharedKey="+key+"\nAllowedIPs=0.0.0.0/0, ::/0\nEndpoint=nl.example:45678\n";
        Profile p=new Profile(body);
        String s=p.config("127.0.0.1:41951");
        assert p.host.equals("nl.example")&&p.port==45678&&p.list("address").length==2;
        assert !s.contains("nl.example")&&s.contains("s4=31\n")&&s.contains("h1=1-5\n")&&s.contains("allowed_ip=::/0\n")&&s.contains("header_protection_key=")&&s.contains("endpoint=127.0.0.1:41951");
        assert new Profile(body.replace("nl.example","[2001:db8::2]")).host.equals("2001:db8::2");
        for(String bad:new String[]{"vpn://invalid",body+"[Peer]",body.replace("45678","70000"),body.replace("nl.example","127.0.0.1"),body.replace(key,"bad")}) {
            try {new Profile(bad);throw new AssertionError();}catch(IllegalArgumentException ok){}
        }
        System.out.println("Profile tests passed");
    }
}
