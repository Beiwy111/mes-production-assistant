FROM python:3.12-slim
WORKDIR /app
RUN pip install --no-cache-dir neo4j==6.4.0 pika==1.3.2 requests==2.34.2 filelock==4.2.4
COPY tools/training/graph-sync.py tools/training/graph-sync.py
COPY backend/assistant/rag/src/mes_knowledge/__init__.py backend/assistant/rag/src/mes_knowledge/__init__.py
COPY backend/assistant/rag/src/mes_knowledge/graph/ backend/assistant/rag/src/mes_knowledge/graph/
ENTRYPOINT ["python","-u","tools/training/graph-sync.py"]
