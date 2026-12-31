FROM python:3.13-slim-bookworm@sha256:e7eb637a371cde6969075753238611dfda78dc9eeea4b5790708ebf4f1addee7
WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 FEEDBACK_DB=/data/feedback.sqlite3
COPY requirements.txt ./
RUN pip install --disable-pip-version-check --no-cache-dir --only-binary :all: --require-hashes -r requirements.txt
COPY server.py ./
USER 15072:15072
CMD ["gunicorn","--no-control-socket","--bind","unix:/run/feedback/feedback.sock","--umask","0077","--workers","1","--threads","1","--timeout","12","--worker-tmp-dir","/tmp","--limit-request-fields","12","--limit-request-field_size","1024","server:create_app()"]
