import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.DataFormatException;

import raknetlib.BinaryStream;
import raknetlib.batch.GameBatch;
import raknetlib.batch.ZlibCompressor;
import raknetlib.client.RakNetClient;

public final class McpeBots {
    private static final int LEGACY_RAKNET_PROTOCOL = 6;
    private static final int GAME_PROTOCOL = 84;
    private static final int GAME_MARKER = 0xfe;
    private static final int LOGIN = 0x01;
    private static final int PLAY_STATUS = 0x02;
    private static final int ENCRYPTION_HANDSHAKE = 0x03;
    private static final int DISCONNECT = 0x05;
    private static final int START_GAME = 0x09;
    private static final int MOVE_PLAYER = 0x10;
    private static final long MOVEMENT_INTERVAL_MS = 200;
    private static final float PLAYER_EYE_HEIGHT = 1.62f;
    private static final float WALK_RADIUS = 1.5f;
    private static final float WALK_STEP = 0.2f;
    private static final int REQUEST_CHUNK_RADIUS = 0x3d;
    private static final int STATUS_SPAWN = 3;
    private static final int CHUNK_RADIUS = 4;
    private static final int DEFAULT_PORT = 19132;
    static final Endpoint OASIS = new Endpoint("OasisMC.ddns.net", 19134);
    private static final int DEFAULT_COUNT = 2;
    private static final Base64.Encoder JWT_BASE64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Encoder BASE64 = Base64.getEncoder();

