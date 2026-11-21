#!/usr/bin/env python3
"""Validate a guest-list CSV, generate a transactional load, or apply it with psql."""

import argparse
import base64
import csv
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import unicodedata
import uuid


# Fixed forever: imports of the same labels/names must retain the same IDs.
GROUP_NAMESPACE = uuid.UUID('1f1eec63-d667-5f4b-943a-41eacdf20270')
LABEL_HEADERS = {'names', 'grouplabel', 'label'}
COUNT_HEADERS = {'guestcount', 'groupcount', 'invitedguestcount'}


def header_key(value):
    return re.sub(r'[\s_-]+', '', value).lower()


def identity_key(value):
    return ' '.join(unicodedata.normalize('NFKC', value).split()).lower()


def read_guest_list(path):
    with Path(path).open(newline='', encoding='utf-8-sig') as source:
        reader = csv.DictReader(source)
        if not reader.fieldnames:
            raise ValueError('CSV is empty or has no header row')
        headers = {}
        for original in reader.fieldnames:
            key = header_key(original)
            if not key or key in headers:
                raise ValueError('CSV has an empty or duplicate column header')
            headers[key] = original

        def find_column(aliases, description):
            matches = [original for key, original in headers.items() if key in aliases]
            if len(matches) != 1:
                raise ValueError(f'Expected exactly one {description} column')
            return matches[0]

        label_column = find_column(LABEL_HEADERS, 'group label (Names or Group Label)')
        count_column = find_column(COUNT_HEADERS, 'group count (Guest Count or Group Count)')
        member_columns = [(number, headers['member' + str(number)])
                          for number in range(1, 7) if 'member' + str(number) in headers]
        if not member_columns:
            raise ValueError('CSV needs at least one Member 1 through Member 6 column')
        if any(re.fullmatch(r'member\d+', key) and key not in {'member' + str(n) for n in range(1, 7)}
               for key in headers):
            raise ValueError('Only Member 1 through Member 6 are supported')

        groups = []
        labels_seen, ids_seen = set(), set()
        for row in reader:
            line = reader.line_num
            if None in row:
                raise ValueError(f'CSV row ending at line {line}: extra fields; quote names containing commas')
            if not any(value and value.strip() for value in row.values()):
                continue
            label = (row.get(label_column) or '').strip()
            count_text = (row.get(count_column) or '').strip()
            if not label:
                raise ValueError(f'CSV row ending at line {line}: missing group label')
            if not re.fullmatch(r'[0-9]+', count_text) or not 1 <= int(count_text) <= 2147483647:
                raise ValueError(f'CSV row ending at line {line}: group count must be a positive PostgreSQL integer')
            capacity = int(count_text)
            key = identity_key(label)
            if key in labels_seen:
                raise ValueError(f'CSV row ending at line {line}: duplicate group label')
            labels_seen.add(key)
            explicit_id = (row.get(headers.get('groupid', '')) or '').strip()
            try:
                group_id = uuid.UUID(explicit_id) if explicit_id else uuid.uuid5(GROUP_NAMESPACE, key)
            except ValueError as error:
                raise ValueError(f'CSV row ending at line {line}: Group ID must be a UUID') from error
            if group_id in ids_seen:
                raise ValueError(f'CSV row ending at line {line}: duplicate Group ID')
            ids_seen.add(group_id)

            members, occurrences = [], {}
            for _, column in member_columns:
                name = (row.get(column) or '').strip()
                if not name:
                    continue
                name_key = identity_key(name)
                occurrences[name_key] = occurrences.get(name_key, 0) + 1
                member_id = uuid.uuid5(group_id, f'member:{name_key}:{occurrences[name_key]}')
                members.append({'id': str(member_id), 'full_name': name})
            if not members:
                raise ValueError(f'CSV row ending at line {line}: enter at least one named member')
            if len(members) > capacity:
                raise ValueError(f'CSV row ending at line {line}: {len(members)} named members exceed group count {capacity}')
            values = [label] + [member['full_name'] for member in members]
            if any('\x00' in value for value in values):
                raise ValueError(f'CSV row ending at line {line}: NUL characters are not supported')
            groups.append({'id': str(group_id), 'label': label, 'label_key': key,
                           'invited_guest_count': capacity, 'csv_line': line, 'members': members})
        if not groups:
            raise ValueError('CSV contains no guest groups')
        return groups


