"""Evaluate WalkReturnGameTest delivery and motion separately. No gameplay input."""
import argparse
import csv
import json
import math
import re
from pathlib import Path


def motion(rows):
    """Report sustained contact or a pause on an active path and subsequent progress."""
    events = []
    starts = {}
    gaps = 0
    xyz = [tuple(float(r[k]) for k in 'xyz') for r in rows]
    ticks = [int(r['tick']) for r in rows]
    for i in range(len(rows) + 1):
        gap = 0 < i < len(rows) and ticks[i] != ticks[i - 1] + 1
        gaps += gap
        for kind, minimum in [('contact', 8), ('path_pause', 6)]:
            active = i < len(rows) and (
                rows[i]['collision'] == 'true' if kind == 'contact' else
                i > 0 and not gap and rows[i]['pathing'] == 'true'
                and math.dist(xyz[i], xyz[i - 1]) < .012)
            if kind in starts and (not active or gap):
                start = starts.pop(kind)
                if i - start >= minimum:
                    # A retry or an end of collision alone does not prove recovery.
                    # Look for one horizontal block of movement in two seconds.
                    resumed = None
                    for j in range(i, min(i + 40, len(rows))):
                        if ticks[j] != ticks[j - 1] + 1:
                            break
                        if math.hypot(xyz[j][0] - xyz[i-1][0], xyz[j][2] - xyz[i-1][2]) >= 1:
                            resumed = ticks[j]
                            break
                    events.append(dict(kind=kind, start=ticks[start], end=ticks[i - 1],
                                       ticks=i - start, moved_again=resumed))
            if active:
                starts.setdefault(kind, i)
    return dict(samples=len(rows), discontinuities=gaps, events=events)


def evaluate(log, rows):
    # Limit this to one trial. In particular, a harness PASS can mean that
    # an impassable route was rejected safely, with no delivery.
    results = [line for line in log.splitlines() if 'WALK_RESULT ' in line]
    if len(results) > 1:
        raise ValueError('Expected a single walk per log')
    terminal = re.findall(r'goal_terminal phase=(\w+).*? reason=(\S+)', log)
    phase, reason = terminal[-1] if terminal else (None, None)
    receipt = bool(results and 'delivered=true' in results[0])
    picked = bool(re.search(r'WALK_RESULT .*?\bfirst=\d+|GAUNTLET .*?\bpicked=true|'
                            r'autonomy_pickup_observed item=minecraft:(?:oak|spruce)_log amount=[1-9]', log))
    if receipt and phase == 'SUCCEEDED':
        outcome = 'delivered'
    elif receipt:
        outcome = 'server_receipt_only'
    elif picked:
        outcome = 'pickup_only'
    elif phase == 'FAILED':
        outcome = 'stopped'
    else:
        outcome = 'unverified'
    return dict(outcome=outcome, phase=phase, reason=reason, **motion(rows))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('client_log', type=Path)
    parser.add_argument('walk_csv', type=Path)
    args = parser.parse_args()
    with args.walk_csv.open(newline='', encoding='utf8') as src:
        print(json.dumps(evaluate(args.client_log.read_text('utf8', errors='replace'),
                                  list(csv.DictReader(src))), indent=2))
