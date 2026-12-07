FROM python:3.12-slim
WORKDIR /app
COPY main.py history.py log_index.py ./
ENV PYTHONDONTWRITEBYTECODE=1
ENTRYPOINT ["python","-u","main.py"]
