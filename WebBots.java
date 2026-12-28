import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;

/** Comprobaciones de disponibilidad. Cada bot hace una visita HTTP independiente. */
final class WebBots {
    static final int MAX_VISITS = 7;
    private static final int MAX_BYTES = 256 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final Pattern CHARSET = Pattern.compile("(?i)charset\\s*=\\s*[\"']?([a-z0-9._-]+)");
    private final URI target;
    private final int count;
    private final Consumer<String> log;
    private final boolean monitor;
    private volatile long nextVisit;
    private volatile int passed;
    private volatile int failed;

    WebBots(String address, int count, Consumer<String> log) {
        this(address, count, false, log);
    }

    WebBots(String address, int count, boolean monitor, Consumer<String> log) {
        if (monitor && count != 1) throw new IllegalArgumentException("El seguimiento usa una visita por comprobación.");
        this.monitor = monitor;
        if (count < 1 || count > MAX_VISITS) {
            throw new IllegalArgumentException("Elige de 1 a " + MAX_VISITS + " visitas.");
        }
        target = parse(address);
        this.count = count;
        this.log = log;
    }

    static URI parse(String address) {
        try {
            URI uri = URI.create(address.strip()).parseServerAuthority();
            if (uri.getHost() != null && uri.getUserInfo() == null
                    && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getPort() != 0 && uri.getPort() <= 65535) {
                return uri;
            }
        } catch (java.net.URISyntaxException | IllegalArgumentException ignored) {
            // No imprimir una URL que pudiera contener credenciales.
        }
        throw new IllegalArgumentException("Escribe una URL http:// o https:// válida, sin usuario ni contraseña.");
    }

    int passed() { return passed; }
    int failed() { return failed; }

    boolean monitoring() { return monitor; }

    long waitSeconds() {
        long deadline = nextVisit;
        return deadline == 0 ? 0 : Math.max(0, TimeUnit.NANOSECONDS.toSeconds(deadline - System.nanoTime()));
    }

    boolean run() throws InterruptedException {
        if (monitor) {
            log.accept("Seguimiento de " + target.getHost() + " · una comprobación cada 5 minutos.");
        } else {
            log.accept("Destino " + target.getHost() + " · " + count + (count == 1 ? " visita" : " visitas"));
        }
        int failures = 0;
        for (int i = 1; monitor || i <= count; i++) {
            if (!monitor && i > 1) Thread.sleep(1500);
            if (Thread.interrupted()) throw new InterruptedException();
            String prefix = monitor ? "[Control " + i + "] " : "[Web" + i + "] ";
            long retry = 0;
            try {
                Page page = visit();
                boolean ok = page.status >= 200 && page.status < 300;
                if (ok) passed++;
                else failed++;
                failures = ok ? 0 : failures + 1;
                log.accept(prefix + "HTTP " + page.status + " · " + page.elapsed + " ms"
                        + (page.redirects == 0 ? "" : " · redirecciones " + page.redirects)
                        + (page.title.isBlank() ? "" : " · " + page.title));
                if (page.status == 429 || page.status == 403 || page.status == 401
                        || page.status == 407 || page.status == 451) {
                    log.accept("Acceso restringido. No se enviarán más solicitudes.");
                    break;
                }
                if (!monitor && page.status == 503) {
                    log.accept("El sitio no está disponible. Prueba detenida.");
                    break;
                }
                retry = page.retryAfter;
            } catch (IOException | IllegalArgumentException e) {
                if (Thread.interrupted()) throw new InterruptedException();
                failed++;
                failures++;
                String reason = e instanceof java.net.UnknownHostException ? "No se pudo resolver el dominio."
                        : e instanceof javax.net.ssl.SSLException ? "No se pudo validar la conexión HTTPS."
                        : e instanceof SocketTimeoutException ? "Tiempo de espera agotado."
                        : e instanceof java.net.ConnectException ? "No se pudo conectar al sitio."
                        : e instanceof InvalidPage ? e.getMessage() : "Error al recibir la página.";
                log.accept(prefix + reason);
                if (!monitor || e instanceof InvalidPage || e instanceof IllegalArgumentException) break;
            }
            if (monitor) {
                long seconds = Math.max(retry, Math.min(3600, 300L << Math.min(failures, 4)));
                log.accept("Siguiente comprobación en " + (seconds / 60) + " min " + (seconds % 60) + " s.");
                nextVisit = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
                try {
                    TimeUnit.SECONDS.sleep(seconds);
                } finally {
                    nextVisit = 0;
                }
            }
        }
        if (monitor) return false;
        log.accept("Visitas correctas " + passed + " de " + count + " · fallidas " + failed
                + " · sin realizar " + (count - passed - failed));
        return passed == count;
    }

