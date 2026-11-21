#!/usr/bin/env python3
"""Issue private party codes from the same CSV as load-invitees.py. Never prints codes."""
import argparse
import base64
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import sys
import tempfile
import uuid

spec = importlib.util.spec_from_file_location('guest_loader', Path(__file__).with_name('load-invitees.py'))
loader = importlib.util.module_from_spec(spec)
spec.loader.exec_module(loader)
ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'


def normalize(code):
    value = re.sub(r'[ -]', '', code).upper()
    if not re.fullmatch(r'[A-HJ-NP-Z2-9]{12}', value):
        raise ValueError('Manifest contains an invalid invitation code')
    return value


def build_manifest(groups, previous):
    if not isinstance(previous, list):
        raise ValueError('Manifest must be a JSON array')
    by_id, used = {}, set()
    for row in previous:
        group_id = str(uuid.UUID(row['group_id']))
        code = normalize(row['invite_code'])
        if group_id in by_id or code in used:
            raise ValueError('Manifest contains duplicate groups or codes')
        by_id[group_id] = dict(row)
        used.add(code)
    for group in groups:
        if group['id'] in by_id:
            by_id[group['id']]['label'] = group['label']
            continue
        code = ''.join(secrets.choice(ALPHABET) for _ in range(12))
        while code in used:
            code = ''.join(secrets.choice(ALPHABET) for _ in range(12))
        used.add(code)
        by_id[group['id']] = {'group_id': group['id'], 'label': group['label'],
                             'invite_code': '-'.join(code[n:n+4] for n in range(0, 12, 4))}
    # Keep existing groups even if a later input CSV only contains a subset.
    return list(by_id.values())


def render_sql(manifest, groups):
    wanted = {group['id'] for group in groups}
    data = [{'id': row['group_id'], 'hash': hashlib.sha256(normalize(row['invite_code']).encode()).hexdigest()}
            for row in manifest if row['group_id'] in wanted]
    payload = base64.b64encode(json.dumps(data).encode()).decode()
    return """-- Invitation hashes only. Load guests before applying this file.
BEGIN;
SET LOCAL lock_timeout = '10s';
SET LOCAL ROLE sg_wedding;
DO $codes$
DECLARE item jsonb; current_hash text;
BEGIN
  FOR item IN SELECT value FROM jsonb_array_elements(convert_from(decode('__PAYLOAD__', 'base64'), 'UTF8')::jsonb)
  LOOP
    SELECT invite_code_hash INTO current_hash FROM wedding.invitee_groups WHERE id = (item->>'id')::uuid FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Load the guest list before issuing its codes'; END IF;
    IF current_hash IS NOT NULL AND current_hash <> item->>'hash' THEN
      RAISE EXCEPTION 'A group already has a different code. Recover the original manifest or explicitly rotate that code';
    END IF;
    UPDATE wedding.invitee_groups SET invite_code_hash = item->>'hash' WHERE id = (item->>'id')::uuid;
  END LOOP;
END
$codes$;
COMMIT;
""".replace('__PAYLOAD__', payload)


def private_write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, temporary = tempfile.mkstemp(prefix='.' + path.name + '-', dir=path.parent)
    try:
        with os.fdopen(fd, 'w', encoding='utf-8') as target:
            target.write(text)
        os.replace(temporary, path)
    finally:
        Path(temporary).unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('csv', type=Path)
    parser.add_argument('--manifest', type=Path, required=True, help='Private JSON code list; keep and back up outside Git')
    parser.add_argument('--output-sql', type=Path, required=True, help='SQL that stores only SHA-256 hashes')
    args = parser.parse_args()
    if len({p.resolve() for p in (args.csv, args.manifest, args.output_sql)}) != 3:
        parser.error('CSV, manifest, and SQL must be different files')
    try:
        groups = loader.read_guest_list(args.csv)
        previous = json.loads(args.manifest.read_text(encoding='utf-8')) if args.manifest.exists() else []
        manifest = build_manifest(groups, previous)
        sql = render_sql(manifest, groups)
        private_write(args.manifest, json.dumps(manifest, ensure_ascii=False, indent=2) + '\n')
        private_write(args.output_sql, sql)
        print(f'Prepared codes for {len(groups)} parties. Codes are in the private manifest; SQL contains hashes only. No database changes made.')
    except (ValueError, KeyError, TypeError, OSError) as error:
        print(f'Cannot issue invitation codes: {error}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
