#!/usr/bin/env python3
"""Create one Narakeet audio file per survey answer.

Reads the answers text file (blocks of "ID: question" followed by the answer)
and sends each answer, without its question, to Narakeet's long-content
(polling) text-to-speech API.

API key: read from the NARAKEET_API_KEY environment variable, or from
~/.narakeet_api_key. It is never printed.

Examples:
  python3 test/narakeet_tts.py --list-voices en
  python3 test/narakeet_tts.py --lang en --voice Obinna
  python3 test/narakeet_tts.py --lang sw --voice Ngina --only Q07
"""
import argparse
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

API = "https://api.narakeet.com"
INPUTS = {"en": "1minute_answers.txt", "sw": "1minute_answers_sw.txt"}
HERE = os.path.dirname(os.path.abspath(__file__))


def api_key():
    key = os.environ.get("NARAKEET_API_KEY", "").strip()
    if not key:
        path = os.path.expanduser("~/.narakeet_api_key")
        if os.path.exists(path):
            key = open(path, encoding="utf-8").read().strip()
    if not key:
        sys.exit("No API key: set NARAKEET_API_KEY or save it in ~/.narakeet_api_key")
    return key


def read_answers(path):
    text = open(path, encoding="utf-8").read()
    blocks = re.split(r"^(Q\w+): .*$", text, flags=re.M)
    # re.split gives ["", id1, body1, id2, body2, ...]
    return [(blocks[i], blocks[i + 1].strip()) for i in range(1, len(blocks), 2)]


def request(url, key=None, data=None, headers=None):
    req = urllib.request.Request(url, data=data, headers=headers or {})
    if key:
        req.add_header("x-api-key", key)
    try:
        with urllib.request.urlopen(req, timeout=120) as r:
            return r.read()
    except urllib.error.HTTPError as e:
        body = e.read().decode("utf-8", "replace")[:500]
        raise RuntimeError(f"HTTP {e.code}: {body}") from None


def list_voices(key, prefix):
    voices = json.loads(request(f"{API}/voices", key))
    for v in voices:
        if v.get("languageCode", "").lower().startswith(prefix.lower()):
            print(f'{v["name"]:<14} {v["languageCode"]:<8} {v["language"]}')


def synthesize(key, text, voice, fmt, speed):
    params = {"voice": voice}
    if speed:
        params["voice-speed"] = speed
    url = f"{API}/text-to-speech/{fmt}?{urllib.parse.urlencode(params)}"
    start = json.loads(request(url, key, text.encode("utf-8"),
                               {"Content-Type": "text/plain; charset=utf-8"}))
    status_url = start["statusUrl"]
    while True:
        time.sleep(5)
        st = json.loads(request(status_url))
        if st.get("finished"):
            if not st.get("succeeded"):
                raise RuntimeError(st.get("message", "conversion failed"))
            return request(st["result"]), st.get("durationInSeconds")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--lang", choices=INPUTS, default="en")
    ap.add_argument("--voice")
    ap.add_argument("--format", default="mp3", choices=["mp3", "m4a", "wav"])
    ap.add_argument("--speed", help="voice-speed, e.g. 0.9")
    ap.add_argument("--only", nargs="*", help="question IDs to generate")
    ap.add_argument("--list-voices", metavar="LANG_PREFIX")
    args = ap.parse_args()
    key = api_key()

    if args.list_voices:
        list_voices(key, args.list_voices)
        return
    if not args.voice:
        sys.exit("--voice is required (use --list-voices en to see options)")

    out_dir = os.path.join(HERE, "narakeet_audio", args.lang)
    os.makedirs(out_dir, exist_ok=True)
    for qid, answer in read_answers(os.path.join(HERE, INPUTS[args.lang])):
        if args.only and qid not in args.only:
            continue
        out = os.path.join(out_dir, f"{qid}_{args.lang}_{args.voice}.{args.format}")
        print(f"{qid}: {len(answer)} chars ...", end=" ", flush=True)
        audio, secs = synthesize(key, answer, args.voice, args.format, args.speed)
        with open(out, "wb") as f:
            f.write(audio)
        print(f"{secs}s -> {os.path.relpath(out, HERE)}")


if __name__ == "__main__":
    main()