    private static long retryAfter(String header) throws InvalidPage {
        if (header == null) return 0;
        long seconds;
        try {
            seconds = Long.parseLong(header.strip());
        } catch (NumberFormatException e) {
            try {
                seconds = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
                        - System.currentTimeMillis() / 1000 + 1;
            } catch (DateTimeParseException badDate) {
                throw new InvalidPage("No se pudo interpretar el tiempo de espera del servidor.");
            }
        }
        if (seconds > 86400) throw new InvalidPage("El servidor pide esperar más de un día. Seguimiento detenido.");
        return Math.max(0, seconds);
    }

    private record Page(int status, long elapsed, int redirects, String title, long retryAfter) { }
    private static final class InvalidPage extends IOException {
        private static final long serialVersionUID = 1L;
        InvalidPage(String message) { super(message); }
    }

    private Page visit() throws IOException, InterruptedException {
        long start = System.nanoTime();
        URI uri = target;
        Set<URI> seen = new HashSet<>();
        for (int redirects = 0; ; redirects++) {
            if (Thread.interrupted()) throw new InterruptedException();
            if (!seen.add(uri)) throw new InvalidPage("Se detectó un bucle de redirecciones.");
            if (redirects > MAX_REDIRECTS) throw new InvalidPage("Demasiadas redirecciones.");
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            try {
                if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(15)) throw new SocketTimeoutException();
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(5000);
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setRequestProperty("User-Agent", "MCPE-Bots/1.0 (comprobacion web)");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.5");
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (connection.getHeaderField("Retry-After") != null) {
                        throw new InvalidPage("El sitio solicita esperar antes de seguir la redirección.");
                    }
                    if (location == null) throw new InvalidPage("Redirección sin destino.");
                    URI next = parse(uri.resolve(location).toString());
                    if (uri.getScheme().equalsIgnoreCase("https") && !next.getScheme().equalsIgnoreCase("https")) {
                        throw new InvalidPage("Redirección de HTTPS a HTTP rechazada.");
                    }
                    uri = next;
                    continue;
                }
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                String type = connection.getContentType();
                String title = "";
                if (status >= 200 && status < 300 && type != null
                        && type.toLowerCase(java.util.Locale.ROOT).contains("html")) {
                    try (InputStream in = connection.getInputStream()) {
                        ByteArrayOutputStream body = new ByteArrayOutputStream();
                        byte[] chunk = new byte[8192];
                        while (body.size() < MAX_BYTES) {
                            if (Thread.interrupted()) throw new InterruptedException();
                            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(15)) {
                                throw new SocketTimeoutException();
                            }
                            int n = in.read(chunk, 0, Math.min(chunk.length, MAX_BYTES - body.size()));
                            if (n < 0) break;
                            body.write(chunk, 0, n);
                        }
                        title = title(body.toString(encoding(type)));
                    }
                }
                return new Page(status, elapsed, redirects, title,
                        status == 503 ? retryAfter(connection.getHeaderField("Retry-After")) : 0);
            } finally {
                connection.disconnect();
            }
        }
    }

    private static Charset encoding(String type) {
        Matcher match = CHARSET.matcher(type);
        if (match.find()) {
            try {
                return Charset.forName(match.group(1));
            } catch (IllegalArgumentException ignored) { }
        }
        return StandardCharsets.UTF_8;
    }

    private static String title(String html) throws IOException {
        StringBuilder text = new StringBuilder();
        new ParserDelegator().parse(new StringReader(html), new HTMLEditorKit.ParserCallback() {
            boolean inTitle;
            @Override public void handleStartTag(HTML.Tag tag, javax.swing.text.MutableAttributeSet attrs, int pos) {
                if (tag == HTML.Tag.TITLE) inTitle = true;
            }
            @Override public void handleEndTag(HTML.Tag tag, int pos) {
                if (tag == HTML.Tag.TITLE) inTitle = false;
            }
            @Override public void handleText(char[] content, int pos) {
                if (inTitle && text.length() < 160) text.append(content, 0, Math.min(content.length, 160 - text.length()));
            }
        }, true);
        return text.toString().replaceAll("[\\p{C}\\s]+", " ").strip();
    }
}
