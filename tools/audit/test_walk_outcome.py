import unittest
from walk_outcome import evaluate, motion


def row(t, x, hit=False):
    return dict(tick=t, x=x, y=64, z=0, pathing='true', collision=str(hit).lower())


class WalkOutcomeTest(unittest.TestCase):
    def test_scrape_can_recover_and_deliver(self):
        trace = [row(i, i / 10, i < 9) for i in range(24)]
        result = evaluate('goal_terminal phase=SUCCEEDED reason=GOAL_REACHED_AT_HOME\n'
                          'WALK_RESULT first=9 delivered=true', trace)
        self.assertEqual('delivered', result['outcome'])
        self.assertEqual(9, result['events'][0]['ticks'])
        self.assertEqual(18, result['events'][0]['moved_again'])

    def test_ending_in_a_pause_does_not_erase_pickup(self):
        result = evaluate('WALK_RESULT first=12 delivered=false', [row(i, 0) for i in range(8)])
        self.assertEqual('pickup_only', result['outcome'])
        self.assertIsNone(result['events'][0]['moved_again'])

    def test_missing_frames_do_not_create_a_pause(self):
        self.assertEqual([], motion([row(i, 0) for i in [1, 2, 3, 4, 15, 16, 17, 18]])['events'])

    def test_safe_rejection_does_not_count_as_delivery(self):
        result = evaluate('goal_terminal phase=FAILED reason=NO_ROUTE\nWALK_RESULT first=-1', [])
        self.assertEqual('stopped', result['outcome'])

    def test_client_success_alone_does_not_prove_delivery(self):
        self.assertEqual('unverified', evaluate('goal_terminal phase=SUCCEEDED reason=OK', [])['outcome'])
