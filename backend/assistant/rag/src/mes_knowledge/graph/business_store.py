from collections import defaultdict

from .store import GraphStore
from .business import EDGE_FIELDS, NODE_FIELDS


class BusinessGraphStore(GraphStore):
    def ensure_business_schema(self):
        with self.driver.session(database='neo4j') as session:
            session.run('CREATE CONSTRAINT mes_graph_key IF NOT EXISTS FOR (n:GraphNode) REQUIRE n.key IS UNIQUE').consume()
            session.run('CREATE CONSTRAINT mes_graph_release IF NOT EXISTS FOR (n:GraphRelease) REQUIRE n.id IS UNIQUE').consume()

    def write_business(self, generation, order, data, domain):
        self.ensure_business_schema()
        with self.driver.session(database='neo4j') as session, session.begin_transaction(timeout=20) as tx:
            self.write_generation(tx, generation, order, data, domain)
            tx.commit()

    @staticmethod
    def write_generation(tx, generation, order, data, domain):
        if domain not in {'business_demo', 'business_reference'}:
            raise ValueError('Business domain required')
        params = dict(g=generation, order=order, domain=domain)
        tx.run('CREATE (:GraphRelease {id:$g,scope_order_id:$order,domain:$domain,status:"BUILDING"})', **params).consume()
        by_kind, by_relation = defaultdict(list), defaultdict(list)
        prefix = generation + ':' + order + ':'
        for node in data['nodes']:
            kind = node['kind']
            if kind not in NODE_FIELDS:
                raise ValueError('Unsupported node')
            by_kind[kind].append(dict(key=prefix+node['id'], id=node['id'], table=node['source_table'],
                                      pk=node['source_id'], props={k:str(v) for k,v in node['properties'].items()}))
        for kind, rows in by_kind.items():
            tx.run('UNWIND $rows AS r CREATE (n:GraphNode:BusinessNode:'+kind+
                   ' {key:r.key,graph_release:$g,scope_order_id:$order,domain:$domain,source_id:r.pk,'
                   'source_table:r.table,id:r.id,kind:$kind}) SET n += r.props',
                   **params, kind=kind, rows=rows).consume()
        for edge in data['edges']:
            kind = edge['type']
            if kind not in EDGE_FIELDS:
                raise ValueError('Unsupported relation')
            by_relation[kind].append(dict(source=prefix+edge['source'], target=prefix+edge['target'],
                                          id=edge['id'], table=edge['source_table'], pk=edge['source_id']))
        for kind, rows in by_relation.items():
            count = tx.run('UNWIND $rows AS r MATCH (s:GraphNode:BusinessNode {key:r.source}),'
                           '(t:GraphNode:BusinessNode {key:r.target}) CREATE (s)-[e:'+kind+
                           ' {graph_release:$g,scope_order_id:$order,domain:$domain,id:r.id,'
                           'source_table:r.table,source_id:r.pk,reliability:"CONFIRMED"}]->(t) RETURN count(e) AS n',
                           **params, rows=rows).single(strict=True)['n']
            if count != len(rows):
                raise ValueError('Relationship source is missing')
        tx.run('MATCH (g:GraphRelease {id:$g}) SET g.status="READY"', g=generation).consume()

    def business_counts(self, generation, order, domain):
        nodes=self._read('MATCH (n:BusinessNode {graph_release:$g,scope_order_id:$order,domain:$domain}) RETURN count(n) AS n',
                         g=generation,order=order,domain=domain)
        edges=self._read('MATCH (s:BusinessNode {graph_release:$g,scope_order_id:$order,domain:$domain})'
                         '-[e {graph_release:$g,scope_order_id:$order,domain:$domain}]->'
                         '(t:BusinessNode {graph_release:$g,scope_order_id:$order,domain:$domain}) RETURN count(e) AS n',
                         g=generation,order=order,domain=domain)
        return {'nodes':nodes[0]['n'],'edges':edges[0]['n']}

    def read_business(self, generation, order, domain, limit):
        if not self.readonly():
            raise ValueError('Graph is in maintenance')
        nodes=self._read('MATCH (n:BusinessNode {graph_release:$g,scope_order_id:$order,domain:$domain}) '
                         'RETURN properties(n) AS props ORDER BY n.id LIMIT $limit',
                         g=generation,order=order,domain=domain,limit=limit+1)
        edges=self._read('MATCH (s:BusinessNode {graph_release:$g,scope_order_id:$order,domain:$domain})'
                         '-[e {graph_release:$g,scope_order_id:$order,domain:$domain}]->'
                         '(t:BusinessNode {graph_release:$g,scope_order_id:$order,domain:$domain}) '
                         'RETURN e.id AS id, s.id AS source, t.id AS target,type(e) AS type,e.source_table AS source_table,'
                         'e.source_id AS source_id,e.reliability AS reliability ORDER BY e.id LIMIT $limit',
                         g=generation,order=order,domain=domain,limit=limit+1)
        if not self.readonly():
            raise ValueError('Graph maintenance began while reading')
        result=[]
        for row in nodes:
            p=row['props']
            result.append({**{k:p[k] for k in ['id','kind','source_table','source_id']},
                           'properties':{k:p[k] for k in NODE_FIELDS[p['kind']][1] if k in p}})
        return {'nodes':result,'edges':edges}
