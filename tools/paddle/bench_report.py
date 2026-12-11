#!/usr/bin/env python3
"""Summarize an `ocrbench` log dump into a per-image table plus one line per variant.

Input is the raw logcat lines (`grep ocrbench` of a dump); each rep line looks like

    ocrbench tiny img=X.jpg rep=0 vchars=.. vlines=.. vms=.. [verr=..] pchars=.. plines=..
        pms=.. pdet=.. prec=.. pcold=.. [perr=..] text=..

The last rep for an image is the warm one (rep 0 also pays the model load), so the
report uses the *last* rep for paddle and rep 0 for vivo (vivo has no cold/warm split here).
"""
import re
import sys


def main(path):
    rows = {}
    for line in open(path, encoding='utf-8'):
        m = re.search(r'ocrbench (\w+) img=(\S+) rep=(\d+) (.*)', line)
        if not m:
            continue
        var, img, rep, rest = m.groups()
        head = rest.split(' text=')[0]
        kv = {k: v for k, v in re.findall(r'(\w+)=(\S+)', head)}
        kv['_text'] = rest.split(' text=', 1)[-1] if ' text=' in rest else ''
        rows.setdefault((img, var), []).append((int(rep), kv))

    def num(kv, k):
        try:
            return int(kv.get(k, '0'))
        except ValueError:
            return 0

    out = ['%-32s %5s %4s %7s | %5s %4s %6s %5s %5s'
           % ('image', 'vch', 'vln', 'vivoMs', 'pch', 'pln', 'pMs', 'det', 'rec')]
    agg = {}
    for (img, var), rs in sorted(rows.items()):
        rs.sort()
        warm, cold, v = rs[-1][1], rs[0][1], rs[0][1]
        out.append('%-32s %5s %4s %7s | %5s %4s %6s %5s %5s' % (
            img[:32], num(v, 'vchars'), num(v, 'vlines'), num(v, 'vms'),
            num(warm, 'pchars'), num(warm, 'plines'), num(warm, 'pms'),
            num(warm, 'pdet'), num(warm, 'prec')))
        a = agg.setdefault(var, dict(n=0, vc=0, pc=0, vms=0, pms=0, cold=0, delta=[]))
        a['n'] += 1
        a['vc'] += num(v, 'vchars')
        a['pc'] += num(warm, 'pchars')
        a['vms'] += num(v, 'vms')
        a['pms'] += num(warm, 'pms')
        a['cold'] = max(a['cold'], num(cold, 'pcold'))
        if num(v, 'vchars'):
            a['delta'].append(100.0 * (num(v, 'vchars') - num(warm, 'pchars')) / num(v, 'vchars'))
    out.append('')
    for var, a in agg.items():
        n = float(a['n'])
        d = sorted(a['delta'])
        out.append('%-6s n=%d | vivo %.0f chars, %.0f ms/img | paddle %.0f chars (%.1f%% of vivo), '
                   '%.0f ms/img | cold load %.0f ms | char delta vs vivo: median %.1f%%, worst %.1f%%'
                   % (var, int(n), a['vc'] / n, a['vms'] / n, a['pc'] / n,
                      100.0 * a['pc'] / max(1, a['vc']), a['pms'] / n, a['cold'],
                      d[len(d) // 2] if d else 0.0, d[-1] if d else 0.0))
    print('\n'.join(out))


if __name__ == '__main__':
    main(sys.argv[1] if len(sys.argv) > 1 else 'out/bench_raw.txt')
