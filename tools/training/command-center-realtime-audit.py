"""Browser acceptance on a disposable training copy. core-flow-audit prepares the eight dispatches."""
import argparse
import csv
import json
import os
import socket
import subprocess
import sys
import time
from datetime import datetime, timedelta
from pathlib import Path

import pymysql
import requests
from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[2]
BASE = 'http://127.0.0.1:28090'
API = BASE + '/api'
KEYS = ('dispatched', 'reported', 'qualified', 'received')

# Observe the real socket. The live page suppresses polling so it cannot mask a missing push.
# The second page can lose just its socket while its real HTTP polling remains available.
PROBE = """
const probe = window.ccProbe = {events: [], sockets: [], polls: 0, allowPoll: false, offlinePort: 0, blocked: 0};
const Native = window.WebSocket;
window.WebSocket = class extends Native {
  constructor(url, ...args) {
    const target = new URL(url, location.href);
    const business = target.pathname === '/api/training/events';
    if (business && probe.offlinePort) { target.port = probe.offlinePort; probe.blocked++; }
    super(target.href, ...args);
    if (!business) return;
    probe.sockets.push(this);
    this.addEventListener('message', ({data}) => {
      const e = JSON.parse(data);
      if (e.type === 'ready' || e.type === 'business.changed')
        probe.events.push({type: e.type, eventType: e.eventType, id: e.aggregateId, at: performance.now()});
    });
  }
};
const interval = window.setInterval.bind(window);
let pollTurn;
const open = XMLHttpRequest.prototype.open;
XMLHttpRequest.prototype.open = function(method, url, ...args) {
  if (pollTurn && method.toUpperCase() === 'GET' &&
      new URL(url, location.href).pathname === '/api/mes/dashboard/command-center') probe.polls++;
  return open.call(this, method, url, ...args);
};
window.setInterval = (fn, delay, ...args) => delay === 30000
  ? interval(() => {
      if (!probe.allowPoll) return;
      const turn = pollTurn = Symbol();
      try { fn(...args); } finally { setTimeout(() => { if (pollTurn === turn) pollTurn = undefined; }, 0); }
    }, delay)
  : interval(fn, delay, ...args);
"""


