# The API fuzzing's Schemathesis (ADR 0091 decision 9), built by `scripts/run_api_fuzz.py` from this directory.
#
# Our own image rather than the official `schemathesis/schemathesis`: that one also installs TraceCov, a proprietary,
# binary-only coverage plugin, and loads it on every run unless switched off. This one is the MIT tool from PyPI and
# what it installs, nothing else: every package pinned by version and wheel hash (`requirements.txt`, written by
# `lock.py`), installed with `--require-hashes`, wheels only — no compiler runs. `hooks.py` still refuses to load if
# TraceCov is ever imported.
#
# CPython 3.13: Schemathesis needs 3.11 or newer, which the host scripts (3.9) are not — hence an image at all.
FROM python:3.13-slim@sha256:8ecf205d1da0963036b80808e1d91b2a92c6eb305ecf9e663b5b4934e33d0f1f AS runtime-fuzz

COPY requirements.txt /tmp/requirements.txt
RUN python -m pip install --no-cache-dir --disable-pip-version-check --require-hashes --only-binary :all: \
        -r /tmp/requirements.txt \
    && rm /tmp/requirements.txt

# Non-root, as every veyq image; the runner passes its own uid/gid so the reports it writes are the caller's.
USER 10001
ENV HOME=/tmp
ENTRYPOINT ["schemathesis"]
