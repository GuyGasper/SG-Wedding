"""CSV parsing and safe SQL generation; live database behavior is tested by Maven."""

import base64
from contextlib import redirect_stderr, redirect_stdout
import csv
import importlib.util
import io
import json
from pathlib import Path
import re
import tempfile
import unittest
from unittest.mock import patch
import uuid

spec = importlib.util.spec_from_file_location('load_invitees', Path(__file__).parents[1] / 'load-invitees.py')
loader = importlib.util.module_from_spec(spec)
spec.loader.exec_module(loader)


class GuestLoadTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / 'guests.csv'

    def write(self, rows, header=None, bom=False):
        with self.path.open('w', newline='', encoding='utf-8-sig' if bom else 'utf-8') as target:
            writer = csv.writer(target)
            writer.writerow(header or ['Names', 'Guest Count (increasing)', 'Guest Count', 'Member 1', 'Member 2', 'Member 3', 'Member 4'])
            writer.writerows(rows)
        return loader.read_guest_list(self.path)

    def test_actual_sheet_headers_ignore_the_running_total_and_skip_empty_members(self):
        groups = self.write([['Example Family', '999', '2', 'Alex', 'Sam', '', '']])
        self.assertEqual(2, groups[0]['invited_guest_count'])
        self.assertEqual(['Alex', 'Sam'], [member['full_name'] for member in groups[0]['members']])

    def test_optional_members_five_and_six_and_flexible_header_spacing(self):
        groups = self.write([['Six Guests', '6', 'One', 'Two', 'Three', 'Four', 'Five', 'Six']],
                            [' Group Label ', 'Group_Count', 'member 1', 'Member 2', 'Member 3', 'Member 4', 'Member 5', 'Member 6'])
        self.assertEqual(6, len(groups[0]['members']))
        self.assertEqual('Six', groups[0]['members'][-1]['full_name'])

    def test_utf8_bom_quotes_commas_and_newlines_are_preserved(self):
        groups = self.write([['O’Connor, Family', '2', '1', 'Alex "AJ"\nExample', '', '', '']], bom=True)
        self.assertEqual('O’Connor, Family', groups[0]['label'])
        self.assertEqual('Alex "AJ"\nExample', groups[0]['members'][0]['full_name'])
        sql = loader.render_sql(groups)
        payload = re.search(r"decode\('([A-Za-z0-9+/=]+)', 'base64'\)", sql).group(1)
        self.assertEqual(groups, json.loads(base64.b64decode(payload).decode('utf-8')))

    def test_no_member_positions_are_required_to_be_filled(self):
        groups = self.write([['Family', '5', '3', '', 'Sam', '', '']])
        self.assertEqual(['Sam'], [member['full_name'] for member in groups[0]['members']])
        self.assertEqual(3, groups[0]['invited_guest_count'])

    def test_empty_member_columns_are_optional(self):
        groups = self.write([['Solo Guest', '1', 'Guest']], ['Group Label', 'Group Count', 'Member 1'])
        self.assertEqual(1, len(groups[0]['members']))

    def test_ids_are_stable_across_reordering_and_formatting(self):
        first = self.write([['Example Family', '2', '2', 'Alex', 'Sam', '', '']])[0]
        second = self.write([[' example FAMILY ', '20', '2', 'Sam', 'Alex', '', '']])[0]
        self.assertEqual(first['id'], second['id'])
        self.assertEqual({m['full_name']: m['id'] for m in first['members']},
                         {m['full_name']: m['id'] for m in second['members']})

    def test_duplicate_person_names_have_distinct_stable_ids(self):
        group = self.write([['Family', '2', '2', 'Alex Smith', 'Alex Smith', '', '']])[0]
        self.assertNotEqual(group['members'][0]['id'], group['members'][1]['id'])
        self.assertEqual(group, loader.read_guest_list(self.path)[0])

    def test_explicit_group_id_preserves_identity_when_renaming_the_label(self):
        group = self.write([['Old Label', '1', 'Guest']], ['Group Label', 'Group Count', 'Member 1'])[0]
        renamed = self.write([['New Label', '1', 'Guest', group['id']]], ['Group Label', 'Group Count', 'Member 1', 'Group ID'])[0]
        self.assertEqual(group['id'], renamed['id'])
        self.assertEqual(group['members'], renamed['members'])

    def test_rejects_invalid_counts_before_any_database_work(self):
        for count in ['', '0', '-1', '1.5', 'two', '2147483648']:
            with self.subTest(count=count), self.assertRaisesRegex(ValueError, 'positive PostgreSQL integer'):
                self.write([['Family', '10', count, 'Alex', '', '', '']])

    def test_rejects_overcapacity_and_an_empty_membership(self):
        with self.assertRaisesRegex(ValueError, 'exceed group count'):
            self.write([['Family', '1', '1', 'Alex', 'Sam', '', '']])
        with self.assertRaisesRegex(ValueError, 'at least one named member'):
            self.write([['Family', '2', '2', '', '', '', '']])

    def test_rejects_duplicate_labels_and_duplicate_explicit_ids(self):
        with self.assertRaisesRegex(ValueError, 'duplicate group label'):
            self.write([['Family', '1', '1', 'Alex', '', '', ''], [' family ', '2', '1', 'Sam', '', '', '']])
        shared = str(uuid.uuid4())
        with self.assertRaisesRegex(ValueError, 'duplicate Group ID'):
            self.write([['Family A', '1', 'Alex', shared], ['Family B', '1', 'Sam', shared]],
                       ['Group Label', 'Group Count', 'Member 1', 'Group ID'])

    def test_rejects_missing_or_ambiguous_columns_and_unsupported_members(self):
        for header, message in [
            (['Names', 'Member 1'], 'group count'),
            (['Names', 'Group Label', 'Guest Count', 'Member 1'], 'group label'),
            (['Names', 'Guest Count', 'Member 1', 'Member 7'], 'Member 1 through Member 6'),
            (['Names', 'Guest Count', 'Member 1', 'member_1'], 'duplicate column header'),
        ]:
            with self.subTest(header=header), self.assertRaisesRegex(ValueError, message):
                self.write([], header)

    def test_rejects_invalid_ids_labels_and_nul_characters(self):
        with self.assertRaisesRegex(ValueError, 'Group ID must be a UUID'):
            self.write([['Family', '1', 'Alex', 'invalid']], ['Group Label', 'Group Count', 'Member 1', 'Group ID'])
        with self.assertRaisesRegex(ValueError, 'missing group label'):
            self.write([['', '1', '1', 'Alex', '', '', '']])
        with self.assertRaisesRegex(ValueError, 'NUL'):
            self.write([['Family', '1', '1', 'Alex\x00', '', '', '']])

    def test_empty_rows_are_ignored_but_empty_files_and_extra_cells_are_rejected(self):
        groups = self.write([['', '', '', '', '', '', ''], ['Family', '1', '1', 'Alex', '', '', '']])
        self.assertEqual(1, len(groups))
        with self.assertRaisesRegex(ValueError, 'no guest groups'):
            self.write([])
        self.path.write_text('')
        with self.assertRaisesRegex(ValueError, 'no header row'):
            loader.read_guest_list(self.path)
        with self.assertRaisesRegex(ValueError, 'extra fields'):
            self.write([['Family', '1', 'Alex', 'unexpected']], ['Group Label', 'Group Count', 'Member 1'])

    def test_csv_values_never_become_sql_or_psql_commands(self):
        attack = "Name'); DROP TABLE wedding.invitees; --\n\\! echo unsafe\n\\."
        groups = self.write([[attack, '1', '1', attack, '', '', '']])
        sql = loader.render_sql(groups)
        self.assertNotIn(attack, sql)
        self.assertNotIn('DROP TABLE wedding.invitees', sql)
        self.assertNotIn('\\! echo unsafe', sql)
        self.assertNotIn('__GUEST_LIST_BASE64__', sql)

    def test_dry_run_never_invokes_psql(self):
        self.write([['Family', '1', '1', 'Alex', '', '', '']])
        with patch.object(loader.subprocess, 'run') as run, redirect_stdout(io.StringIO()) as output:
            self.assertEqual(0, loader.main([str(self.path), '--dry-run']))
        run.assert_not_called()
        self.assertIn('1 groups, 1 named invitees, 1 invited places', output.getvalue())

    def test_can_generate_sql_without_psql_and_cannot_overwrite_the_input(self):
        self.write([['Family', '1', '1', 'Alex', '', '', '']])
        sql_path = self.path.with_suffix('.sql')
        with patch.object(loader.subprocess, 'run') as run, redirect_stdout(io.StringIO()):
            self.assertEqual(0, loader.main([str(self.path), '--output-sql', str(sql_path)]))
        run.assert_not_called()
        self.assertIn('BEGIN ISOLATION LEVEL READ COMMITTED', sql_path.read_text())
        original = self.path.read_bytes()
        with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            self.assertEqual(1, loader.main([str(self.path), '--output-sql', str(self.path)]))
        self.assertEqual(original, self.path.read_bytes())

    def test_apply_uses_psql_with_error_stop_and_returns_its_failure(self):
        self.write([['Family', '1', '1', 'Alex', '', '', '']])
        with patch.object(loader.shutil, 'which', return_value='/usr/bin/psql'), \
             patch.object(loader.subprocess, 'run') as run, redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            run.return_value.returncode = 3
            self.assertEqual(3, loader.main([str(self.path), '--apply']))
        command = run.call_args.args[0]
        self.assertIn('-X', command)
        self.assertIn('--set=ON_ERROR_STOP=1', command)
        self.assertIn('--dbname=sg_wedding', command)
        self.assertTrue(run.call_args.kwargs['input'].rstrip().endswith('COMMIT;'))


if __name__ == '__main__':
    unittest.main()