    public static void main(String[] args) {
        try {
            if (args.length == 0) {
                new Menu().run();
                return;
            }
            if (args[0].equals("--panel")) {
                if (args.length > 2) throw new IllegalArgumentException("Uso: sh iniciar.sh --panel [PUERTO]");
                Panel.open(args.length == 2 ? Integer.parseInt(args[1]) : Panel.DEFAULT_PORT);
                return;
            }
            if (args[0].equals("--vigilar")) {
                if (args.length != 2) throw new IllegalArgumentException("Uso: sh iniciar.sh --vigilar URL");
                if (!new WebBots(args[1], 1, true, System.out::println).run()) System.exit(1);
                return;
            }
            if (args[0].equals("--web")) {
                if (args.length < 2 || args.length > 3) {
                    throw new IllegalArgumentException("Uso: sh iniciar.sh --web URL [VISITAS]");
                }
                int visits = args.length == 3 ? Integer.parseInt(args[2]) : 1;
                if (!new WebBots(args[1], visits, System.out::println).run()) System.exit(1);
                return;
            }
            int gameChannel = args[0].equals("--separado") ? 1 : 0;
            if (gameChannel != 0) {
                args = java.util.Arrays.copyOfRange(args, 1, args.length);
                if (args.length == 0) throw new IllegalArgumentException("Indica el servidor después de --separado.");
            }
            boolean test = args[0].equals("--prueba");
            if (test && args.length > 2) {
                throw new IllegalArgumentException("Uso: sh iniciar.sh --prueba [SERVIDOR:PUERTO]");
            }
            int next = test ? 1 : 0;
            Endpoint target = OASIS;
            if (next < args.length) {
                String address = args[next++];
                int port = address.equalsIgnoreCase(OASIS.host) ? OASIS.port : DEFAULT_PORT;
                if (!address.contains(":") && next < args.length) {
                    port = Integer.parseInt(args[next++]);
                }
                target = Endpoint.parse(address, port);
            }
            int count = next < args.length ? Integer.parseInt(args[next++]) : (test ? 1 : DEFAULT_COUNT);
            Movement movement = next < args.length ? Movement.parse(args[next++]) : (test ? Movement.IDLE : Movement.WALK);
            if (next < args.length || count < 1) {
                throw new IllegalArgumentException("Uso: sh iniciar.sh SERVIDOR:PUERTO [CANTIDAD] [MODO]");
            }
            Session session = new Session(resolveServer(target.host, target.port), count, movement, test, gameChannel, System.out::println);
            System.out.printf("Servidor %s:%d  ·  %s  ·  %s%n",
                    target.host, target.port, botQuantity(count), movement.label);
            if (test) {
                System.out.println("Prueba de entrada. El bot saldrá 5 segundos después de aparecer.");
                String motd = RakNetClient.ping(session.server, 2000);
                System.out.println(motd == null ? "Sin respuesta al ping UDP. Intentando entrar igualmente."
                        : "Respuesta de MCPE: " + motd.replaceAll("\\p{C}", " "));
            } else {
                System.out.println("Pulsa Ctrl+C para cerrar la sesión.");
            }
            session.run();
            if (session.joinedCount() == 0) {
                throw new IllegalStateException("Ningún bot llegó a entrar al mundo.");
            }
        } catch (NumberFormatException e) {
            System.err.println("El puerto y la cantidad deben ser números enteros.");
            System.exit(2);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(2);
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    private static String botQuantity(int count) {
        return count + (count == 1 ? " bot" : " bots");
    }

    record Endpoint(String host, int port) {
        Endpoint {
            if (!host.matches("[\\p{L}\\p{N}._-]+") || port < 1 || port > 65535) {
                throw new IllegalArgumentException("Usa un dominio o IPv4 y un puerto entre 1 y 65535.");
            }
        }

        static Endpoint parse(String value, int fallbackPort) {
            int colon = value.indexOf(':');
            if (colon < 0) return new Endpoint(value, fallbackPort);
            try {
                return new Endpoint(value.substring(0, colon), Integer.parseInt(value.substring(colon + 1)));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Escribe el servidor como dominio:puerto o IPv4:puerto.");
            }
        }
    }

    static InetSocketAddress resolveServer(String hostname, int port) throws IOException {
        for (InetAddress ip : InetAddress.getAllByName(hostname)) {
            if (ip instanceof Inet4Address) {
                return new InetSocketAddress(ip, port);
            }
        }
        throw new IOException("El servidor necesita una dirección IPv4.");
    }

    enum Movement {
        WALK("caminar", "Caminar"),
        LOOK("girar", "Girar"),
        IDLE("quieto", "Quieto");

        private final String argument;
        private final String label;

        Movement(String argument, String label) {
            this.argument = argument;
            this.label = label;
        }

        static Movement parse(String value) {
            for (Movement movement : values()) {
                if (movement.argument.equalsIgnoreCase(value)) {
                    return movement;
                }
            }
            throw new IllegalArgumentException("Elige un modo: caminar, girar o quieto.");
        }
    }

    record Counts(int inWorld, int connecting, int pending, int offline) {}

    static final class Session {
        private final InetSocketAddress server;
        private final int count;
        private final boolean test;
        private final Consumer<String> log;
        private final int gameChannel;
        private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        private final CopyOnWriteArrayList<Bot> bots = new CopyOnWriteArrayList<>();
        private volatile Movement movement;
        private volatile int startFailures;

        Session(InetSocketAddress server, int count, Movement movement, boolean test,
                int gameChannel, Consumer<String> log) {
            this.log = log;
            this.gameChannel = gameChannel;
            this.server = server;
            this.count = count;
            this.test = test;
            this.movement = movement;
        }

        void changeMovement(Movement mode) {
            movement = mode;
        }

        void run() throws InterruptedException {
            Thread cleanup = new Thread(this::disconnectBots, "desconectar-bots");
            Runtime.getRuntime().addShutdownHook(cleanup);
            try {
                scheduler.scheduleWithFixedDelay(() -> {
                    if (movement != Movement.IDLE) {
                        for (Bot bot : bots) {
                            bot.queueMovement();
                        }
                    }
                }, MOVEMENT_INTERVAL_MS, MOVEMENT_INTERVAL_MS, TimeUnit.MILLISECONDS);

                for (int index = 0; index < count && !Thread.currentThread().isInterrupted(); index++) {
                    String name = "Bot" + (index + 1);
                    try {
                        Bot bot = new Bot(this, name, index);
                        bot.start();
                        bots.add(bot);
                        scheduler.schedule(bot::checkSpawn, 35, TimeUnit.SECONDS);
                    } catch (GeneralSecurityException | SocketException e) {
                        startFailures++;
                        log.accept("[" + name + "] No se pudo iniciar. " + e.getMessage());
                    }
                    if (index + 1 < count) {
                        Thread.sleep(1000);
                    }
                }
                for (Bot bot : bots) {
                    bot.thread.join();
                }
            } finally {
                scheduler.shutdownNow();
                disconnectBots();
                try {
                    Runtime.getRuntime().removeShutdownHook(cleanup);
                } catch (IllegalStateException ignored) {
                    // El cierre de Java ya empezó.
                }
            }
        }

        private void disconnectBots() {
            var activeBots = bots.toArray(Bot[]::new);
            for (Bot bot : activeBots) {
                bot.client.disconnect();
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            for (Bot bot : activeBots) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                try {
                    TimeUnit.NANOSECONDS.timedJoin(bot.thread, remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        long joinedCount() {
            return bots.stream().filter(bot -> bot.spawned).count();
        }

        Counts counts() {
            int connecting = 0;
            int inWorld = 0;
            int offline = startFailures;
            for (Bot bot : bots) {
                if (!bot.thread.isAlive() || bot.closing) {
                    offline++;
                } else if (bot.spawned) {
                    inWorld++;
                } else {
                    connecting++;
                }
            }
            int pending = Math.max(0, count - connecting - inWorld - offline);
            return new Counts(inWorld, connecting, pending, offline);
        }

        void printStatus() {
            Counts status = counts();
            System.out.printf("En mundo %d  ·  Conectando %d  ·  Pendientes %d  ·  Cerrados %d  ·  %s%n",
                    status.inWorld, status.connecting, status.pending, status.offline, movement.label);
        }
    }

    private static final class Menu {
        private final BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        private final boolean color = System.console() != null && System.getenv("NO_COLOR") == null
                && System.getenv("TERM") != null && !"dumb".equals(System.getenv("TERM"));
        private String host = OASIS.host;
        private int port = OASIS.port;
        private int count = DEFAULT_COUNT;
        private int gameChannel;
        private String webTarget = "";
        private Movement movement = Movement.WALK;

        void run() throws IOException, InterruptedException {
            while (true) {
                heading("MCPE BOTS", "Destino de los bots");
                option("1", "Minecraft", "MCPE 0.15.10");
                option("2", "Página web", "HTTP / HTTPS");
                option("3", "Iniciar panel web local", "");
                option("0", "Salir", "");
                String choice = read("Opción");
                if (choice == null || choice.equals("0")) return;
                try {
                    switch (choice) {
                        case "1" -> minecraft();
                        case "2" -> website();
                        case "3" -> {
                            Panel.open(Panel.DEFAULT_PORT);
                            return;
                        }
                        default -> error("Elige una opción del menú.");
                    }
                } catch (IllegalArgumentException | IOException e) {
                    error(e.getMessage());
                }
            }
        }

        private void website() throws IOException, InterruptedException {
            heading("PÁGINA WEB", "Una visita por bot, en orden");
            String url = read(webTarget.isEmpty() ? "URL con http:// o https://"
                    : "Nueva URL o Enter para repetir " + WebBots.parse(webTarget).getHost());
            if (url == null) return;
            if (url.isEmpty()) url = webTarget;
            if (url.isEmpty()) return;
            webTarget = WebBots.parse(url).toString();
            String amount = read("Visitas 1–" + WebBots.MAX_VISITS + " [1] o V para seguimiento");
            if (amount == null) return;
            if (amount.equalsIgnoreCase("v")) {
                System.out.println("Ctrl+C para detener el seguimiento.");
                new WebBots(url, 1, true, System.out::println).run();
                return;
            }
            int visits;
            try {
                visits = amount.isEmpty() ? 1 : Integer.parseInt(amount);
            } catch (NumberFormatException e) {
                error("Escribe una cantidad entera.");
                return;
            }
            new WebBots(url, visits, System.out::println).run();
        }

        private void minecraft() throws IOException, InterruptedException {
            while (true) {
                heading("MINECRAFT", "MCPE 0.15.10 · Protocolo 84");
                option("1", "Servidor", host);
                option("2", "Puerto UDP", Integer.toString(port));
                option("3", "Cantidad", Integer.toString(count));
                option("5", "Movimiento", movement.label);
                option("6", "Canal", gameChannel == 0 ? "Normal" : "Separado");
                System.out.println();
                option("4", paint("1;32", "Iniciar sesión"), "");
                option("0", "Volver", "");
                String choice = read("Opción");
                if (choice == null || choice.equals("0")) {
                    return;
                }
                switch (choice) {
                    case "1" -> editHost();
                    case "2" -> port = editNumber("Puerto UDP", port, 65535);
                    case "3" -> count = editNumber("Cantidad de bots", count, Integer.MAX_VALUE);
                    case "4" -> startSession();
                    case "5" -> movement = chooseMovement(movement);
                    case "6" -> gameChannel = 1 - gameChannel;
                    default -> error("Elige una opción del menú.");
                }
            }
        }

        private void heading(String title, String subtitle) {
            System.out.printf("%n  %s%n  %s%n  %s%n%n", paint("1;36", "◆  " + title),
                    subtitle, paint("36", "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"));
        }

        private void option(String key, String label, String value) {
            if (value.isEmpty()) {
                System.out.printf("  %s  %s%n", paint("36", key), label);
            } else {
                System.out.printf("  %s  %-12s%s%n", paint("36", key), label, value);
            }
        }

        private Movement chooseMovement(Movement current) throws IOException {
            System.out.println();
            option("1", "Caminar", "Vaivén corto");
            option("2", "Girar", "Giro en el sitio");
            option("3", "Quieto", "Pausa");
            String choice = read("Movimiento [" + current.label + "]");
            if (choice == null || choice.isEmpty()) {
                return current;
            }
            return switch (choice) {
                case "1" -> Movement.WALK;
                case "2" -> Movement.LOOK;
                case "3" -> Movement.IDLE;
                default -> {
                    error("Elige 1, 2 o 3.");
                    yield current;
                }
            };
        }

        private void editHost() throws IOException {
            String value = read("Servidor [" + host + ":" + port + "] ");
            if (value == null || value.isEmpty()) {
                return;
            }
            try {
                Endpoint target = Endpoint.parse(value, port);
                host = target.host;
                port = target.port;
            } catch (IllegalArgumentException e) {
                error(e.getMessage());
            }
        }

        private int editNumber(String label, int current, int max) throws IOException {
            String value = read(label + " [" + current + "] ");
            if (value == null || value.isEmpty()) {
                return current;
            }
            try {
                int number = Integer.parseInt(value);
                if (number >= 1 && number <= max) {
                    return number;
                }
            } catch (NumberFormatException ignored) {
                // Los valores inválidos muestran el rango aceptado.
            }
            error(max == Integer.MAX_VALUE ? "Escribe una cantidad entera mayor que cero."
                    : "Escribe un puerto entre 1 y " + max + ".");
            return current;
        }

        private void startSession() throws IOException, InterruptedException {
            InetSocketAddress server;
            try {
                server = resolveServer(host, port);
            } catch (IOException e) {
                error("No se pudo resolver " + host + ". " + e.getMessage());
                return;
            }
            heading("SESIÓN", host + ":" + port + "  ·  " + botQuantity(count) + "  ·  " + movement.label);
            System.out.println("  [1] Movimiento   [2] Estado   [Enter] Finalizar");
            Session session = new Session(server, count, movement, false, gameChannel, System.out::println);
            Thread worker = new Thread(() -> {
                try {
                    session.run();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                System.out.printf("Sesión cerrada. Entraron al mundo %d de %d.%n", session.joinedCount(), count);
                if (!Thread.currentThread().isInterrupted()) {
                    System.out.println("Pulsa Enter para volver al menú.");
                }
            }, "sesion-bots");
            worker.start();
            try {
                while (true) {
                    String choice = read("Sesión");
                    if (choice == null || choice.isEmpty() || !worker.isAlive()) {
                        break;
                    }
                    switch (choice) {
                        case "1" -> {
                            movement = chooseMovement(session.movement);
                            session.movement = movement;
                            System.out.println("Movimiento activo: " + movement.label);
                        }
                        case "2" -> session.printStatus();
                        default -> error("Elige 1 o 2, o pulsa Enter para finalizar.");
                    }
                }
            } finally {
                worker.interrupt();
                worker.join();
            }
        }

        private String read(String prompt) throws IOException {
            System.out.print("  " + prompt + " › ");
            System.out.flush();
            String line = input.readLine();
            return line == null ? null : line.strip();
        }

        private void error(String message) {
            System.out.println(paint("1;33", message));
        }

        private String paint(String style, String text) {
            return color ? "\033[" + style + "m" + text + "\033[0m" : text;
        }
    }

    private static byte[] loginPacket(String name, InetSocketAddress server, long clientId)
            throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp384r1"));
        KeyPair keys = generator.generateKeyPair();
        String publicKey = BASE64.encodeToString(keys.getPublic().getEncoded());
        UUID id = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
        long now = Instant.now().getEpochSecond();
        String identity = String.format(
                "{\"nbf\":%d,\"exp\":%d,\"identityPublicKey\":\"%s\","
                        + "\"extraData\":{\"displayName\":\"%s\",\"identity\":\"%s\"}}",
                now - 60, now + 3600, publicKey, name, id);
        String chain = "{\"chain\":[\"" + token(identity, keys, publicKey) + "\"]}";

        byte[] skin = new byte[64 * 32 * 4];
        for (int pixel = 0; pixel < skin.length; pixel += 4) {
            skin[pixel] = 80;
            skin[pixel + 1] = 120;
            skin[pixel + 2] = (byte) 190;
            skin[pixel + 3] = (byte) 255;
        }
        String skinData = String.format(
                "{\"ClientRandomId\":%d,\"ServerAddress\":\"%s:%d\","
                        + "\"SkinId\":\"Standard_Custom\",\"SkinData\":\"%s\"}",
                clientId, server.getAddress().getHostAddress(), server.getPort(),
                BASE64.encodeToString(skin));
        byte[] chainBytes = chain.getBytes(StandardCharsets.UTF_8);
        byte[] skinBytes = token(skinData, keys, publicKey).getBytes(StandardCharsets.UTF_8);
        byte[] body = new BinaryStream().putLInt(chainBytes.length).putBytes(chainBytes)
                .putLInt(skinBytes.length).putBytes(skinBytes).toByteArray();
        byte[] compressed = new ZlibCompressor().compress(body);
        return new BinaryStream().putByte(LOGIN).putInt(GAME_PROTOCOL)
                .putInt(compressed.length).putBytes(compressed).toByteArray();
    }

    private static String token(String payload, KeyPair keys, String publicKey)
            throws GeneralSecurityException {
        String header = "{\"alg\":\"ES384\",\"x5u\":\"" + publicKey + "\"}";
        String unsigned = JWT_BASE64.encodeToString(header.getBytes(StandardCharsets.UTF_8))
                + "." + JWT_BASE64.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        Signature signature = Signature.getInstance("SHA384withECDSAinP1363Format");
        signature.initSign(keys.getPrivate());
        signature.update(unsigned.getBytes(StandardCharsets.US_ASCII));
        return unsigned + "." + JWT_BASE64.encodeToString(signature.sign());
    }

    private static final class Bot implements RakNetClient.Listener {
        private final Session session;
        private final RakNetClient client;
        private final String name;
        private final byte[] login;
        private final boolean walkAlongX;
        private final AtomicBoolean movementQueued = new AtomicBoolean();
        private Thread thread;
        private boolean requestedChunks;
        private volatile boolean closing;
        private volatile boolean spawned;

        // The RakNet client thread owns all movement state.
        private long entityId;
        private Position position;
        private float walkCenter;
        private int walkDirection;
        private float yaw;
        private float pitch;
        private long waitUntil;

        Bot(Session session, String name, int index) throws GeneralSecurityException {
            this.session = session;
            this.name = name;
            walkAlongX = index % 2 == 0;
            walkDirection = index % 4 < 2 ? 1 : -1;
            this.client = new RakNetClient(session.server);
            this.client.setProtocolVersion(LEGACY_RAKNET_PROTOCOL);
            this.login = loginPacket(name, session.server, client.getGuid());
            this.client.setListener(this);
        }

        void start() throws SocketException {
            report("Conectando…");
            thread = client.start();
        }

        void checkSpawn() {
            if (!thread.isAlive() || spawned) {
                return;
            }
            client.execute(() -> {
                if (!spawned && !closing) {
                    stop(requestedChunks ? "Se inició la partida, pero no llegó la confirmación de entrada al mundo."
                            : "RakNet conectado, pero el servidor no inició la partida.");
                }
            });
        }

        void queueMovement() {
            if (spawned && !closing && thread.isAlive() && movementQueued.compareAndSet(false, true)) {
                client.execute(() -> {
                    try {
                        move();
                    } finally {
                        movementQueued.set(false);
                    }
                });
            }
        }

        private void move() {
            Movement movement = session.movement;
            if (closing || position == null || movement == Movement.IDLE || System.nanoTime() - waitUntil < 0) {
                return;
            }

            if (movement == Movement.WALK) {
                float coordinate = walkCoordinate(position);
                float target = walkCenter + walkDirection * WALK_RADIUS;
                float distance = (target - coordinate) * walkDirection;
                float step = walkDirection * Math.min(WALK_STEP, Math.max(0, distance));
                position = walkAlongX
                        ? new Position(position.x + step, position.y, position.z)
                        : new Position(position.x, position.y, position.z + step);
                if (walkAlongX) {
                    yaw = walkDirection > 0 ? 270 : 90;
                } else {
                    yaw = walkDirection > 0 ? 0 : 180;
                }
                if (distance <= WALK_STEP + 0.001f) {
                    walkDirection = -walkDirection;
                }
            } else {
                yaw = (yaw + 15) % 360;
            }

            sendGame(new BinaryStream().putByte(MOVE_PLAYER).putLong(entityId)
                    .putFloat(position.x).putFloat(position.y).putFloat(position.z)
                    .putFloat(yaw).putFloat(yaw).putFloat(pitch).putByte(0).putByte(1).toByteArray());
        }

        private float walkCoordinate(Position target) {
            return walkAlongX ? target.x : target.z;
        }

        private void readStartPosition(byte[] packet, int body) {
            // Seed, dimension, generator and game mode precede the entity ID.
            ByteBuffer data = ByteBuffer.wrap(packet);
            data.position(body + 13);
            entityId = data.getLong();
            data.position(data.position() + 12); // World spawn coordinates.
            position = new Position(data.getFloat(), data.getFloat() + PLAYER_EYE_HEIGHT, data.getFloat());
            walkCenter = walkCoordinate(position);
        }

        private void readServerMovement(byte[] packet, int body) {
            ByteBuffer data = ByteBuffer.wrap(packet);
            data.position(body);
            long targetId = data.getLong();
            if (targetId != entityId && targetId != 0) {
                return;
            }
            Position updated = new Position(data.getFloat(), data.getFloat(), data.getFloat());
            float serverYaw = data.getFloat();
            data.getFloat(); // Body yaw.
            float serverPitch = data.getFloat();
            int mode = data.get() & 0xff;
            if (Float.isFinite(serverYaw) && Float.isFinite(serverPitch)) {
                yaw = serverYaw;
                pitch = serverPitch;
            }
            if (mode == 2) { // Rotation only.
                return;
            }
            if (position == null || mode == 1 || position.isFarFrom(updated)) {
                walkCenter = walkCoordinate(updated);
            } else if (Math.abs(walkCoordinate(updated) - walkCoordinate(position)) > 0.01f) {
                walkDirection = -walkDirection;
            }
            position = updated;
            waitUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(350);
        }

        private void sendGame(byte[] packet) {
            if (session.gameChannel == 0) {
                client.sendGameUncompressed(packet);
            } else {
                // Algunos motores numeran los paquetes del juego desde cero, sin contar el saludo RakNet.
                byte[] framed = new BinaryStream().putByte(GAME_MARKER).putBytes(packet).toByteArray();
                client.send(framed, raknetlib.RakNet.RELIABLE_ORDERED, session.gameChannel);
            }
        }

        @Override
        public void onConnected() {
            report("RakNet conectado. Enviando inicio de sesión…");
            sendGame(login);
        }

        @Override
        public void onPacket(byte[] buffer) {
            if (closing || buffer.length < 2 || (buffer[0] & 0xff) != GAME_MARKER) {
                return;
            }
            try {
                if ((buffer[1] & 0xff) == GameBatch.BATCH_ID) {
                    for (byte[] packet : GameBatch.decode(buffer)) {
                        if (packet.length > 0 && !closing) {
                            handle(packet[0] & 0xff, packet, 1);
                        }
                    }
                } else {
                    handle(buffer[1] & 0xff, buffer, 2);
                }
            } catch (DataFormatException | RuntimeException e) {
                stop("Paquete del servidor incompatible con MCPE 0.15.10.");
            }
        }

        private void handle(int packetId, byte[] packet, int body) {
            switch (packetId) {
                case PLAY_STATUS:
                    int status = ByteBuffer.wrap(packet, body, 4).getInt();
                    if (status == STATUS_SPAWN && !spawned) {
                        waitUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
                        spawned = true;
                        report("Dentro del mundo.");
                        if (session.test) {
                            session.scheduler.schedule(() -> client.execute(() -> stop("Prueba finalizada.")),
                                    5, TimeUnit.SECONDS);
                        }
                    } else if (status != 0 && status != STATUS_SPAWN) {
                        stop(switch (status) {
                            case 1 -> "El servidor necesita un cliente más nuevo que MCPE 0.15.10.";
                            case 2 -> "El servidor necesita un cliente más antiguo que MCPE 0.15.10.";
                            default -> "El servidor rechazó la entrada. Código " + status + ".";
                        });
                    }
                    break;
                case START_GAME:
                    if (!requestedChunks) {
                        readStartPosition(packet, body);
                        requestedChunks = true;
                        report("Inicio de partida recibido. Cargando el mundo…");
                        sendGame(new BinaryStream().putByte(REQUEST_CHUNK_RADIUS)
                                .putInt(CHUNK_RADIUS).toByteArray());
                    }
                    break;
                case MOVE_PLAYER:
                    if (requestedChunks) {
                        readServerMovement(packet, body);
                    }
                    break;
                case ENCRYPTION_HANDSHAKE:
                    stop("El servidor solicita una sesión autenticada o cifrada.");
                    break;
                case DISCONNECT:
                    BinaryStream data = new BinaryStream(packet);
                    data.getBytes(body);
                    stop(data.eof() ? "El servidor terminó la sesión." : data.getString());
                    break;
                default:
                    break;
            }
        }

        private void stop(String reason) {
            closing = true;
            report(reason);
            client.disconnect();
        }

        @Override
        public void onDisconnected(String reason) {
            if (!closing) {
                report(switch (reason) {
                    case "Connection timed out" -> "No se completó la conexión RakNet al puerto UDP "
                            + session.server.getPort() + ". No se llegó a enviar el inicio de sesión.";
                    case "Timed out" -> "Se perdió la conexión con el servidor.";
                    case "Disconnected" -> "Desconectado.";
                    case "Server is full" -> "El servidor está lleno.";
                    case "Server closed the connection" -> "El servidor cerró la conexión.";
                    case "Too many connections from this IP" -> "Se alcanzó el límite de conexiones por IP.";
                    case "Incompatible RakNet protocol version" -> "El servidor rechazó la versión de RakNet.";
                    default -> reason;
                });
            }
        }

        private void report(String message) {
            session.log.accept("[" + name + "] " + message.replaceAll("\\p{C}", " "));
        }
    }

    private record Position(float x, float y, float z) {
        Position {
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                throw new IllegalArgumentException("Coordenadas no válidas.");
            }
        }

        boolean isFarFrom(Position other) {
            return Math.abs(x - other.x) > WALK_RADIUS || Math.abs(y - other.y) > 0.5f
                    || Math.abs(z - other.z) > WALK_RADIUS;
        }
    }
}
