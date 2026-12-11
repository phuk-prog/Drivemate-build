import json
import unittest

import quality_lab as q


def module(**kw):
    m = dict(id='T-01', name='t', priority='normal', implementation=[], existing_tests=[], baseline=[],
             status='Not tested', status_reason='')
    m.update(kw)
    return {'standard': 's', 'updated': 'u', 'modules': [m]}


class QualityLabTest(unittest.TestCase):
    def test_real_register_is_clean(self):
        reg = json.loads(q.REGISTER.read_text(encoding='utf-8'))
        self.assertEqual([], q.problems(reg, q.java_names()))
        self.assertEqual(q.STATUS.read_text(encoding='utf-8'), q.render(reg))

    def test_excellent_needs_standard_evidence(self):
        pre = [{'what': 'x', 'value': '1', 'date': 'd', 'source': 's', 'standard': 'pre-standard'}]
        self.assertTrue(q.problems(module(status='Excellent', baseline=pre), set()))
        ok = [dict(pre[0], standard='standard')]
        self.assertEqual([], q.problems(module(status='Excellent', baseline=ok), set()))

    def test_blocked_needs_reason(self):
        self.assertTrue(q.problems(module(status='Blocked'), set()))
        self.assertEqual([], q.problems(module(status='Blocked', status_reason='no phone'), set()))

    def test_cited_class_must_exist(self):
        self.assertTrue(q.problems(module(implementation=['Nope']), set()))
        self.assertEqual([], q.problems(module(implementation=['Yes', 'Drivemate-map tool.py']), {'Yes'}))

    def test_unknown_status(self):
        self.assertTrue(q.problems(module(status='Superior'), set()))


if __name__ == '__main__':
    unittest.main()
