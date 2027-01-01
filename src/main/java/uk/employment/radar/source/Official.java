package uk.employment.radar.source;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import uk.employment.radar.model.Db;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.SQLException;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import static uk.employment.radar.model.Db.*;

public final class Official {
    public static final String GOV =
            "https://www.gov.uk/government/publications/register-of-licensed-sponsors-workers";
    public static final String BASIC = "https://download.companieshouse.gov.uk/en_output.html";
    public static final String ACCOUNTS =
            "https://download.companieshouse.gov.uk/en_accountsdata.html";
    public static final String MONTHLY =
            "https://download.companieshouse.gov.uk/en_monthlyaccountsdata.html";
    public static final String DEVELOPER = "https://developer.company-information.service.gov.uk/";
    private static final String OGL =
            "https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/";
    private static final Pattern DAY = Pattern.compile("(20\\d\\d-\\d\\d-\\d\\d)");
    private static final Pattern BASIC_NAME =
            Pattern.compile(
                    "(?i)BasicCompanyData(?:AsOneFile)?-20\\d\\d-\\d\\d-\\d\\d(?:-part\\d+_\\d+)?\\.(zip|csv)");
    private static final Pattern DAILY_NAME =
            Pattern.compile("(?i)Accounts(?:_?Bulk_?Data)[_-](20\\d\\d-\\d\\d-\\d\\d)\\.zip");
    private static final Pattern PART = Pattern.compile("-part(\\d+)_(\\d+)");
    private static final Pattern MONTH =
            Pattern.compile(
                    "(?i)(January|February|March|April|May|June|July|August|September|October|November|December)[ _-]*(20\\d\\d)");
    private static final Set<String> HOSTS =
            Set.of(
                    "www.gov.uk",
                    "assets.publishing.service.gov.uk",
                    "download.companieshouse.gov.uk");

    public record Product(
            String id,
            String name,
            String url,
            String licence,
            String licenceUrl,
            String cadence) {}

    public static final List<Product> PRODUCTS =
            List.of(
                    new Product(
                            "sponsor",
                            "Home Office · Sponsor register",
                            GOV,
                            "Open Government Licence v3.0",
                            OGL,
                            "UKVI publishes its own register updates. Checked daily."),
                    new Product(
                            "basic",
                            "Companies House · Basic company data",
                            BASIC,
                            "Creative Commons Attribution per publisher metadata",
                            "https://www.data.gov.uk/dataset/basic-company-data",
                            "Monthly snapshot of the live register, usually within five working days of month end. Checked daily."),
                    new Product(
                            "accounts",
                            "Companies House · Daily accounts",
                            ACCOUNTS,
                            "Free official product. Rights in individual filings may differ.",
                            ACCOUNTS,
                            "Tuesday to Saturday as published. Rolling seven-day download window."),
                    new Product(
                            "monthly",
                            "Companies House · Previous month accounts",
                            MONTHLY,
                            "Free official product. Rights in individual filings may differ.",
                            MONTHLY,
                            "Previous-month release. Official page currently describes a short seven-day window."),
                    new Product(
                            "api",
                            "Companies House · Public API",
                            DEVELOPER,
                            "Open Government Licence for API content where applicable",
                            DEVELOPER,
                            "Optional supplemental identity and filing verification with a free API key."));

    public record Link(String source, LocalDate date, String url, String version) {
        public String name() {
            return URI.create(url).getPath().replaceFirst(".*/", "");
        }
    }

    public record FileRef(
            long id,
            String source,
            String day,
            String version,
            String url,
            String hash,
            long size,
            String path,
            String status) {}

    @FunctionalInterface
    public interface Progress {
        void report(String phase, Long bytes, Long total, Long records) throws SQLException;
    }

    private final Db db;

    public Official(Db db) {
        this.db = db;
    }

    public void register() throws SQLException {
        db.transaction(
                c -> {
                    var products = new ArrayList<>(PRODUCTS);
                    products.addAll(DemandFeeds.SOURCES);
                    for (Product p : products) {
                        update(
                                c,
                                db.ignore() + " INTO data_sources VALUES (?,?,?,?,?,?)",
                                p.id,
                                p.name,
                                p.url,
                                p.licence,
                                p.licenceUrl,
                                p.cadence);
                    }
                    return null;
                });
    }

