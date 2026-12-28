import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** Panel local. Las peticiones HTTP de control nunca ejecutan órdenes del sistema. */
final class Panel {
    static final int DEFAULT_PORT = 8787;
    private static final int MAX_BOTS = 7;
    private long startedAt;
    private final ArrayDeque<String> events = new ArrayDeque<>();
    private final String host;
    private Thread worker;
    private McpeBots.Session game;
    private WebBots web;
    private String mode = "minecraft";
    private String movement = "quieto";
    private String phase = "idle";
    private int total;
    private int selectedChannel;
    private String destination = "";

    private Panel(int port) {
        host = "127.0.0.1:" + port;
    }

    static void open(int port) throws IOException {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Puerto del panel fuera de rango.");
        for (String file : new String[]{"index.html", "panel.css", "panel.js"}) {
            if (!Files.isRegularFile(Path.of("panel", file))) throw new IOException("Falta panel/" + file);
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 8);
        Panel panel = new Panel(port);
        server.createContext("/", panel::handle);
        server.start();
        System.out.println("Abre http://" + panel.host + " en el navegador de este dispositivo.");
        System.out.println("Pulsa Ctrl+C para cerrar el panel y detener las sesiones.");
    }

    private void handle(HttpExchange x) throws IOException {
        try (x) {
            var headers = x.getResponseHeaders();
            headers.set("Cache-Control", "no-store");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
            String origin = x.getRequestHeaders().getFirst("Origin");
            if (!host.equals(x.getRequestHeaders().getFirst("Host"))
                    || (origin != null && !origin.equals("http://" + host))) {
                send(x, 403, "text/plain", "Origen no autorizado.");
                return;
            }
            String path = x.getRequestURI().getPath();
            String method = x.getRequestMethod();
            if (!path.startsWith("/api/")) {
                if (!method.equals("GET")) {
                    send(x, 405, "text/plain", "Método no permitido.");
                    return;
                }
                switch (path) {
                    case "/" -> send(x, 200, "text/html", Files.readString(Path.of("panel/index.html")));
                    case "/panel.css" -> send(x, 200, "text/css", Files.readString(Path.of("panel/panel.css")));
                    case "/panel.js" -> send(x, 200, "text/javascript", Files.readString(Path.of("panel/panel.js")));
                    default -> send(x, 404, "text/plain", "Ruta desconocida.");
                }
                return;
            }
            if (!"1".equals(x.getRequestHeaders().getFirst("X-MCPE-Panel"))) {
                send(x, 403, "text/plain", "Usa el panel local.");
                return;
            }
            try {
                if (method.equals("GET") && path.equals("/api/status")) {
                    send(x, 200, "application/json", status());
                    return;
                }
                if (!method.equals("POST")) {
                    send(x, 405, "text/plain", "Método no permitido.");
                    return;
                }
                byte[] body = x.getRequestBody().readNBytes(4097);
                if (body.length > 4096) throw new IllegalArgumentException("Datos demasiado largos.");
                Map<String,String> form = new HashMap<>();
                for (String pair : new String(body, StandardCharsets.UTF_8).split("&")) {
                    String[] parts = pair.split("=", 2);
                    if (parts.length == 2) form.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
                }
                switch (path) {
                    case "/api/start" -> start(form);
                    case "/api/stop" -> stop();
                    case "/api/movement" -> move(form.getOrDefault("movement", ""));
                    default -> {
                        send(x, 404, "text/plain", "Ruta desconocida.");
                        return;
                    }
                }
                send(x, 200, "application/json", status());
            } catch (IllegalStateException e) {
                send(x, 409, "text/plain", e.getMessage());
            } catch (NumberFormatException e) {
                send(x, 400, "text/plain", "La cantidad debe ser un entero.");
            } catch (IllegalArgumentException e) {
                send(x, 400, "text/plain", e.getMessage());
            }
        }
    }

    private static void send(HttpExchange x, int code, String type, String text) throws IOException {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        x.sendResponseHeaders(code, data.length);
        x.getResponseBody().write(data);
    }