def render_sql(groups):
    # Only base64 is interpolated into SQL. CSV values cannot introduce SQL or
    # psql commands, even when they contain quotes, backslashes, or newlines.
    payload = base64.b64encode(json.dumps(groups, ensure_ascii=False).encode('utf-8')).decode('ascii')
    return SQL.replace('__GUEST_LIST_BASE64__', payload)


SQL = r"""-- Generated by scripts/load-invitees.py; contains private guest-list data.
BEGIN ISOLATION LEVEL READ COMMITTED;
SET LOCAL lock_timeout = '10s';
SET LOCAL statement_timeout = '60s';
DO $guard$
BEGIN
    IF current_database() <> 'sg_wedding' THEN
        RAISE EXCEPTION 'Connect to the sg_wedding database before loading invitations';
    END IF;
    IF to_regclass('wedding.invitee_groups') IS NULL
       OR to_regclass('wedding.rsvp_responses') IS NULL THEN
        RAISE EXCEPTION 'Deploy the V2 invitation/RSVP migration before loading guests';
    END IF;
END;
$guard$;
SET LOCAL ROLE sg_wedding;

-- Serialize this import with other copies of the importer.
DO $lock$ BEGIN PERFORM pg_advisory_xact_lock(20271002, 1); END; $lock$;

CREATE TEMP TABLE guest_load_groups ON COMMIT DROP AS
SELECT (item->>'id')::uuid AS id, item->>'label' AS label,
       item->>'label_key' AS label_key,
       (item->>'invited_guest_count')::integer AS invited_guest_count,
       (item->>'csv_line')::integer AS csv_line, item->'members' AS members
FROM jsonb_array_elements(convert_from(decode('__GUEST_LIST_BASE64__', 'base64'), 'UTF8')::jsonb) AS item;

CREATE TEMP TABLE guest_load_members ON COMMIT DROP AS
SELECT (member->>'id')::uuid AS id, imported.id AS invitee_group_id,
       member->>'full_name' AS full_name, imported.csv_line
FROM guest_load_groups AS imported
CROSS JOIN LATERAL jsonb_array_elements(imported.members) AS member;

DO $validate$
DECLARE problem_line integer;
BEGIN
    -- Lock existing families before checking membership or submitted RSVPs.
    PERFORM existing.id FROM wedding.invitee_groups AS existing
        JOIN guest_load_groups AS imported USING (id)
        ORDER BY existing.id FOR NO KEY UPDATE OF existing;

    SELECT imported.csv_line INTO problem_line
    FROM guest_load_groups AS imported JOIN wedding.invitee_groups AS existing
      ON lower(regexp_replace(normalize(btrim(existing.label), NFKC), '[[:space:]]+', ' ', 'g')) = imported.label_key
     AND existing.id <> imported.id
    LIMIT 1;
    IF FOUND THEN
        RAISE EXCEPTION 'CSV line %: that group label already belongs to a different ID; use its Group ID column or resolve the duplicate', problem_line;
    END IF;

    SELECT imported.csv_line INTO problem_line
    FROM guest_load_members AS imported JOIN wedding.invitees AS existing USING (id)
    WHERE existing.invitee_group_id <> imported.invitee_group_id LIMIT 1;
    IF FOUND THEN
        RAISE EXCEPTION 'CSV line %: an invitee ID belongs to another group', problem_line;
    END IF;

    SELECT imported.csv_line INTO problem_line
    FROM guest_load_groups AS imported JOIN wedding.invitees AS existing ON existing.invitee_group_id = imported.id
    LEFT JOIN guest_load_members AS member ON member.id = existing.id
    WHERE member.id IS NULL LIMIT 1;
    IF FOUND THEN
        RAISE EXCEPTION 'CSV line %: existing invitees are absent or renamed; this importer never deletes or replaces invitees', problem_line;
    END IF;

    SELECT member.csv_line INTO problem_line
    FROM guest_load_members AS member JOIN wedding.rsvps AS rsvp USING (invitee_group_id)
    LEFT JOIN wedding.invitees AS existing ON existing.id = member.id
    WHERE existing.id IS NULL LIMIT 1;
    IF FOUND THEN
        RAISE EXCEPTION 'CSV line %: adding members would change a submitted RSVP; review that group separately', problem_line;
    END IF;
END;
$validate$;

CREATE TEMP TABLE guest_load_summary ON COMMIT DROP AS
SELECT
    (SELECT count(*) FROM guest_load_groups AS i LEFT JOIN wedding.invitee_groups AS e USING (id) WHERE e.id IS NULL) AS groups_created,
    (SELECT count(*) FROM guest_load_groups AS i JOIN wedding.invitee_groups AS e USING (id)
        WHERE e.label IS DISTINCT FROM i.label OR e.invited_guest_count <> i.invited_guest_count) AS groups_updated,
    (SELECT count(*) FROM guest_load_groups AS i JOIN wedding.invitee_groups AS e USING (id)
        WHERE e.label = i.label AND e.invited_guest_count = i.invited_guest_count) AS groups_unchanged,
    (SELECT count(*) FROM guest_load_members AS i LEFT JOIN wedding.invitees AS e USING (id) WHERE e.id IS NULL) AS invitees_created,
    (SELECT count(*) FROM guest_load_members AS i JOIN wedding.invitees AS e USING (id) WHERE e.full_name IS DISTINCT FROM i.full_name) AS invitees_updated,
    (SELECT count(*) FROM guest_load_members AS i JOIN wedding.invitees AS e USING (id) WHERE e.full_name = i.full_name) AS invitees_unchanged;

INSERT INTO wedding.invitee_groups (id, label, invited_guest_count)
SELECT id, label, invited_guest_count FROM guest_load_groups ORDER BY id
ON CONFLICT (id) DO UPDATE SET label = EXCLUDED.label, invited_guest_count = EXCLUDED.invited_guest_count
WHERE wedding.invitee_groups.label IS DISTINCT FROM EXCLUDED.label
   OR wedding.invitee_groups.invited_guest_count <> EXCLUDED.invited_guest_count;

INSERT INTO wedding.invitees (id, invitee_group_id, full_name)
SELECT id, invitee_group_id, full_name FROM guest_load_members ORDER BY invitee_group_id, id
ON CONFLICT (id) DO UPDATE SET full_name = EXCLUDED.full_name
WHERE wedding.invitees.full_name IS DISTINCT FROM EXCLUDED.full_name;

-- Run deferred family checks before printing success counts.
SET CONSTRAINTS ALL IMMEDIATE;
SELECT * FROM guest_load_summary;
COMMIT;
"""


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('csv_file', type=Path)
    action = parser.add_mutually_exclusive_group()
    action.add_argument('--dry-run', action='store_true', help='Validate CSV only; this is the default')
    action.add_argument('--output-sql', type=Path, help='Write a transaction for execution through Bastion/psql')
    action.add_argument('--apply', action='store_true', help='Load using psql and your PG* connection environment')
    try:
        args = parser.parse_args(argv)
        groups = read_guest_list(args.csv_file)
        members = sum(len(group['members']) for group in groups)
        places = sum(group['invited_guest_count'] for group in groups)
        print(f'Validated {len(groups)} groups, {members} named invitees, {places} invited places.', flush=True)
        if args.output_sql:
            if args.output_sql.resolve() == args.csv_file.resolve():
                raise ValueError('--output-sql must not overwrite the source CSV')
            descriptor = os.open(args.output_sql, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(descriptor, 'w', encoding='utf-8', newline='\n') as target:
                target.write(render_sql(groups))
            print(f'Wrote SQL to {args.output_sql}. No database connection was made.')
        elif args.apply:
            psql = shutil.which('psql')
            if not psql:
                raise ValueError('psql is not installed; use --output-sql and run the generated file through Bastion')
            result = subprocess.run([psql, '-X', '--set=ON_ERROR_STOP=1', '--dbname=sg_wedding', '--file=-', '--quiet'],
                                    input=render_sql(groups), text=True, check=False)
            if result.returncode:
                print('Import did not finish successfully. Check the database before retrying; repeat imports keep the same IDs.', file=sys.stderr)
                return result.returncode
            print('Import committed. RSVP answers were not changed.')
        else:
            print('Dry run only: no database connection was made. Use --output-sql or --apply to load.')
        return 0
    except (OSError, UnicodeError, csv.Error, ValueError) as error:
        print(f'Guest load error: {error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
