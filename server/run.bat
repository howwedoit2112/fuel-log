@echo off
cd /d "%~dp0"
if not exist ".venv\Scripts\python.exe" (
  echo No venv. Run: uv venv .venv --python 3.13 ^&^& uv pip install -r requirements.txt
  exit /b 1
)
".venv\Scripts\python.exe" -m uvicorn app.main:app --host 127.0.0.1 --port 9120 --proxy-headers --forwarded-allow-ips "*"