    private synchronized void start(Map<String,String> form) {
        if (worker != null) throw new IllegalStateException("Ya hay una sesión activa.");
        String destination = form.getOrDefault("mode", "");
        String address = form.getOrDefault("target", "").strip();
        int count = Integer.parseInt(form.getOrDefault("count", ""));
        if (count < 1 || count > MAX_BOTS) throw new IllegalArgumentException("Elige de 1 a " + MAX_BOTS + " bots.");
        String selected = form.getOrDefault("movement", "quieto");
        McpeBots.Movement action = McpeBots.Movement.parse(selected);
        int channel = "1".equals(form.get("channel")) ? 1 : 0;
        if (destination.equals("minecraft")) {
            McpeBots.Endpoint endpoint = McpeBots.Endpoint.parse(address,
                    address.equalsIgnoreCase(McpeBots.OASIS.host()) ? McpeBots.OASIS.port() : 19132);
            worker = new Thread(() -> runGame(endpoint, count, action, channel), "minecraft-panel");
            web = null;
        } else if (destination.equals("web")) {
            web = new WebBots(address, count, "1".equals(form.get("monitor")), this::log);
            worker = new Thread(this::runWeb, "web-panel");
        } else {
            throw new IllegalArgumentException("Selecciona Minecraft o Página web.");
        }
        game = null;
        events.clear();
        startedAt = System.nanoTime();
        mode = destination;
        selectedChannel = channel;
        this.destination = web == null ? address : address.split("[?#]", 2)[0];
        total = count;
        movement = selected;
        phase = "running";
        worker.start();
    }

    private void runGame(McpeBots.Endpoint target, int count, McpeBots.Movement action, int channel) {
        boolean success = false;
        try {
            log("Servidor " + target.host() + ":" + target.port() + " · MCPE 0.15.10");
            var address = McpeBots.resolveServer(target.host(), target.port());
            synchronized (this) {
                if (Thread.currentThread().isInterrupted()) return;
                game = new McpeBots.Session(address, count, action, false, channel, this::log);
            }
            game.run();
            long entered = game.joinedCount();
            log("Entraron al mundo " + entered + " de " + count + ".");
            success = entered == count;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            log("No se pudo resolver el servidor. Revisa el dominio y la conexión.");
        } finally {
            finish(success);
        }
    }

    private void runWeb() {
        boolean success = false;
        try {
            success = web.run();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            finish(success);
        }
    }

    private synchronized void finish(boolean success) {
        phase = phase.equals("stopping") ? "stopped" : success ? "done" : "error";
        if (phase.equals("stopped")) log("Sesión detenida.");
        worker = null;
    }

    private synchronized void stop() {
        if (worker != null && !phase.equals("stopping")) {
            phase = "stopping";
            worker.interrupt();
        }
    }

    private synchronized void move(String value) {
        if (game == null || !phase.equals("running")) throw new IllegalStateException("No hay una partida activa.");
        game.changeMovement(McpeBots.Movement.parse(value));
        movement = value;
        log("Movimiento actualizado a " + value + ".");
    }

    private synchronized void log(String message) {
        if (events.size() >= 100) events.removeFirst();
        long elapsed = (System.nanoTime() - startedAt) / 1_000_000_000L;
        String prefix = String.format("+%02d:%02d:%02d  ", elapsed / 3600, elapsed / 60 % 60, elapsed % 60);
        events.addLast(prefix + message.replaceAll("\\p{C}", " "));
    }

    private static String json(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private synchronized String status() {
        int ok = 0, failed = 0;
        if (game != null) {
            McpeBots.Counts counts = game.counts();
            ok = worker == null ? (int) game.joinedCount() : counts.inWorld();
            failed = worker == null ? total - ok : counts.offline();
        } else if (web != null) {
            ok = web.passed();
            failed = web.failed();
        } else if (phase.equals("error")) {
            failed = total;
        }
        boolean monitor = web != null && web.monitoring();
        return "{\"phase\":" + json(phase) + ",\"mode\":" + json(mode) + ",\"movement\":" + json(movement)
                + ",\"destination\":" + json(destination) + ",\"channel\":" + selectedChannel
                + ",\"monitor\":" + monitor + ",\"wait\":" + (monitor ? web.waitSeconds() : 0)
                + ",\"total\":" + (monitor ? ok + failed : total) + ",\"ok\":" + ok + ",\"failed\":" + failed
                + ",\"events\":[" + events.stream().map(Panel::json).collect(Collectors.joining(",")) + "]}";
    }
}
