package uk.employment.radar.source;

import org.jsoup.Jsoup;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Read public links on a directory-listed employer site. Pin DNS, never follow arbitrary redirects.
 */
final class Careers {
    private Careers() {}

    static boolean publicIp(InetAddress ip) {
        if (!(ip instanceof Inet4Address)
                || ip.isLoopbackAddress()
                || ip.isSiteLocalAddress()
                || ip.isAnyLocalAddress()
                || ip.isLinkLocalAddress()
                || ip.isMulticastAddress()) {
            return false;
        }
        int a = ip.getAddress()[0] & 255,
                b = ip.getAddress()[1] & 255,
                c = ip.getAddress()[2] & 255;
        return a > 0
                && a < 224
                && !(a == 100 && b >= 64 && b < 128)
                && !(a == 192 && (b == 0 || b == 88 && c == 99))
                && !(a == 198 && (b == 18 || b == 19 || b == 51 && c == 100))
                && !(a == 203 && b == 0 && c == 113);
    }

    private static String get(String host, String ip, String path)
            throws IOException, InterruptedException {
        if (!path.matches("/[a-zA-Z0-9_./-]{0,128}") || path.contains("..") || path.contains("//")) {
            return "";
        }
        var proc =
                new ProcessBuilder(
                                "/usr/bin/curl",
                                "-q",
                                "--silent",
                                "--noproxy",
                                "*",
                                "--proto",
                                "=https",
                                "--max-time",
                                "5",
                                "--max-filesize",
                                "1600000",
                                "-A",
                                "Ternvane (+https://ternvane.zhongjiehuang.com/)",
                                "--resolve",
                                host + ":443:" + ip,
                                "-w",
                                "%{http_code}",
                                "https://" + host + path)
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start();
        try {
            byte[] data = proc.getInputStream().readNBytes(1600004);
            if (data.length >= 1600004 || proc.waitFor() != 0) {
                throw new IOException("Incomplete page");
            }
            var text = new String(data, StandardCharsets.UTF_8);
            if (text.endsWith("404") && path.equals("/robots.txt")) return "";
            if (!text.endsWith("200")) throw new IOException("Unavailable page");
            return text.substring(0, text.length() - 3);
        } finally {
            proc.destroyForcibly();
        }
    }

    static Set<String> links(String address, String key) throws InterruptedException {
        var links = new LinkedHashSet<String>();
        try {
            var uri = URI.create(address);
            String host = uri.getHost();
            if (host == null
                    || !host.matches("(?i)[a-z0-9.-]+[.][a-z]{2,16}")
                    || uri.getPort() != -1
                    || uri.getUserInfo() != null
                    || !Arrays.asList(host.toLowerCase(Locale.ROOT).replace("-", "").split("[.]"))
                            .contains(key)) {
                return links;
            }
            String ip =
                    Arrays.stream(InetAddress.getAllByName(host))
                            .filter(Careers::publicIp)
                            .findFirst()
                            .orElseThrow()
                            .getHostAddress();
            String robots = get(host, ip, "/robots.txt");
            if (robots.matches("(?is).*(disallow\\s*:[ \\t]*/|crawl-delay|<html).*")) return links;
            String origin = "https://" + host;
            String path = "/";
            for (int i = 0; i < 2; i++) {
                var page = Jsoup.parse(get(host, ip, path), origin + path);
                String next = null;
                for (var a : page.select("a[href]")) {
                    String u = a.absUrl("href");
                    if (Hiring.target(u) != null) links.add(u);
                    if (u.startsWith(origin + "/")
                            && u.substring(origin.length())
                                    .matches("(?i)/(?:[a-z-]+/)?(?:careers|jobs|join-us)/?")) {
                        next = u.substring(origin.length());
                    }
                }
                if (next == null || !links.isEmpty()) break;
                path = next;
            }
        } catch (IOException | IllegalArgumentException | NoSuchElementException ignored) {
            /* optional entry point */
        }
        return links;
    }
}
