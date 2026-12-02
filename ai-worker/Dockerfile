FROM python:3.12-slim

# Install system dependencies for rasterio and numpy
RUN apt-get update && apt-get install -y \
    gdal-bin \
    libgdal-dev \
    gcc \
    g++ \
    libxcb1 \
    libgl1 \
    libglib2.0-0 \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# Upgrade pip
RUN pip install --upgrade pip

COPY requirements.txt /app/
RUN pip install -r requirements.txt

RUN groupadd --gid 10001 atlas && useradd --uid 10001 --gid atlas --create-home atlas \
    && mkdir -p /tmp/geo_ingest && chown atlas:atlas /tmp/geo_ingest /app
COPY --chown=atlas:atlas . /app/
USER 10001:10001
ENV PYTHONUNBUFFERED=1
HEALTHCHECK --interval=30s --start-period=180s --timeout=5s --retries=3 \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:5001/health', timeout=3)"

CMD ["python", "worker.py"]
