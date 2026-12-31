FROM python:3.11-slim

WORKDIR /app
RUN pip install --no-cache-dir cryptography

COPY unihome_bridge.py /app/unihome_bridge.py
RUN mkdir -p /app/data

EXPOSE 8788
ENV UNIHOME_PORT=8788
ENV UNIHOME_DATA_DIR=/app/data

CMD ["python3", "/app/unihome_bridge.py"]
