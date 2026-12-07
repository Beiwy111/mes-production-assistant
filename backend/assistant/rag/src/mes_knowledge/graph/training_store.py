"""Atomic activation of immutable, source-verified training graphs."""
import uuid
from datetime import datetime, timezone

from .business_store import BusinessGraphStore


PROJECT = 'mes-training-20261130'


class HeadChanged(RuntimeError):
    """Another worker activated a snapshot after this worker started reading MySQL."""


class TrainingGraphStore(BusinessGraphStore):
    def ensure_schema(self):
        self.ensure_business_schema()
        with self.driver.session(database='neo4j') as session:
            session.run('CREATE CONSTRAINT training_graph_head IF NOT EXISTS '
                        'FOR (h:TrainingGraphHead) REQUIRE h.key IS UNIQUE').consume()

    def head(self, order):
        rows = self._read('MATCH (h:TrainingGraphHead {key:$key}) RETURN h.generation AS generation, '
                          'h.source_hash AS fingerprint', key=PROJECT+':'+order)
        return rows[0] if rows else {'generation': None, 'fingerprint': None}

    def activate(self, order, packet, fingerprint, expected_generation):
        key = PROJECT + ':' + order
        with self.driver.session(database='neo4j') as session, session.begin_transaction(timeout=30) as tx:
            # A dependent write takes the node lock before reading the head. All scoped writers serialize here.
            current = tx.run('MERGE (h:TrainingGraphHead {key:$key}) '
                             'ON CREATE SET h.project=$project,h.scope_order_id=$order '
                             'SET h.fence=coalesce(h.fence,0)+1 '
                             'RETURN h.generation AS generation,h.source_hash AS fingerprint',
                             key=key, project=PROJECT, order=order).single(strict=True)
            if current['fingerprint'] == fingerprint:
                return current['generation'], False
            if current['generation'] != expected_generation:
                raise HeadChanged(order)
            generation = uuid.uuid4().hex
            self.write_generation(tx, generation, order, packet, 'business_reference')
            published = datetime.now(timezone.utc).isoformat()
            tx.run('MATCH (h:TrainingGraphHead {key:$key}), (g:GraphRelease {id:$g}) '
                   'SET g.training_project=$project,g.training_source_hash=$hash,g.training_published_at=$at,'
                   'h.generation=$g,h.source_hash=$hash,h.published_at=$at',
                   key=key, g=generation, project=PROJECT, hash=fingerprint, at=published).consume()
            tx.commit()
            return generation, True
