import csv
import io
import unittest

from check_guest_screen import parse_screen, verify_screen


class GuestScreenTest(unittest.TestCase):
    @staticmethod
    def tsv(*lines):
        data = io.StringIO()
        writer = csv.writer(data, delimiter='\t', lineterminator='\n')
        writer.writerow(['level', 'page_num', 'block_num', 'par_num', 'line_num', 'word_num',
                         'left', 'top', 'width', 'height', 'conf', 'text'])
        for line_num, line in enumerate(lines, start=1):
            for word_num, text in enumerate(line.split(), start=1):
                writer.writerow([5, 1, 1, 1, line_num, word_num,
                                 100 * word_num, 40 * line_num, 40, 20, 95, text])
        return data.getvalue()

    def test_ready_screen_is_zero_with_one_exact_run_button(self):
        screen = parse_screen(self.tsv('Runs: 0', 'Ready', 'Run'))
        self.assertEqual(verify_screen(screen, 0), (120, 130))

    def test_full_visible_run_witness(self):
        for count in (1, 2):
            with self.subTest(count=count):
                screen = parse_screen(self.tsv(f'Runs: {count}', 'Actron verified',
                                               'Idle → Loading → Done', 'Run'))
                self.assertEqual(verify_screen(screen, count), (120, 170))

    def test_unreliable_run_target_cannot_pass(self):
        tsv = self.tsv('Runs: 0', 'Ready', 'Run')
        for confidence in ('59', 'nan', 'inf'):
            with self.subTest(confidence=confidence), self.assertRaises(ValueError):
                verify_screen(parse_screen(tsv.replace('95\tRun\n', f'{confidence}\tRun\n')), 0)

    def test_invalid_or_stale_screen_cannot_pass(self):
        for lines in (
            ('Runs: 1', 'Actron verified', 'Idle → Loading → Done', 'Run'),
            ('Runs: 2', 'Actron failed', 'Idle → Loading → Done', 'Run'),
            ('Runs: 2', 'Actron verified', 'Idle → Done', 'Run'),
            ('Runs: 2', 'Actron verified', 'Done → Loading → Idle', 'Run'),
            ('Runs: 2', 'Actron verified', 'Idle → Loading → Done', 'Runs'),
            ('Runs: 2', 'Actron verified', 'Idle → Loading → Done', 'Run', 'Run'),
            ('Runs: 2', 'Actron verified', 'Idle → Loading → Done', 'Run', 'Runs: 1'),
            ('Runs: 2', 'Actron verified', 'Actron failed', 'Idle → Loading → Done', 'Run'),
            ('Runs: 2', 'Actron verified', 'Idle → Loading → Done', 'Idle → Loading', 'Run'),
        ):
            with self.subTest(lines=lines), self.assertRaises(ValueError):
                verify_screen(parse_screen(self.tsv(*lines)), 2)


if __name__ == '__main__':
    unittest.main()
