#!/usr/bin/env python3
"""Read-only cross-check of the API against the archived official register and the local import."""

import csv
import hashlib
import json
import re
import ssl
import sqlite3
import sys
import time
from pathlib import Path
from urllib.parse import urlparse
from urllib.request import urlopen

root = Path(__file__).resolve().parents[1]
base = (sys.argv[1] if len(sys.argv) > 1 else 'http://127.0.0.1:8765/ternvane/').rstrip(
    '/'
) + '/api/'
assert urlparse(base).scheme == 'https' or urlparse(base).hostname in {'127.0.0.1', 'localhost'}


def fetch(route):
    start = time.perf_counter()
    context = ssl.create_default_context()
    if sys.platform == 'darwin' and Path('/etc/ssl/cert.pem').is_file():
        context.load_verify_locations('/etc/ssl/cert.pem')
    with urlopen(base + route, timeout=100, context=context) as response:
        raw = json.load(response)
    print(route, round(time.perf_counter() - start, 3), 'seconds')
    return raw


def tidy(s):
    return re.sub(r'\s+', ' ', s.replace('\ufeff', '')).strip().lower()


def check_register(snapshot):
    prefix = snapshot['sha256'][:16]
    (source,) = (root / 'data/archive/sponsor').glob(prefix + '-*.csv')
    assert hashlib.sha256(source.read_bytes()).hexdigest() == snapshot['sha256']
    whole, skilled, eligible = set(), set(), set()
    rows = matched_rows = 0
    with source.open(newline='', encoding='utf-8-sig') as f:
        reader = csv.reader(f)
        assert next(reader) == [
            'Organisation Name',
            'Town/City',
            'County',
            'Type & Rating',
            'Route',
        ]
        for name, town, county, rating, route in reader:
            rows += 1
            key = tuple(map(tidy, (name, town, county)))
            whole.add(key)
            if route.strip() == 'Skilled Worker':
                skilled.add(key)
                if rating.strip() == 'Worker (A rating)':
                    eligible.add(key)
                    matched_rows += 1
    counts = dict(
        rows_count=rows,
        roster_count=len(whole),
        skilled_count=len(skilled),
        a_skilled_count=len(eligible),
    )
    assert all(snapshot[key] == value for key, value in counts.items()), counts
    print('Recounted', counts, 'raw eligible rows', matched_rows)
    return len(eligible)


overview = fetch('overview')
n = check_register(overview['snapshot'])
assert overview['matching']['cohort'] == n
db = sqlite3.connect((root / 'data/radar.sqlite').as_uri() + '?mode=ro', uri=True)
assert db.execute('PRAGMA quick_check').fetchone()[0] == 'ok'
query = """SELECT count(i.company_number),count(DISTINCT i.company_number) FROM sponsor_roster r
 LEFT JOIN company_identity_matches i ON i.org_id=r.org_id AND i.end_on IS NULL
 WHERE r.end_on IS NULL AND r.a_worker=1"""
linked, unique = db.execute(query).fetchone()
assert (linked, unique) == (overview['matching']['matched'], overview['matching']['legal_entities'])
print('Current linked, distinct numbers', linked, unique)
salary = fetch('salary?limit=100')
assert salary['covered'] == overview['coverage']['wages']
assert salary['unknown'] + salary['covered'] == n and sum(salary['bins']) == salary['covered']
assert all(x['average_wage'] > salary['threshold'] for x in salary['rows'])
higher = fetch('salary?threshold=70000')
assert higher['over'] <= salary['over']
for item in salary['points']:
    assert item['wage_employees'] > 0
    assert item['wage_end'] <= overview['asOf']
quality = fetch('quality')
assert quality['snapshotCount'] == len(fetch('dates'))
verified = 0
for row in quality['files']:
    if not row.get('retained', 1):
        continue
    if row['status'] not in ('PROCESSED', 'ARCHIVED'):
        continue
    digest = row['sha256']
    copies = list((root / 'data/archive' / row['source_id']).glob(digest[:16] + '-*'))
    if not copies:
        raise ValueError('Missing local archive for ' + row['version_key'])
    h = hashlib.sha256()
    with copies[0].open('rb') as file:
        for chunk in iter(lambda: file.read(1024 * 1024), b''):
            h.update(chunk)
    assert h.hexdigest() == digest and copies[0].stat().st_size == row['file_bytes']
    verified += 1
print(
    'Verified retained archive hashes', verified, 'source metadata records', len(quality['files'])
)
assert not fetch('replay?date=2014-01-01&exact=1')['available']
sectors = fetch('industry')
assert sum(item['population'] for item in sectors['rows']) == n
assert any(item['code'] == 'Unknown' for item in sectors['rows'])
rank = fetch('ranking')
assert rank['population'] == n and rank['rated'] + rank['unrated'] == n
for row in rank['rows']:
    assert abs(sum(row['effectiveWeights'].values()) - 1) < 1e-8
    assert row['coverage'] >= 0.85 and row['average_wage'] is not None
if salary['rows']:
    pick = salary['rows'][0]
    profile = fetch('company/' + str(pick['id']))
    record = next(r for r in profile['accounts'] if r['report_id'] == pick['wage_report_id'])
    assert record['currency'] == 'GBP'
    assert abs(record['wages'] / record['employees'] - pick['average_wage']) < 1e-6
    assert profile['sponsor']['a_worker'] == 1
assert (
    fetch('reports')['report']['overview']['snapshot']['sha256'] == overview['snapshot']['sha256']
)
print(
    'PASS',
    overview['matching'],
    overview['coverage'],
    'over',
    salary['over'],
    'rated',
    rank['rated'],
)