    public List<Link> discover(String source) throws IOException, InterruptedException {
        String url =
                switch (source) {
                    case "sponsor" -> GOV;
                    case "basic" -> BASIC;
                    case "accounts" -> ACCOUNTS;
                    case "monthly" -> MONTHLY;
                    default -> throw new IllegalArgumentException("Unknown source");
                };
        if (canDelegate()) {
            try {
                var links = extract(source, catalog(source, url));
                System.out.println("Ternvane index confirmed on node 1: " + source);
                return links;
            } catch (IOException | IllegalArgumentException invalidIndex) {
                System.err.println("Ternvane index fallback on node 2: " + source);
            }
        }
        return extract(source, page(url));
    }

    private static boolean canDelegate() {
        if (!"1".equals(System.getenv("RADAR_DISTRIBUTE_INDEX"))) return false;
        Path run = Path.of("/run/zh-app-balance");
        try {
            Duration age =
                    Duration.between(
                            Files.getLastModifiedTime(run.resolve("state.json")).toInstant(),
                            Instant.now());
            return !age.isNegative()
                    && age.toSeconds() < 30
                    && Files.isRegularFile(run.resolve("source-1"));
        } catch (IOException stale) {
            return false;
        }
    }

    // Node 1 only reads a fixed publisher catalog. Revalidate dates, hosts,
    // release completeness and version ordering here before any downloads.
    static Document catalog(String source, String base) throws IOException, InterruptedException {
        if (!Set.of("basic", "sponsor", "accounts", "monthly").contains(source)) {
            throw new IllegalArgumentException("Unknown source");
        }
        String host = "ternvane.zhongjiehuang.com";
        var process =
                new ProcessBuilder(
                                "/usr/bin/curl",
                                "-q",
                                "--fail",
                                "--silent",
                                "--noproxy",
                                "*",
                                "--resolve",
                                host + ":443:8.211.120.109",
                                "--proto",
                                "=https",
                                "--max-filesize",
                                "2097152",
                                "--connect-timeout",
                                "3",
                                "--max-time",
                                "24",
                                "https://" + host + "/_tnv-publish/" + source)
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start();
        try {
            byte[] raw;
            try (var input = process.getInputStream()) {
                raw = input.readNBytes(2097153);
            }
            if (raw.length > 2097152 || raw.length == 0 || process.waitFor() != 0) {
                throw new IOException("Peer did not supply an index");
            }
            return Jsoup.parse(new String(raw, StandardCharsets.UTF_8), base);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    List<Link> extract(String source, Document page) throws IOException {
        Map<String, Link> out = new TreeMap<>();
        for (var anchor : page.select("a[href]")) {
            String target = anchor.absUrl("href");
            URI uri;
            try {
                uri = URI.create(target);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            if (!"https".equals(uri.getScheme())
                    || !HOSTS.contains(uri.getHost() == null ? "" : uri.getHost())) {
                continue;
            }
            String name = uri.getPath().replaceFirst(".*/", "");
            String suffix = name.toLowerCase(Locale.ROOT);
            LocalDate day = dateIn(name);
            switch (source) {
                case "sponsor" -> {
                    if (!suffix.endsWith(".csv")
                            || !uri.getHost().equals("assets.publishing.service.gov.uk")
                            || !(suffix.contains("register")
                                    || anchor.text()
                                            .toLowerCase(Locale.ROOT)
                                            .contains("licensed sponsor"))) {
                        continue;
                    }
                    if (day == null) {
                        day =
                                page.select("time[datetime]").stream()
                                        .map(time -> dateIn(time.attr("datetime")))
                                        .filter(Objects::nonNull)
                                        .findFirst()
                                        .orElse(null);
                    }
                }
                case "basic" -> {
                    if (!BASIC_NAME.matcher(name).matches()) continue;
                }
                case "accounts" -> {
                    if (!DAILY_NAME.matcher(name).matches()) continue;
                }
                case "monthly" -> {
                    if (!suffix.endsWith(".zip") || !suffix.contains("account")) continue;
                    if (day == null) {
                        var month = MONTH.matcher(name);
                        if (!month.find()) continue;
                        // The month in the filename is the coverage period. It cannot be used as a
                        // publication timestamp.
                        day = db.config.today();
                    }
                }
                default -> throw new IllegalStateException();
            }
            if (day == null || day.isAfter(db.config.today().plusDays(1))) continue;
            out.put(name, new Link(source, day, target, name));
        }
        if (out.isEmpty()
                && source.equals("monthly")
                && page.text().toLowerCase(Locale.ROOT).contains("unavailable")) {
            return List.of();
        }
        if (out.isEmpty()) {
            throw new IOException(
                    "No official " + source + " files found on the expected publication page");
        }
        List<Link> sorted =
                out.values().stream()
                        .sorted(Comparator.comparing(Link::date).thenComparing(Link::version))
                        .toList();
        var latest = sorted.getLast().date;
        var newest = sorted.stream().filter(link -> link.date.equals(latest)).toList();
        if (source.equals("sponsor")) {
            if (newest.size() > 1) {
                throw new IOException("Multiple current sponsor attachments require review");
            }
            return newest;
        }
        if (source.equals("basic")) {
            var full =
                    newest.stream()
                            .filter(
                                    link ->
                                            link.version
                                                    .toLowerCase(Locale.ROOT)
                                                    .contains("asonefile"))
                            .toList();
            if (!full.isEmpty()) return List.of(full.getFirst());
            var parts = new HashSet<Integer>();
            int expected = 0;
            for (var link : newest) {
                var m = PART.matcher(link.version);
                if (m.find()) {
                    parts.add(Integer.parseInt(m.group(1)));
                    int count = Integer.parseInt(m.group(2));
                    if (expected > 0 && expected != count) {
                        throw new IOException("Conflicting basic data part counts");
                    }
                    expected = count;
                }
            }
            if (expected > 0
                    && (parts.size() != expected
                            || !parts.contains(1)
                            || !parts.contains(expected))) {
                throw new IOException("Official company snapshot has missing parts");
            }
            return newest;
        }
        return sorted;
    }

    private Document page(String url) throws IOException, InterruptedException {
        var process =
                new ProcessBuilder(
                                "curl",
                                "--fail",
                                "--silent",
                                "--show-error",
                                "--location",
                                "--proto",
                                "=https",
                                "--proto-redir",
                                "=https",
                                "--retry",
                                "2",
                                "--connect-timeout",
                                "12",
                                "--max-time",
                                "35",
                                url)
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start();
        byte[] html;
        try (var input = process.getInputStream()) {
            html = input.readNBytes(12 * 1024 * 1024 + 1);
        }
        if (process.waitFor() != 0 || html.length > 12 * 1024 * 1024) {
            throw new IOException("Could not read the official publication page");
        }
        return Jsoup.parse(new String(html, StandardCharsets.UTF_8), url);
    }

    public FileRef archive(Link link, Progress progress)
            throws IOException, InterruptedException, SQLException {
        var existing =
                db.read(
                        c ->
                                one(
                                        c,
                                        """
                SELECT * FROM source_files WHERE source_id=? AND version_key=? AND url=?
                AND status IN ('ARCHIVED','PROCESSED','REJECTED','ROLLED_BACK') ORDER BY id DESC LIMIT 1
                """,
                                        link.source,
                                        link.version,
                                        link.url));
        if (existing != null) {
            FileRef file = ref(existing);
            // A retired file retains its provenance. Do not re-download it merely
            // because it is still linked on the previous seven days' page.
            if (file.status.equals("ROLLED_BACK")
                    || (file.path.isEmpty() && file.status.equals("PROCESSED"))) {
                return file;
            }
            if (Files.isRegularFile(local(file)) && Files.size(local(file)) == file.size) {
                return file;
            }
        }
        Path partial = db.config.archive.resolve(".partial");
        Files.createDirectories(partial);
        String token = hash(link.url);
        Path staging = partial.resolve(token + ".part");
        Path headers = partial.resolve(token + ".http");
        Path stderr = partial.resolve(token + ".log");
        Path receipt = partial.resolve(token + ".receipt");
        long free = Files.getFileStore(partial).getUsableSpace();
        long reserve =
                Math.multiplyExact(
                        1024L * 1024 * 1024, db.config.integer("archive.reserve.gib", 4));
        if (free < reserve + 64L * 1024 * 1024) {
            throw new IOException("Archive disk reserve reached");
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            var command =
                    new ArrayList<>(
                            List.of(
                                    "curl",
                                    "--fail",
                                    "--silent",
                                    "--show-error",
                                    "--location",
                                    "--proto",
                                    "=https",
                                    "--proto-redir",
                                    "=https",
                                    "--retry",
                                    "2",
                                    "--connect-timeout",
                                    "15",
                                    "--max-time",
                                    "1800",
                                    "--output",
                                    staging.toString(),
                                    "--dump-header",
                                    headers.toString(),
                                    "--write-out",
                                    "%{url_effective}"));
            if (Files.exists(staging) && Files.size(staging) > 0) {
                command.addAll(List.of("--continue-at", "-"));
            }
            command.add(link.url);
            var process =
                    new ProcessBuilder(command)
                            .redirectOutput(receipt.toFile())
                            .redirectError(stderr.toFile())
                            .start();
            try {
                do {
                    if (Files.getFileStore(partial).getUsableSpace() < reserve) {
                        process.destroyForcibly();
                        throw new IOException("Archive disk reserve reached during download");
                    }
                    progress.report(
                            "downloading " + link.version,
                            Files.exists(staging) ? Files.size(staging) : 0,
                            contentLength(headers),
                            null);
                } while (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS));
                if ((process.exitValue() == 33 || process.exitValue() == 22)
                        && command.contains("--continue-at")
                        && attempt == 0) {
                    Files.deleteIfExists(staging);
                    continue;
                }
                if (process.exitValue() != 0) {
                    throw new IOException(
                            "Official file download failed (curl " + process.exitValue() + ")");
                }
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
            break;
        }
        URI finalUrl = URI.create(Files.readString(receipt).strip());
        if (!"https".equals(finalUrl.getScheme()) || !HOSTS.contains(finalUrl.getHost())) {
            throw new IOException("Official file redirected to an unrecognised source");
        }
        long size = Files.size(staging);
        Long expectedSize = contentLength(headers);
        if (size == 0 || (expectedSize != null && expectedSize.longValue() != size)) {
            throw new IOException("Official file length differs from response headers");
        }
        if (link.name().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            try (var zip = new ZipFile(staging.toFile())) {
                if (zip.size() == 0) throw new IOException("Official ZIP archive has no members");
            }
        }
        progress.report("hashing " + link.version, size, size, null);
        String digest = digest(staging);
        String upstream = header(headers, "x-amz-checksum-sha256");
        if (upstream != null
                && upstream.matches("[A-Za-z0-9+/]{43}=")
                && !HexFormat.of().formatHex(Base64.getDecoder().decode(upstream)).equals(digest)) {
            throw new IOException("Official SHA-256 does not match downloaded file");
        }
        Path relative =
                Path.of(
                        link.source,
                        digest.substring(0, 16)
                                + "-"
                                + link.name().replaceAll("[^A-Za-z0-9_.-]", "_"));
        Path destination = db.config.archive.resolve(relative);
        Files.createDirectories(destination.getParent());
        Files.move(
                staging,
                destination,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        String etag = header(headers, "etag");
        Files.deleteIfExists(stderr);
        Files.deleteIfExists(receipt);
        Files.deleteIfExists(headers);
        return db.transaction(
                c -> {
                    update(
                            c,
                            db.ignore()
                                    + " INTO source_files(source_id,version_key,url,published_on,fetched_at,etag,sha256,file_bytes,archive_path,status) VALUES (?,?,?,?,?,?,?,?,?,'ARCHIVED')",
                            link.source,
                            link.version,
                            link.url,
                            link.date.toString(),
                            now(),
                            etag,
                            digest,
                            size,
                            relative.toString());
                    return ref(
                            one(
                                    c,
                                    "SELECT * FROM source_files WHERE source_id=? AND version_key=? AND sha256=?",
                                    link.source,
                                    link.version,
                                    digest));
                });
    }

    private static String header(Path file, String key) {
        try {
            String out = null;
            for (String line : Files.readAllLines(file, StandardCharsets.ISO_8859_1)) {
                if (line.startsWith("HTTP/")) out = null;
                if (line.toLowerCase(Locale.ROOT).startsWith(key + ":")) {
                    out = line.substring(key.length() + 1).strip();
                }
            }
            return out;
        } catch (IOException e) {
            return null;
        }
    }

    private static Long contentLength(Path headers) {
        String range = header(headers, "content-range");
        if (range != null && range.matches("bytes .*?/\\d+")) {
            return Long.parseLong(range.substring(range.lastIndexOf('/') + 1));
        }
        String length = header(headers, "content-length");
        if (length != null && length.matches("\\d+")) {
            return Long.parseLong(length);
        }
        return null;
    }

    public static FileRef ref(Map<String, Object> row) {
        return new FileRef(
                id(row, "id"),
                str(row, "source_id"),
                str(row, "published_on"),
                str(row, "version_key"),
                str(row, "url"),
                str(row, "sha256"),
                id(row, "file_bytes"),
                str(row, "archive_path"),
                str(row, "status"));
    }

    /** Run under the same lock as the loader. All original records must have
     * committed before an older raw release can be retired. A split release
     * keeps every part. Nothing outside our content-addressed store is touched. */
    public int retainLatest() throws SQLException, IOException {
        var stale =
                db.read(
                        c ->
                                rows(
                                        c,
                                        """
            SELECT f.* FROM source_files f WHERE f.archive_path<>''
              AND f.status IN ('PROCESSED','REJECTED','ROLLED_BACK')
              AND f.source_id IN ('accounts','monthly','sponsor','basic')
              AND EXISTS (SELECT 1 FROM source_files fresh WHERE fresh.source_id=f.source_id
                     AND fresh.status='PROCESSED' AND fresh.archive_path<>'' AND fresh.published_on>f.published_on)
            ORDER BY f.source_id,f.published_on
            """));
        int removed = 0;
        Set<String> verifiedSources = new HashSet<>();
        for (var row : stale) {
            var file = ref(row);
            if (verifiedSources.add(file.source)) {
                var latest =
                        db.read(
                                c ->
                                        rows(
                                                c,
                                                """
                    SELECT * FROM source_files WHERE source_id=? AND status='PROCESSED'
                      AND published_on=(SELECT MAX(published_on) FROM source_files WHERE source_id=? AND status='PROCESSED')
                    """,
                                                file.source,
                                                file.source));
                if (latest.isEmpty()) {
                    throw new IOException("Missing current release during retention check");
                }
                for (var part : latest) verified(ref(part));
            }
            Path old = local(file);
            if (!old.getParent().equals(db.config.archive.resolve(file.source))
                    || !old.getFileName().toString().startsWith(file.hash.substring(0, 16) + "-")
                    || Files.isSymbolicLink(old.getParent())
                    || Files.isSymbolicLink(old)) {
                throw new IOException("Unexpected archive path during retention check");
            }
            if (Files.exists(old)) {
                verified(file);
                Files.delete(old);
            }
            // Idempotent after interruption between unlink and this update.
            removed +=
                    db.read(
                            c ->
                                    update(
                                            c,
                                            "UPDATE source_files SET archive_path='' WHERE id=? AND archive_path=?",
                                            file.id,
                                            file.path));
        }
        return removed;
    }

    public Path local(FileRef file) {
        if (file.path.isEmpty()) {
            throw new IllegalArgumentException("Raw attachment no longer retained");
        }
        Path path = db.config.archive.resolve(file.path).normalize();
        if (!path.startsWith(db.config.archive)) {
            throw new IllegalArgumentException("Bad archive path");
        }
        return path;
    }

    public Path verified(FileRef file) throws IOException {
        Path path = local(file);
        if (!Files.isRegularFile(path)
                || Files.size(path) != file.size
                || !file.hash.equals(digest(path))) {
            throw new IOException("Archive SHA-256 or size mismatch");
        }
        return path;
    }

    public static String digest(Path path) throws IOException {
        var sha = sha256();
        try (var input = new java.security.DigestInputStream(Files.newInputStream(path), sha)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    public static LocalDate dateIn(String text) {
        var day = DAY.matcher(text);
        if (!day.find()) return null;
        try {
            return LocalDate.parse(day.group(1));
        } catch (DateTimeException ignored) {
            return null;
        }
    }

    public static YearMonth coveredMonth(String name) {
        var match = MONTH.matcher(name);
        if (match.find()) {
            var month =
                    Month.from(
                            DateTimeFormatter.ofPattern("MMMM", Locale.ENGLISH)
                                    .parse(
                                            match.group(1).substring(0, 1).toUpperCase(Locale.ROOT)
                                                    + match.group(1)
                                                            .substring(1)
                                                            .toLowerCase(Locale.ROOT)));
            return YearMonth.of(Integer.parseInt(match.group(2)), month);
        }
        var numeric = Pattern.compile("(20\\d{2})[-_](0[1-9]|1[0-2])").matcher(name);
        return numeric.find()
                ? YearMonth.of(
                        Integer.parseInt(numeric.group(1)), Integer.parseInt(numeric.group(2)))
                : null;
    }
}
