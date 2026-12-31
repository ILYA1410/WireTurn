package dev.ilya.one;
import android.content.SharedPreferences;
import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.*;
import javax.net.ssl.*;
import static dev.ilya.one.Tunnel.*;
class Relay {
    static byte[] hex(String s) {
        byte[] bytes = new byte[s.length()/2];
        for (int i=0; i<bytes.length; i++) bytes[i] = (byte) Integer.parseInt(s.substring(i*2, i*2+2), 16);
        return bytes;
    }

    static final class Session extends Thread {
        final String address,user,pass;
        final int mode, proxyPort;
        final byte[] pin, token;
        volatile boolean stopped;
        volatile DatagramSocket local, upstream;
        volatile Socket stream;
        volatile SocketAddress client;

        Session(SharedPreferences p) {
            user=p.getString("user","");pass=p.getString("pass","");
            address = p.getString("host", "");
            mode = p.getInt("mode", 0);
            proxyPort = Integer.parseInt(p.getString("port" + mode, "2081"));
            pin = hex(p.getString("pin", ""));
            token = hex(p.getString("token", ""));
        }

        void close() {
            stopped = true;
            interrupt();
            disconnect();
        }

        void disconnect() {
            if (local != null) local.close();
            if (upstream != null) upstream.close();
            try { if (stream != null) stream.close(); } catch (IOException ignored) {}
        }

        void update(String text) {
            if (!stopped) note("Мост · "+text);
        }

        @Override public void run() {
            while (!stopped) {
                try {
                    update("подключение…");
                    client = null;
                    local = new DatagramSocket(new InetSocketAddress("127.0.0.1", 41951));
                    if (stopped) return;
                    tunnel();
                } catch (Exception e) {
                    update("повтор через 4 с · " + e.getClass().getSimpleName());
                } finally {
                    disconnect();
                }
                try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
            }
        }

        void sendBack(byte[] data, int size) throws IOException {
            SocketAddress destination = client;
            if (destination == null) return;
            local.send(new DatagramPacket(data, size, destination));
            if(rx.incrementAndGet()==1) update("есть ответ от VDS");
        }

        void proxy(Socket socket) throws IOException {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            if (mode == 1) {
                boolean auth=!user.isEmpty();
                out.write(new byte[]{5,1,(byte)(auth?2:0)});
                if(in.readUnsignedShort()!=(auth?0x0502:0x0500)){update("проверьте метод авторизации SOCKS5");throw new IOException();}
                if(auth){
                    byte[] u=user.getBytes("UTF-8"),pw=pass.getBytes("UTF-8");
                    if(u.length>255||pw.length>255)throw new IOException();
                    out.writeByte(1);out.writeByte(u.length);out.write(u);out.writeByte(pw.length);out.write(pw);
                    if(in.readUnsignedShort()!=0x0100){update("авторизация SOCKS5 отклонена");throw new IOException();}
                }
                byte[] domain = address.getBytes("US-ASCII");
                out.write(new byte[]{5,1,0,3,(byte) domain.length});
                out.write(domain);
                out.writeShort(39443);
                if (in.readUnsignedShort() != 0x0500) throw new IOException("SOCKS5 отклонил CONNECT");
                in.readUnsignedByte();
                int type = in.readUnsignedByte();
                int len = type == 1 ? 4 : type == 4 ? 16 : type == 3 ? in.readUnsignedByte() : -1;
                if (len < 0) throw new IOException("Ошибка ответа SOCKS5");
                in.readFully(new byte[len+2]);
            } else {
                String target = address + ":39443";
                out.writeBytes("CONNECT " + target + " HTTP/1.1\r\nHost: " + target + "\r\n\r\n");
                StringBuilder header = new StringBuilder();
                while (header.length() < 8192) {
                    header.append((char) in.readUnsignedByte());
                    if (header.length() >= 4 && header.substring(header.length()-4).equals("\r\n\r\n")) break;
                }
                if (!header.toString().matches("(?s)HTTP/1\\.[01] 200[ \\r].*\\r\\n\\r\\n"))
                    throw new IOException("HTTP CONNECT отклонён");
            }
        }

        SSLSocket connect() throws Exception {
            Socket raw = new Socket(Proxy.NO_PROXY);
            stream = raw;
            if (stopped) throw new IOException();
            update(mode==0?"TCP к VDS":"локальный прокси");
            raw.connect(mode == 0 ? new InetSocketAddress(address, 39443) :
                new InetSocketAddress("127.0.0.1", proxyPort), 12000);
            raw.setSoTimeout(20000);
            raw.setTcpNoDelay(true);
            if (mode != 0) {update(mode==1?"SOCKS5 CONNECT":"HTTP CONNECT");proxy(raw);}
            update("TLS и проверка сертификата");
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{new X509TrustManager() {
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException {
                    throw new CertificateException();
                }
                public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException {
                    try {
                        if (c == null || c.length == 0 || !MessageDigest.isEqual(pin,
                                MessageDigest.getInstance("SHA-256").digest(c[0].getEncoded())))
                            throw new CertificateException("Сертификат моста не совпал");
                        c[0].checkValidity();
                    } catch (NoSuchAlgorithmException e) { throw new CertificateException(e); }
                }
            }}, null);
            SSLSocket tls = (SSLSocket) context.getSocketFactory().createSocket(raw, address, 39443, true);
            tls.startHandshake();
            update("авторизация");
            tls.getOutputStream().write(token);
            if (new DataInputStream(tls.getInputStream()).readUnsignedShort() != 0x4f4b)
                throw new IOException("Нет доступа");
            tls.setSoTimeout(0);
            return tls;
        }

        void tunnel() throws Exception {
            DatagramSocket listener = local;
            try (SSLSocket tls = connect()) {
                DataInputStream in = new DataInputStream(tls.getInputStream());
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(tls.getOutputStream()));
                listener.setSoTimeout(15000);
                Thread down = new Thread(() -> {
                    byte[] bytes = new byte[8192];
                    try {
                        while (!stopped) {
                            int size = in.readUnsignedShort();
                            if (size > bytes.length) throw new IOException();
                            in.readFully(bytes, 0, size);
                            if (size > 0) sendBack(bytes, size);
                        }
                    } catch (IOException ignored) { listener.close(); }
                });
                down.start();
                update("готов к передаче");
                byte[] data = new byte[8192];
                try {
                    while (!stopped) {
                        DatagramPacket packet = new DatagramPacket(data, data.length);
                        try {
                            listener.receive(packet);
                            client = packet.getSocketAddress();
                            out.writeShort(packet.getLength());
                            out.write(data, 0, packet.getLength());
                            tx.incrementAndGet();
                        } catch (SocketTimeoutException idle) { out.writeShort(0); }
                        out.flush();
                    }
                } finally {
                    stream.close();
                    down.join(1000);
                }
            }
        }
    }
}
