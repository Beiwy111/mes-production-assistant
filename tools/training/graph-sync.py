"""Dedicated training projection. RabbitMQ deliveries and periodic reconciliation share one publisher."""
import json
import logging
from logging.handlers import RotatingFileHandler
import os
from pathlib import Path
import re
import sys
import time

import pika
import requests

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'backend/assistant/rag/src'))
from mes_knowledge.graph.business import order_id, validate_export
from mes_knowledge.graph.training_store import HeadChanged, TrainingGraphStore

QUEUE = 'mes.training.graph.orders'
EXCHANGE = 'mes.training.events'
EVENTS = (
    'production.plan.submitted', 'production.dispatch.created', 'production.dispatch.reassigned',
    'production.reported', 'quality.inspection.submitted', 'quality.inspection.changed',
    'quality.inspection.passed', 'warehouse.inbound.confirmed',
)


def log(action, **values):
    line=json.dumps(dict(at=time.time(), node=os.getenv('GRAPH_NODE_ID','graph-sync'), action=action, **values), ensure_ascii=False)
    print(line, flush=True)
    logging.getLogger('graph.operations').info(line)


class Source:
    def __init__(self):
        self.orders = tuple(dict.fromkeys(order_id(x.strip()) for x in os.environ['TRAINING_GRAPH_ORDER_IDS'].split(',')))
        self.url = os.environ['GRAPH_MES_URL'].rstrip('/') + '/ai-internal/training-graph'
        self.session = requests.Session()
        self.session.trust_env = False
        self.session.headers['Authorization'] = 'Bearer ' + os.environ['TRAINING_GRAPH_EXPORT_KEY']

    def targets(self, event):
        kind = event['eventType']
        ref = event['data']['dispatchNo'] if kind == 'production.dispatch.reassigned' else event['aggregateId']
        reply = self.session.post(self.url+'/targets', json={'type':kind, 'reference':ref}, timeout=(3,12))
        reply.raise_for_status()
        found = reply.json()
        if not isinstance(found, list):
            raise ValueError('Invalid source response')
        return [str(i) for i in found if str(i) in self.orders]

    def snapshot(self, order, current_hash):
        if order not in self.orders:
            raise ValueError('Unconfigured order')
        headers = {'If-None-Match': '"'+current_hash+'"'} if current_hash else {}
        reply = self.session.get(self.url+'/snapshot/'+order, headers=headers, timeout=(3,35))
        if reply.status_code == 304 and current_hash:
            return None
        reply.raise_for_status()
        value = reply.json()
        fingerprint = value['fingerprint']
        if not re.fullmatch('[a-f0-9]{64}', fingerprint) or reply.headers.get('ETag') != '"'+fingerprint+'"':
            raise ValueError('Source fingerprint mismatch')
        return validate_export(value['export'], order), fingerprint


class Publisher:
    def __init__(self, source, store):
        self.source, self.store = source, store
        self.initialized = False

    def sync(self, order):
        if not self.initialized:
            self.store.ensure_schema()
            self.initialized = True
        for _ in range(3):
            before = self.store.head(order)
            snapshot = self.source.snapshot(order, before['fingerprint'])
            if snapshot is None:
                return dict(order=order, generation=before['generation'], changed=False)
            packet, fingerprint = snapshot
            try:
                generation, changed = self.store.activate(order, packet, fingerprint, before['generation'])
                return dict(order=order, generation=generation, changed=changed)
            except HeadChanged:
                continue
        raise HeadChanged(order)


def channel():
    connection = pika.BlockingConnection(pika.ConnectionParameters(
        host=os.environ['GRAPH_RABBIT_HOST'], port=int(os.getenv('GRAPH_RABBIT_PORT','5672')),
        virtual_host=os.getenv('GRAPH_RABBIT_VHOST','/'),
        credentials=pika.PlainCredentials(os.environ['RABBITMQ_USER'], os.environ['RABBITMQ_PASSWORD']),
        socket_timeout=3, stack_timeout=6, heartbeat=120, blocked_connection_timeout=8))
    ch = connection.channel()
    ch.exchange_declare(exchange=EXCHANGE, exchange_type='topic', durable=True)
    ch.queue_declare(queue=QUEUE+'.invalid', durable=True)
    ch.queue_declare(queue=QUEUE, durable=True, arguments={
        'x-dead-letter-exchange':'', 'x-dead-letter-routing-key':QUEUE+'.invalid'})
    ch.queue_declare(queue=QUEUE+'.retry', durable=True, arguments={
        'x-message-ttl':5000, 'x-dead-letter-exchange':'', 'x-dead-letter-routing-key':QUEUE})
    for kind in EVENTS:
        ch.queue_bind(queue=QUEUE, exchange=EXCHANGE, routing_key=kind)
    ch.confirm_delivery()
    return connection, ch


