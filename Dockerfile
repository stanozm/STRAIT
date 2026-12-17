# STRAIT Java application and R runtime.
FROM eclipse-temurin:21-jdk-jammy AS strait
WORKDIR /app

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl \
    && install -d -m 0755 /etc/apt/keyrings \
    && curl -fsSL --retry 3 \
        -o /etc/apt/keyrings/cran-ubuntu.asc \
        https://cloud.r-project.org/bin/linux/ubuntu/marutter_pubkey.asc \
    && printf '%s\n' \
        'deb [signed-by=/etc/apt/keyrings/cran-ubuntu.asc] https://cloud.r-project.org/bin/linux/ubuntu jammy-cran40/' \
        > /etc/apt/sources.list.d/cran-r.list \
    && apt-get update \
    && apt-get install -y \
        r-base-core=4.6.1-6.2204.0 \
        r-base-dev=4.6.1-6.2204.0 \
        libssl-dev \
        libcurl4-openssl-dev \
        cmake \
    && rm -rf /var/lib/apt/lists/*
RUN R CMD javareconf
# Fail the build if a required R package cannot be loaded.
RUN Rscript --vanilla -e "packages <- c('rJava', 'nls2', 'broom', 'statforbiology'); \
    install.packages(packages, repos = 'https://cran.rstudio.com/', Ncpus = 2L); \
    stopifnot(all(vapply(packages, requireNamespace, logical(1), quietly = TRUE)))"

ENV R_HOME=/usr/lib/R
ENV LD_LIBRARY_PATH=/usr/local/lib/R/site-library/rJava/jri
COPY Core/target/STRAIT.jar /app.jar

# Python prediction service and web application.
FROM python:3.12-slim-bookworm AS neural-api

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    CUDA_VISIBLE_DEVICES=-1

WORKDIR /app

COPY api/requirements.txt ./
RUN python -m pip install --no-cache-dir -r requirements.txt \
    && groupadd --system strait \
    && useradd --system --gid strait strait

COPY api/app/ ./app/
COPY api/final_model/feature_sets/anchored_25_no_text.json ./final_model/feature_sets/
COPY api/final_model/universal_lstm_anchored/ ./final_model/universal_lstm_anchored/
COPY api/final_model/universal_transformer_anchored/ ./final_model/universal_transformer_anchored/

USER strait
EXPOSE 8000
HEALTHCHECK --interval=5s --timeout=3s --start-period=30s --retries=6 \
    CMD ["python", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=2).close()"]

CMD ["python", "-m", "uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "1"]
