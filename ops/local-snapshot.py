#!/usr/bin/env python3
"""SQLite hot copy and restore into a new file. Both operations refuse to overwrite."""

import argparse
import hashlib
from pathlib import Path
import sqlite3
import os
from contextlib import closing

parser = argparse.ArgumentParser()
parser.add_argument('action', choices=('backup', 'restore'))
parser.add_argument('source', type=Path)
parser.add_argument('destination', type=Path)
args = parser.parse_args()
src = args.source.resolve(strict=True)
dest = args.destination.resolve()
if dest.exists() or Path(str(dest) + '.sha256').exists():
    raise SystemExit('Use an empty destination. No existing database will be replaced.')
os.umask(0o077)
dest.parent.mkdir(parents=True, exist_ok=True)


def digest(path):
    checksum = hashlib.sha256()
    with path.open('rb') as f:
        for part in iter(lambda: f.read(1024 * 1024), b''):
            checksum.update(part)
    return checksum.hexdigest()


if args.action == 'restore' and digest(src) != Path(str(src) + '.sha256').read_text().split()[0]:
    raise SystemExit('Checksum mismatch')
dest.touch(exist_ok=False)
with (
    closing(sqlite3.connect(src.as_uri() + '?mode=ro', uri=True)) as reader,
    closing(sqlite3.connect(dest)) as writer,
):
    reader.backup(writer, pages=1024)
    assert writer.execute('PRAGMA integrity_check').fetchone()[0] == 'ok'
    rows = writer.execute(
        'SELECT published_on,roster_count,a_skilled_count FROM sponsor_snapshots WHERE valid=1 ORDER BY published_on DESC LIMIT 1'
    ).fetchone()
if args.action == 'backup':
    Path(str(dest) + '.sha256').write_text(digest(dest) + '  ' + dest.name + '\n')
print(args.action, 'OK', dest, 'latest publication, total and eligible', rows)
