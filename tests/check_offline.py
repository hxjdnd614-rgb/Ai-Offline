"""Fails if any source file imports a network module or mentions an API key."""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BAD_IMPORT = re.compile(r"^\s*(?:import|from)\s+(socket|urllib|http|requests|httpx|aiohttp|ftplib|"
                        r"smtplib|openai|anthropic|google|websocket|ssl)\b", re.M)
BAD_WORD = re.compile(r"api[_-]?key|openai|gemini|bearer ", re.I)
bad = []
for base, dirs, files in os.walk(ROOT):
    dirs[:] = [d for d in dirs if d not in (".git", "__pycache__", "tests")]
    for f in files:
        if f.endswith((".py", ".txt", ".yml", ".spec")):
            p = os.path.join(base, f)
            s = open(p, encoding="utf-8", errors="ignore").read()
            for rx in (BAD_IMPORT, BAD_WORD):
                m = rx.search(s)
                if m:
                    bad.append("%s: %s" % (os.path.relpath(p, ROOT), m.group(0).strip()))
if bad:
    sys.exit("NETWORK/API REFERENCES FOUND:\n" + "\n".join(bad))
print("OK: no network imports, no API keys.")