def consume(ch, publisher):
    method, props, body = ch.basic_get(QUEUE, auto_ack=False)
    if method is None:
        return False
    try:
        if len(body) > 64000:
            raise ValueError('Oversized event')
        event = json.loads(body)
        if (event['schemaVersion'] != 1 or event['eventType'] not in EVENTS or
                not re.fullmatch('[0-9a-f-]{36}', event['eventId']) or
                not isinstance(event['aggregateId'],str) or not isinstance(event['data'],dict)):
            raise ValueError('Invalid event')
        if event['eventType'] == 'production.dispatch.reassigned' and not isinstance(event['data'].get('dispatchNo'), str):
            raise ValueError('Missing dispatch')
    except (ValueError, TypeError, KeyError):
        ch.basic_reject(method.delivery_tag, requeue=False)
        log('invalid')
        return True
    try:
        targets = publisher.source.targets(event)
        receipts = [publisher.sync(order) for order in targets]
    except Exception as error:
        # Confirm the durable retry copy before acknowledging the original delivery.
        ch.basic_publish('', QUEUE+'.retry', body, mandatory=True,
                         properties=pika.BasicProperties(delivery_mode=2, content_type='application/json', message_id=event['eventId']))
        log('retry', event=event['eventId'], traceId=event.get('traceId'), type=event['eventType'], error=type(error).__name__)
    else:
        log('event', event=event['eventId'], traceId=event.get('traceId'), type=event['eventType'], receipts=receipts)
    ch.basic_ack(method.delivery_tag)
    return True


def main():
    destination=os.getenv('GRAPH_MONITOR_LOG')
    if destination:
        logger=logging.getLogger('graph.operations')
        logger.propagate=False
        logger.setLevel(logging.INFO)
        # Monitoring is optional. A log sink failure must not prevent graph delivery or acknowledgement.
        try:
            logger.addHandler(RotatingFileHandler(destination,maxBytes=4*1024*1024,backupCount=5,encoding='utf-8',delay=True))
        except OSError as error:
            print('graph monitoring log unavailable: '+type(error).__name__,file=sys.stderr,flush=True)
    source = Source()
    uri = os.environ['GRAPH_BOLT_URL']
    if uri not in ('bolt://neo4j:7687','bolt://127.0.0.1:28687'):
        raise ValueError('Dedicated training graph required')
    store = TrainingGraphStore(uri, os.getenv('GRAPH_NEO4J_USER','neo4j'), os.environ['NEO4J_TRAINING_PASSWORD'])
    publisher = Publisher(source, store)
    interval = max(5, int(os.getenv('GRAPH_RECONCILE_SECONDS','60')))
    connection = ch = None
    due = reconnect = 0
    try:
        while True:
            if not ch and time.monotonic() >= reconnect:
                try:
                    connection, ch = channel()
                except (pika.exceptions.AMQPError, OSError) as error:
                    log('broker_retry', error=type(error).__name__)
                    reconnect = time.monotonic() + 3
            if time.monotonic() >= due:
                for order in source.orders:
                    try:
                        log('reconcile', **publisher.sync(order))
                    except Exception as error:
                        log('reconcile_retry', order=order, error=type(error).__name__)
                due = time.monotonic() + interval
            try:
                if ch and consume(ch, publisher):
                    continue
                if connection:
                    connection.process_data_events(time_limit=0.4)
                else:
                    time.sleep(0.4)
            except (pika.exceptions.AMQPError, OSError) as error:
                log('broker_retry', error=type(error).__name__)
                if connection and connection.is_open:
                    connection.close()
                connection = ch = None
                reconnect = time.monotonic() + 2
    finally:
        store.close()
        if connection and connection.is_open:
            connection.close()


if __name__ == '__main__':
    main()
