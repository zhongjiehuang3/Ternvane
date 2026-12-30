"""Provision an isolated schema on the existing localhost MySQL service, as root on the worker node."""

from pathlib import Path
import getpass
import grp
import os
import secrets
import subprocess
import sys
import tempfile

APP = Path("/var/lib/application-cluster/app-config")
CONF = Path("/etc/ternvane")
WORK = Path("/var/lib/ternvane")
TRUST = APP / "ternvane-trust.p12"
SOCKET = "/run/mysqld/mysqld.sock"


def protected_file(path, data, group):
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w") as file:
        file.write(data)
        os.fchown(fd, 0, grp.getgrnam(group).gr_gid)
        os.fchmod(fd, 0o640)


def mysql(query, config):
    run = subprocess.run(
        ["mysql", f"--defaults-file={config}", "--no-login-paths", "--batch", "-N"],
        input=query,
        capture_output=True,
        text=True,
    )
    if run.returncode:
        raise RuntimeError("MySQL operation failed " + run.stderr.split("(", 1)[0][:28])
    return run.stdout.strip()


def provision(config):
    if mysql("SELECT @@port, @@read_only", config) != "332\t0":
        raise RuntimeError("Unexpected MySQL service")
    if (
        mysql(
            "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='ternvane'", config
        )
        != "0"
    ):
        raise RuntimeError("The target database already exists")
    if (
        mysql(
            "SELECT COUNT(*) FROM mysql.user WHERE User IN ('ternvane_web','ternvane_sync')", config
        )
        != "0"
    ):
        raise RuntimeError("The target database users already exist")
    if any(p.exists() for p in [TRUST, CONF / "worker.properties", APP / "ternvane.properties"]):
        raise RuntimeError("Deployment configuration already exists")
    subprocess.run(
        ["install", "-d", "-m", "0750", "-o", "root", "-g", "ternvane", str(CONF)], check=True
    )
    subprocess.run(
        ["install", "-d", "-m", "0750", "-o", "ternvane", "-g", "ternvane", str(WORK)], check=True
    )
    trustpass = secrets.token_urlsafe(24)
    ca = Path("/etc/mysql/tls/ca.pem")
    # The public root certificate is shared by both clients. The private key stays with MySQL.
    subprocess.run(
        [
            "keytool",
            "-importcert",
            "-alias",
            "radar-mysql",
            "-file",
            str(ca),
            "-keystore",
            str(TRUST),
            "-storetype",
            "PKCS12",
            "-storepass:env",
            "RADAR_TLS_PASS",
            "-noprompt",
        ],
        env={**os.environ, "RADAR_TLS_PASS": trustpass},
        check=True,
    )
    TRUST.chmod(0o644)
    worker = secrets.token_urlsafe(32) + "aA9!"
    web = secrets.token_urlsafe(32) + "aA9!"
    admin = secrets.token_hex(28)
    url = (
        "jdbc:mysql://127.0.0.1:332/ternvane?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:"
        + str(TRUST)
        + "&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword="
        + trustpass
        + "&connectionTimeZone=UTC&useUnicode=true&characterEncoding=UTF-8&useServerPrepStmts=false"
    )
    workerstore = CONF / "mysql-trust.p12"
    workerstore.write_bytes(TRUST.read_bytes())
    workerstore.chmod(0o644)
    protected_file(
        CONF / "worker.properties",
        (
            f"db.url={url.replace(str(TRUST), str(workerstore))}\ndb.user=ternvane_sync\ndb.password={worker}\ndb.pool=5\n"
            f"archive={WORK}/archive\narchive.reserve.gib=8\nnode.name=2\ntimezone=Europe/London\n"
        ),
        "ternvane",
    )
    protected_file(
        CONF / "client.cnf",
        (
            f"[client]\nuser=ternvane_sync\npassword={worker}\nprotocol=TCP\nhost=127.0.0.1\nport=332\n"
            "ssl-mode=VERIFY_IDENTITY\nssl-ca=/etc/ternvane/mysql-ca.pem\n"
        ),
        "ternvane",
    )
    protected_file(CONF / "mysql-ca.pem", ca.read_text(encoding="ascii"), "ternvane")
    protected_file(
        APP / "ternvane.properties",
        (
            f"db.url={url}\ndb.user=ternvane_web\ndb.password={web}\ndb.pool=4\ndb.migrate=false\n"
            f"admin.token={admin}\nnode.name=2\ntimezone=Europe/London\nweb.parallel.queries=3\n"
        ),
        "tomcat",
    )
    mysql(
        f"""
        CREATE DATABASE ternvane CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
        CREATE USER 'ternvane_web'@'127.0.0.1' IDENTIFIED BY '{web}' REQUIRE SSL WITH MAX_USER_CONNECTIONS 10;
        CREATE USER 'ternvane_sync'@'127.0.0.1' IDENTIFIED BY '{worker}' REQUIRE SSL WITH MAX_USER_CONNECTIONS 7;
        GRANT SELECT,INSERT,UPDATE,DELETE,ALTER,CREATE,INDEX,DROP,CREATE TEMPORARY TABLES
          ON ternvane.* TO 'ternvane_sync'@'127.0.0.1';
        GRANT SELECT ON ternvane.* TO 'ternvane_web'@'127.0.0.1';
        """,
        config,
    )
    print("Created the schema and TLS-restricted database accounts.")


def enable_web(config):
    mysql(
        """
        GRANT INSERT, DELETE ON ternvane.watchlists TO 'ternvane_web'@'127.0.0.1';
        GRANT INSERT ON ternvane.admin_commands TO 'ternvane_web'@'127.0.0.1';
        """,
        config,
    )
    print("Web grants enabled for watchlists and queued commands.")


if __name__ == "__main__":
    os.umask(0o027)
    with tempfile.TemporaryDirectory(dir="/run") as tmp:
        credentials = Path(tmp) / "mysql.cnf"
        password = getpass.getpass("MySQL administrator password: ")
        password = password.replace("\\", "\\\\").replace('"', '\\"')
        protected_file(
            credentials,
            f'[client]\nuser=root\npassword="{password}"\nsocket={SOCKET}\nprotocol=socket\n',
            "root",
        )
        if sys.argv[1:] == ["grants"]:
            enable_web(credentials)
        elif not sys.argv[1:]:
            provision(credentials)
        else:
            raise SystemExit("Usage: provision.py [grants]")