def run(args, result):
    cfg = json.loads(args.config.read_text(encoding='utf-8-sig'))
    if (cfg['database'], cfg['username'], cfg['mysqlPort'], cfg['redisPort'], cfg['httpPort']) != (
            'mes_training', 'mes_training_app', 23306, 26380, 28088):
        raise ValueError('Requires the isolated training stack on its reserved loopback ports')
    health = requests.get(API + '/training/health', timeout=5)
    health.raise_for_status()
    assert health.json()['status'] == 'ready'
    with args.accounts.open(encoding='utf-8-sig') as f:
        users = {row['username']: row['password'] for row in csv.DictReader(f)}
    tokens = {}

    def api(user, path, body=None):
        if user not in tokens:
            login = requests.post(API + '/auth/login', json={
                'username': user, 'password': users.get(user, users['admin'])
            }, timeout=15).json()
            assert login.get('code') == 200, f'Login failed for {user}'
            tokens[user] = login['data']['token']
        response = requests.request('GET' if body is None else 'POST', API + path, json=body,
                                    headers={'Authorization': 'Bearer ' + tokens[user]}, timeout=45)
        packet = response.json()
        assert packet['code'] == 200, (path, packet.get('message') or packet.get('msg'))
        return packet['data']

    def action(user, role, name, **fields):
        return api(user, '/mes/action', {'action': name, 'operator': user, 'roleKey': role, 'payload': fields})

    def displayed(page, key):
        return page.locator(f'[data-handoff="{key}"]').evaluate('el => parseInt(el.textContent, 10)')

    def await_count(page, key, expected, timeout=20000):
        page.wait_for_function("""([key,n]) =>
            parseInt(document.querySelector('[data-handoff="'+key+'"]')?.textContent,10) === n""",
                               arg=[key, expected], timeout=timeout)

    def event_and_count(page, key, types, ids, increase, sql_count):
        expected = before[key] + increase
        assert sql_count == increase, (key, sql_count, increase)
        page.wait_for_function("""([types,ids]) => ccProbe.events.some(e =>
            types.includes(e.eventType) && ids.includes(e.id))""", arg=[types, ids], timeout=20000)
        await_count(page, key, expected)
        assert api('li_manager', '/mes/dashboard/command-center')['todayHandoffs'][key] == expected
        assert page.evaluate('ccProbe.polls') == 0
        event = page.evaluate("""([types,ids]) => ccProbe.events.findLast(e =>
            types.includes(e.eventType) && ids.includes(e.id))""", [types, ids])
        result['checks'].append(dict(case=key, before=before[key], after=expected, fixtureRows=sql_count,
                                     document=event['id'], eventType=event['eventType'], realSocket=True, pollingTicks=0))

    with pymysql.connect(host='127.0.0.1', port=23306, user=cfg['username'], password=cfg['password'],
                         database=cfg['database'], autocommit=True) as db, db.cursor() as cur, \
            socket.socket() as closed_port, sync_playwright() as p:
        # Hold an unused local port without listening. Only the offline browser's WS connection is refused.
        closed_port.bind(('127.0.0.1', 0))
        cur.execute('SELECT DATABASE(), @@port')
        assert cur.fetchone() == ('mes_training', 23306)
        browser = p.chromium.launch(headless=True, executable_path=os.environ.get('MES_TEST_CHROMIUM'),
                                    args=['--enable-unsafe-swiftshader'])
        manager = api('li_manager', '/auth/userInfo')
        assert manager['roleCode'] == 'MANAGER'
        manager.update(roleKey='manager')

        def board():
            ctx = browser.new_context(viewport={'width': 1440, 'height': 900})
            ctx.add_init_script(PROBE)
            ctx.add_init_script('sessionStorage.setItem("token",' + json.dumps(tokens['li_manager']) +
                                ');sessionStorage.setItem("userInfo",' + json.dumps(json.dumps(manager)) + ');')
            page = ctx.new_page()
            page.goto(BASE + '/production/command-center', wait_until='domcontentloaded', timeout=90000)
            page.wait_for_function("ccProbe.events.some(e=>e.type==='ready')", timeout=30000)
            page.wait_for_function("Number.isFinite(parseInt(document.querySelector('[data-handoff]')?.textContent))",
                                   timeout=30000)
            assert page.evaluate("!document.hidden && ccProbe.sockets.length === 1")
            return page

        try:
            live = board()
            before = dict(zip(KEYS, [displayed(live, key) for key in KEYS]))
            assert before == api('li_manager', '/mes/dashboard/command-center')['todayHandoffs']
            fixture = args.output.with_name(args.output.stem + '-fixture.json')
            proc = subprocess.run([sys.executable, str(ROOT / 'tools/training/core-flow-audit.py'),
                                   '--config', str(args.config), '--accounts', str(args.accounts),
                                   '--http-port', '28090', '--pause-after-dispatch', '--output', str(fixture)],
                                  capture_output=True, timeout=150)
            if proc.returncode:
                raise RuntimeError('Dispatch fixture failed: ' + proc.stdout.decode('utf-8', 'replace')[-600:])
            flow = json.loads(fixture.read_text(encoding='utf8'))
            wo = flow['workOrderId']
            result.update(order=flow['order'], workOrder=flow['workOrder'])
            cur.execute('SELECT dispatch_no FROM dispatch_task WHERE work_order_id=%s', (wo,))
            ids = [r[0] for r in cur.fetchall()]
            event_and_count(live, 'dispatched', ['production.dispatch.created'], ids, 8, len(ids))

            end = datetime.now().replace(microsecond=0)
            for task in flow['dispatches']:
                actor, number = task['operator'], task['id']
                action(actor, 'operator', 'acceptDispatch', dispatchId=number)
                assert action(actor, 'operator', 'pickAllMaterials', dispatchId=number)['allDone']
                action(actor, 'operator', 'startDispatch', dispatchId=number)
                action(actor, 'operator', 'submitReport', dispatchId=number, reportQty=10,
                       startTime=str(end - timedelta(hours=1)), endTime=str(end), requestId='cc-' + number)
            cur.execute('SELECT report_no FROM work_report WHERE work_order_id=%s', (wo,))
            ids = [r[0] for r in cur.fetchall()]
            event_and_count(live, 'reported', ['production.reported'], ids, 8, len(ids))

            offline = board()
            offline.evaluate('port=>{ccProbe.offlinePort=port; ccProbe.sockets.forEach(s=>s.close());}',
                             closed_port.getsockname()[1])
            offline.wait_for_function("""ccProbe.blocked>0 && ccProbe.sockets.every(s=>s.readyState!==WebSocket.OPEN)
                && document.querySelector('[aria-label="刷新大屏数据"]')?.disabled===false""")
            offline.evaluate('ccProbe.allowPoll=true')
            ready = offline.evaluate("ccProbe.events.filter(e=>e.type==='ready').length")
            assert displayed(offline, 'qualified') == before['qualified']
            cur.execute('SELECT inspection_id,inspection_no,inspection_status FROM quality_inspection WHERE work_order_id=%s', (wo,))
            rows = cur.fetchall()
            assert len(rows) == 1 and rows[0][2] == 'PENDING'
            qi, number, _ = rows[0]
            quality_start = time.monotonic()
            api('chen_qc', '/quality/inspection/pass', dict(inspectionId=qi, operator='chen_qc',
                sampleQuantity=10, qualifiedQuantity=10, unqualifiedQuantity=0, remark='isolated command-center audit'))
            cur.execute("SELECT COUNT(*) FROM quality_inspection WHERE inspection_id=%s AND inspection_result='QUALIFIED'", (qi,))
            event_and_count(live, 'qualified', ['quality.inspection.passed', 'quality.inspection.changed'],
                            [number], 1, cur.fetchone()[0])
            await_count(offline, 'qualified', before['qualified']+1, timeout=42000)
            ticks = offline.evaluate('ccProbe.polls')
            observed_ready = offline.evaluate("ccProbe.events.filter(e=>e.type==='ready').length")
            assert ticks > 0 and observed_ready == ready, ('polling evidence', ticks, ready, observed_ready)
            result['checks'].append(dict(case='30-second polling', snapshotPolls=ticks, document=number,
                                         visibleQualified=displayed(offline, 'qualified'), socketDisconnected=True,
                                         elapsedSeconds=round(time.monotonic()-quality_start, 2)))

            offline.evaluate('ccProbe.allowPoll=false')
            task = next(t for t in api('zhou_warehouse', '/mes/snapshot')['inboundTasks'] if t['refNo'] == number)
            slot = api('zhou_warehouse', '/warehouse/slots/available?category=FINISHED')[0]['slotCode']
            action('zhou_warehouse', 'warehouse', 'confirmInbound', taskId=task['id'], slotCode=slot)
            cur.execute("SELECT transaction_no,quantity FROM inventory_transaction WHERE related_work_order_id=%s AND transaction_type='PRODUCT_IN'", (wo,))
            receipts = cur.fetchall()
            assert len(receipts) == 1 and receipts[0][1] == 10
            event_and_count(live, 'received', ['warehouse.inbound.confirmed'], [number], 1, len(receipts))
            assert displayed(offline, 'received') == before['received']
            reconnect_start = time.monotonic()
            offline.evaluate('ccProbe.offlinePort=0')
            offline.wait_for_function("n=>ccProbe.events.filter(e=>e.type==='ready').length>n", arg=ready, timeout=30000)
            await_count(offline, 'received', before['received']+1)
            assert offline.evaluate('ccProbe.polls') == ticks
            assert live.evaluate('ccProbe.sockets.length === 1')
            result['checks'].append(dict(case='reconnect catch-up', fromCount=before['received'],
                toCount=displayed(offline, 'received'), receipt=receipts[0][0], quantity=10, extraPolls=0,
                elapsedSeconds=round(time.monotonic()-reconnect_start, 2),
                secondsSinceReady=round(offline.evaluate(
                    "(performance.now()-ccProbe.events.findLast(e=>e.type==='ready').at)/1000"), 2)))
        finally:
            browser.close()


if __name__ == '__main__':
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--disposable-copy', action='store_true', required=True,
                    help='Use a disposable copy: the existing core fixture resets its open dispatches and equipment.')
    for name in ('config', 'accounts', 'output'):
        ap.add_argument('--'+name, type=Path, required=True)
    args = ap.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    result = {'started': datetime.now().astimezone().isoformat(), 'checks': [], 'passed': False}
    try:
        run(args, result)
        result['passed'] = True
    finally:
        result['finished'] = datetime.now().astimezone().isoformat()
        args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf8')
