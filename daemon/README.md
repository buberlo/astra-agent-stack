# Astra Daemon

Local HTTP/SSE control plane and background agent worker for Astra Agent Stack.

## Run (Termux)

```bash
export ASTRA_HOME=~/.astra-agent-stack
export PYTHONPATH=/path/to/astra-agent-stack/daemon
python -m astra_daemon
```

## Test

```bash
pip install -e '.[dev]'
python -m pytest -q
```