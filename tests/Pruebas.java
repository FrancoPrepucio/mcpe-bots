import com.sun.net.httpserver.HttpServer;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import raknetlib.RakNet;
import raknetlib.client.RakNetClient;

public final class Pruebas {
    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }

    private static void handshake(Integer cookie) throws Exception {
        try (DatagramSocket server = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            server.setSoTimeout(3000);
            RakNetClient client = new RakNetClient((InetSocketAddress) server.getLocalSocketAddress());
            client.setProtocolVersion(6);
            Thread worker = client.start();
            try {
                DatagramPacket first = new DatagramPacket(new byte[2048], 2048);
                server.receive(first);
                check(first.getData()[0] == 5 && first.getData()[17] == 6, "Primera solicitud RakNet");
                ByteBuffer response = ByteBuffer.allocate(32);
                response.put((byte) 6).put(RakNet.MAGIC).putLong(17).put((byte) (cookie == null ? 0 : 1));
                if (cookie != null) response.putInt(cookie);
                response.putShort((short) 1200);
                server.send(new DatagramPacket(response.array(), response.position(), first.getSocketAddress()));
                for (int i = 0; i < 2; i++) {
                    DatagramPacket packet = new DatagramPacket(new byte[2048], 2048);
                    server.receive(packet);
                    ByteBuffer data = ByteBuffer.wrap(packet.getData(), 0, packet.getLength());
                    check(data.get() == 7 && RakNet.magicAt(packet.getData(), 1), "Segunda solicitud RakNet");
                    data.position(17);
                    if (cookie != null) check(data.getInt() == cookie && data.get() == 0, "Cookie de la sesión");
                    check(data.get() == 4 && data.getInt() == ~0x7f000001, "IPv4");
                    check(Short.toUnsignedInt(data.getShort()) == server.getLocalPort(), "Puerto");
                    check(data.getShort() == 1200 && data.getLong() == client.getGuid() && !data.hasRemaining(), "MTU y GUID");
                }
            } finally {
                client.disconnect();
                worker.join(3000);
                check(!worker.isAlive(), "Cierre de RakNet");
            }
        }
    }

    private static void http() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger rejected = new AtomicInteger();
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (path.equals("/inicio") || path.equals("/ciclo")) {
                    exchange.getResponseHeaders().set("Location", path.equals("/inicio") ? "/ok" : "/ciclo");
                    exchange.sendResponseHeaders(302, -1);
                } else if (path.equals("/limite")) {
                    rejected.incrementAndGet();
                    exchange.sendResponseHeaders(429, -1);
                } else if (path.equals("/pausa")) {
                    exchange.getResponseHeaders().set("Retry-After", "1200");
                    exchange.sendResponseHeaders(503, -1);
                } else if (path.equals("/ok")) {
                    byte[] page = "<html><head><title>Día &amp; noche</title></head></html>".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                    exchange.sendResponseHeaders(200, page.length);
                    exchange.getResponseBody().write(page);
                } else {
                    exchange.sendResponseHeaders(404, -1);
                }
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            List<String> messages = new ArrayList<>();
            check(new WebBots(url + "/inicio", 1, messages::add).run(), "HTTP 200 tras redirección");
            check(messages.stream().anyMatch(v -> v.contains("Día & noche") && v.contains("redirecciones 1")), "Lectura del título");
            check(!new WebBots(url + "/ciclo", 1, messages::add).run(), "Bucle de redirecciones");
            check(!new WebBots(url + "/error", 1, messages::add).run(), "HTTP 404");
            check(!new WebBots(url + "/limite", 7, messages::add).run() && rejected.get() == 1, "Detener con HTTP 429");
            for (String invalid : List.of("file:///tmp/test", "https://user:pass@example.com", "http://", "http://x:70000")) {
                try {
                    WebBots.parse(invalid);
                    throw new AssertionError("Se aceptó una URL inválida.");
                } catch (IllegalArgumentException expected) { }
            }
            CountDownLatch pause = new CountDownLatch(1);
            WebBots monitor = new WebBots(url + "/pausa", 1, true, line -> {
                if (line.contains("20 min")) pause.countDown();
            });
            Thread thread = new Thread(() -> {
                try {
                    monitor.run();
                } catch (InterruptedException expected) {
                    Thread.currentThread().interrupt();
                }
            });
            thread.start();
            try {
                check(pause.await(6, TimeUnit.SECONDS), "Espera indicada por HTTP 503");
            } finally {
                thread.interrupt();
                thread.join(2000);
            }
            check(!thread.isAlive(), "Detener seguimiento");
        } finally {
            server.stop(0);
        }
    }

    public static void main(String[] args) throws Exception {
        handshake(null);
        handshake(0);
        handshake(0xfa123456);
        System.out.println("OK · RakNet con y sin cookie, reenvío y cierre.");
        http();
        System.out.println("OK · HTTP, título, redirecciones, errores y seguimiento.");
    }
}
