"""Socket-activated publisher index. No database access or arbitrary fetch URLs."""

from html import escape
from html.parser import HTMLParser
import socket
import ssl
import sys
from urllib.parse import urljoin, urlsplit
from urllib.request import (
    HTTPSHandler,
    HTTPRedirectHandler,
    ProxyHandler,
    Request,
    build_opener,
)

SOURCES = {
    "sponsor": "https://www.gov.uk/government/publications/register-of-licensed-sponsors-workers",
    "basic": "https://download.companieshouse.gov.uk/en_output.html",
    "accounts": "https://download.companieshouse.gov.uk/en_accountsdata.html",
    "monthly": "https://download.companieshouse.gov.uk/en_monthlyaccountsdata.html",
}
DOMAINS = {urlsplit(u).hostname for u in SOURCES.values()} | {
    "assets.publishing.service.gov.uk"
}
LIMIT = 12 * 1024 * 1024


def allowed(url):
    target = urlsplit(url)
    return target.scheme == "https" and target.netloc in DOMAINS


class OnlyOfficial(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not allowed(newurl):
            raise ValueError("unknown source")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


class Index(HTMLParser):
    def __init__(self, base):
        super().__init__()
        self.base = base
        self.parts = []
        self.url = None
        self.heading = []
        self.missing = False

    def handle_starttag(self, tag, attrs):
        values = dict(attrs)
        if tag == "time" and values.get("datetime"):
            self.parts.append(
                '<time datetime="' + escape(values["datetime"]) + '"></time>'
            )
        if tag == "a":
            self.url = None
            href = values.get("href")
            if href:
                href = urljoin(self.base, href)
                if allowed(href) and urlsplit(href).path.lower().endswith(
                    (".zip", ".csv")
                ):
                    self.url = href
                    self.heading = []

    def handle_data(self, data):
        if self.url:
            self.heading.append(data)
        if "unavailable" in data.lower():
            self.missing = True

    def handle_endtag(self, tag):
        if tag == "a" and self.url:
            self.parts.append(
                '<a href="'
                + escape(self.url)
                + '">'
                + escape(" ".join(self.heading))
                + "</a>"
            )
            self.url = None

    def compact(self):
        return (
            "\n".join(self.parts) + ("\nunavailable" if self.missing else "")
        ).encode()


def build_index(source):
    url = SOURCES[source]
    opener = build_opener(
        ProxyHandler({}),
        OnlyOfficial(),
        HTTPSHandler(context=ssl.create_default_context()),
    )
    request = Request(
        url,
        headers={"User-Agent": "Ternvane/1.0 (+https://ternvane.zhongjiehuang.com/)"},
    )
    with opener.open(request, timeout=12) as response:
        if not allowed(response.url) or response.status != 200:
            raise ValueError("bad response")
        raw = response.read(LIMIT + 1)
    if not raw or len(raw) > LIMIT:
        raise ValueError("bad index size")
    parser = Index(url)
    parser.feed(raw.decode("utf-8"))
    parser.close()
    content = parser.compact()
    if len(content) > 2 * 1024 * 1024 or (
        b"<a href=" not in content and not (source == "monthly" and parser.missing)
    ):
        raise ValueError("no attachments")
    return content


def serve():
    status = "404 Not Found"
    payload = b""
    with socket.socket(fileno=0) as conn:
        conn.settimeout(5)
        with conn.makefile("rb") as f:
            first = f.readline(256).split()
            for _ in range(24):
                if f.readline(2048) in (b"\r\n", b"\n", b""):
                    break
            known = {("/_tnv-publish/" + s).encode(): s for s in SOURCES}
            if len(first) == 3 and first[0] == b"GET" and first[1] in known:
                source = known[first[1]]
                try:
                    payload = build_index(source)
                    status = "200 OK"
                except Exception as err:
                    print(
                        "catalog unavailable",
                        source,
                        type(err).__name__,
                        file=sys.stderr,
                    )
                    status = "503 Service Unavailable"
                else:
                    print("catalog indexed", source, len(payload), file=sys.stderr)
        headers = f"HTTP/1.1 {status}\r\nConnection: close\r\nCache-Control: no-store\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: {len(payload)}\r\n\r\n"
        conn.sendall(headers.encode("ascii") + payload)


if __name__ == "__main__":
    serve()
